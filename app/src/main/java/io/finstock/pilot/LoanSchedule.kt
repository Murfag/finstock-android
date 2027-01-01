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
    require(type==LOAN)
    val live=book.live.associateBy {it.revision.document}
    val links=book.settlements.filter {it.wallet==wallet}.groupBy {it.statementEnd}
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
