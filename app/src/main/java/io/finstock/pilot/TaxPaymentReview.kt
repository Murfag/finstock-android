package io.finstock.pilot

internal class TaxPaymentChanged:IllegalStateException()

internal enum class ExpenseUse { FREE, OTHER_OWNER, TAX, LINKED }
internal data class TaxExpense(val row:Posted,val use:ExpenseUse)
internal data class TaxPaymentReview(
    val input:SettlementInput,val parts:Map<String,Long>,val bills:Map<String,TaxBill>,
    val paid:Map<String,Long>,val matches:List<TaxExpense>
) {
    val needsConfirmation get()=input.existing==null && matches.isNotEmpty()
}

// Only compare actual expense postings. Transfers, fees on transfers and
// cancelled revisions are not standalone expenses available for allocation.
internal class TaxPaymentIndex(private val state:Taxes,blocked:Collection<String>) {
    private val allocated=state.payments.mapTo(hashSetOf()) {it.document}
    private val unavailable=state.book.settlements.mapTo(blocked.toHashSet()) {it.document}
    private val accounts=state.book.wallets.filter {it.currency=="RUB" && !it.archived && !it.isLoanSettlement}
        .associateBy {it.id}
    private val bills=state.latest.associateBy {it.id}
    private val expenses=state.book.live.filter {it.revision.kind==0 && it.wallet in accounts}
    private val byDay=expenses.groupBy {it.wallet to it.revision.day}
    private fun use(row:Posted,business:Boolean)=when {
        row.revision.document in allocated -> ExpenseUse.TAX
        row.revision.document in unavailable -> ExpenseUse.LINKED
        row.revision.business!=business -> ExpenseUse.OTHER_OWNER
        else -> ExpenseUse.FREE
    }
    fun available(business:Boolean)=expenses.filter {use(it,business)==ExpenseUse.FREE}

    fun review(input:SettlementInput,parts:Map<String,Long>):TaxPaymentReview {
        require(input.foreign==null && input.amount>0 && parts.isNotEmpty() && parts.values.all {it>0})
        require(parts.values.fold(0L,Math::addExact)==input.amount)
        require(input.day>=accounts.getValue(input.wallet).since)
        val chosen=parts.keys.associateWith {bills.getValue(it)}
        val business=chosen.values.map {it.business}.distinct().single()
        val paid=parts.keys.associateWith {id->
            val amount=state.paid(id)
            Math.addExact(amount,parts.getValue(id))
            amount
        }
        val similar=byDay[input.wallet to input.day].orEmpty()
            .filter {it.amount== -input.amount && (input.existing==null || it.revision.document==input.existing)}
            .sortedBy {it.revision.document}.map {TaxExpense(it,use(it,business))}
        if(input.existing!=null && similar.singleOrNull()?.use!=ExpenseUse.FREE) throw TaxPaymentChanged()
        return TaxPaymentReview(input,parts.toMap(),chosen,paid,similar)
    }
}
