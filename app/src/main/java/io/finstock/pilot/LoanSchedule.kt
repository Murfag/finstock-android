package io.finstock.pilot

import java.math.BigInteger

// A schedule row and all linked payments, including revisions made in the journal.
// Cancelled records reserve a slot, but contribute neither principal nor fees.
data class InstallmentReview(
    val plan:Installment,val usedSlots:Int,val payments:List<Posted>
) {
    val credited=payments.fold(BigInteger.ZERO) {a,p->a+requireNotNull(p.received).toBigInteger()}
    val charges=payments.fold(BigInteger.ZERO) {a,p->a+p.fee.toBigInteger()}
    val byDeadline=payments.filter {it.revision.day<=plan.date}
        .fold(BigInteger.ZERO) {a,p->a+requireNotNull(p.received).toBigInteger()}
    private fun remaining(expected:Long,paid:BigInteger)=
        (expected.toBigInteger()-paid).max(BigInteger.ZERO).longValueExact()
    val principalLeft=remaining(plan.principal,credited)
    val chargeSuggestion=remaining(plan.interest,charges)
    val deadlineGap=remaining(plan.principal,byDeadline)

    // The original plain date is reserved for a single full payment. A split
    // starts with /1, so older readers cannot accept it as a full settlement.
    fun key(amount:Long)=if(usedSlots==0 && amount==plan.principal) plan.date
        else plan.date+"/"+(usedSlots+1)

    fun explain(amount:Long,fee:Long)=amount!=plan.principal || fee!=plan.interest
    fun accepts(amount:Long,fee:Long,note:String)=amount in 1..principalLeft && fee>=0 &&
        fee<=Long.MAX_VALUE-amount && note.length<=256 && (!explain(amount,fee) || note.isNotBlank())
}

// Construct once for the whole schedule. Every receipt belongs to exactly one
// date, regardless of the date of payment or changes in the repayment account.
internal fun Contract.loanSchedule(book:Ledger):List<InstallmentReview> {
    return loanSchedule(book.live.associateBy {it.revision.document},book.settlements.filter {it.wallet==wallet})
}

private fun Contract.loanSchedule(live:Map<String,Posted>,linksForAccount:List<Settlement>):List<InstallmentReview> {
    require(type==LOAN)
    val links=linksForAccount.groupBy {it.statementEnd}
    return schedule().map {plan->
        val parts=links[plan.date].orEmpty()
        val payments=parts.mapNotNull {live[it.document]}.sortedWith(
            compareBy<Posted> {it.revision.day}.thenBy {it.revision.document})
        InstallmentReview(plan,parts.size,payments)
    }
}

internal fun InstallmentReview.lines(currency:String,today:String):List<String> = buildList {
    fun format(value:BigInteger)=value.toBigDecimal(2).toPlainString().replace('.',',')+" "+currency
    add("Зачислено в основной долг · "+format(credited))
    add("Осталось по строке графика · "+display(principalLeft)+" "+currency)
    if(credited>plan.principal.toBigInteger())
        add("Сверх графика · "+format(credited-plan.principal.toBigInteger())+". Проверьте суммы и условия.")
    if(today>=plan.date && deadlineGap>0L)
        add("К "+dateLabel(plan.date)+" не хватало по основному долгу "+display(deadlineGap)+" "+currency)
    if(payments.any {it.revision.day>today}) add("В итог включены записи с будущей датой.")
    if(payments.isNotEmpty()) {
        add("Проценты и комиссии по операциям · "+format(charges))
        val diff=charges-plan.interest.toBigInteger()
        if(diff.signum()!=0) add("Разница с планом процентов · "+format(diff))
    }
}

// A historical view of the current schedule and the latest journal revisions.
// This must never supply a payment amount: a later instalment may already exist.
internal data class LoanCutoffRow(
    val plan:Installment,val payments:List<Posted>,val later:Int,val paid:BigInteger,
    val fees:BigInteger,val outstanding:BigInteger,val excess:BigInteger,
    val gapAtDue:Long?,val completed:String?
)

// A transfer to the loan account changes its balance even when no instalment
// was selected. Show it separately, without assuming it was a repayment.
// The credit and fee can be in different currencies.
internal data class UnlinkedLoanTransfer(val entry:Posted,val source:Wallet) {
    val credit=requireNotNull(entry.received)
}

private fun Ledger.unlinkedLoanTransfers(through:String,loans:List<Contract>):Map<String,List<UnlinkedLoanTransfer>> {
    val starts=loans.associate {it.wallet to it.start}
    val first=starts.values.minOrNull() ?: return emptyMap()
    val sources=wallets.associateBy {it.id}
    val linked=settlements.mapTo(hashSetOf()) {it.document}
    val rows=mutableMapOf<String,MutableList<UnlinkedLoanTransfer>>()
    for(entry in inPeriod(first..through)) {
        val target=entry.target ?: continue
        val start=starts[target] ?: continue
        val rev=entry.revision
        if(rev.kind!=2 || rev.day<start || rev.document in linked) continue
        rows.getOrPut(target) {mutableListOf()}.add(UnlinkedLoanTransfer(entry,sources.getValue(entry.wallet)))
    }
    val order=compareByDescending<UnlinkedLoanTransfer> {it.entry.revision.day}.thenBy {it.entry.revision.document}
    return rows.mapValues {it.value.sortedWith(order)}
}

internal class LoanCutoff(val through:String,val rows:List<LoanCutoffRow>,val unlinked:List<UnlinkedLoanTransfer>) {
    val outstanding=rows.sumOf {it.outstanding}
    val overdue=rows.filter {it.plan.date<through}.sumOf {it.outstanding}
    val dueToday=rows.filter {it.plan.date==through}.sumOf {it.outstanding}
    val upcoming=outstanding-overdue-dueToday
    val paid=rows.sumOf {it.paid}
    val fees=rows.sumOf {it.fees}
    val excess=rows.sumOf {it.excess}
    val later=rows.sumOf {it.later}
    val earliestOpen=rows.firstOrNull {it.outstanding.signum()>0}
    val plannedInterest=rows.sumOf {it.plan.interest.toBigInteger()}
    val next=rows.firstOrNull {it.plan.date>through && it.outstanding.signum()>0}
    val missed=rows.filter {(it.gapAtDue ?: 0L)>0L}
}

internal fun Contract.loanCutoff(book:Ledger,through:String):LoanCutoff {
    require(java.time.LocalDate.parse(through).toString()==through && through>=start)
    return loanSchedule(book).asOf(through,book.unlinkedLoanTransfers(through,listOf(this))[wallet].orEmpty())
}

private fun List<InstallmentReview>.asOf(through:String,unlinked:List<UnlinkedLoanTransfer>):LoanCutoff {
    return LoanCutoff(through,map {row->
        val entries=row.payments.takeWhile {it.revision.day<=through}
        val principal=row.plan.principal.toBigInteger()
        var total=BigInteger.ZERO
        var fees=BigInteger.ZERO
        var completed:String?=null
        for(entry in entries) {
            total+=requireNotNull(entry.received).toBigInteger()
            fees+=entry.fee.toBigInteger()
            if(completed==null && total>=principal) completed=entry.revision.day
        }
        LoanCutoffRow(row.plan,entries,row.payments.size-entries.size,total,fees,
            (principal-total).max(BigInteger.ZERO),(total-principal).max(BigInteger.ZERO),
            row.deadlineGap.takeIf {row.plan.date<=through},completed)
    },unlinked)
}

internal data class BankLoan(val wallet:Wallet,val contract:Contract,val cutoff:LoanCutoff?,
                             val unlinked:List<UnlinkedLoanTransfer>)

// Use the latest version even for a past date, just as in the contract screen.
// Index the entire journal only once for all active loan accounts.
internal fun Ledger.bankLoans(through:String):List<BankLoan> {
    require(java.time.LocalDate.parse(through).toString()==through)
    val accounts=wallets.filterNot {it.archived || it.isLoanSettlement}.associateBy {it.id}
    val active=contracts.groupBy {it.wallet}.values.map {rows->rows.maxBy {it.version}}
        .filter {it.type==LOAN && it.wallet in accounts && it.start<=through}
    if(active.isEmpty()) return emptyList()
    val receipts=live.associateBy {it.revision.document}
    val links=settlements.groupBy {it.wallet}
    val unmatched=unlinkedLoanTransfers(through,active)
    return active.map {c->
        val pending=unmatched[c.wallet].orEmpty()
        val report=if(c.terms.isBlank()) null else c.loanSchedule(receipts,links[c.wallet].orEmpty()).asOf(through,pending)
        BankLoan(accounts.getValue(c.wallet),c,report,pending)
    }.sortedWith(compareBy<BankLoan> {it.cutoff?.earliestOpen?.plan?.date ?: "9999-12-31"}
        .thenBy {it.wallet.name}.thenBy {it.wallet.id})
}
