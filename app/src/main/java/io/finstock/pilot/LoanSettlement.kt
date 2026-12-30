package io.finstock.pilot

internal val Wallet.isLoanSettlement get()=id.startsWith("loan-")

// A confirmed FinancePM loan has one principal and zero or more repayments.
// Never let an everyday payment turn a receivable into spendable funds.
internal fun Ledger.verifyLoans() {
    val loans=wallets.filter {it.isLoanSettlement}.associateBy {it.id}
    if(loans.isEmpty()) return
    require(wallets.any {!it.archived && !it.isLoanSettlement})
    require(loans.values.all {it.currency=="RUB" && it.opening==0L && it.type in listOf(LOAN,"Другое")})
    val byId=wallets.associateBy {it.id}
    val balances=mutableMapOf<String,Long>()
    for(p in live.sortedWith(compareBy<Posted> {it.revision.day}.thenBy {it.creation})) {
        val from=loans[p.wallet]
        val to=p.target?.let {loans[it]}
        val loan=from ?: to ?: continue
        require(p.revision.kind==2 && (from==null || to==null))
        require(byId.getValue(p.wallet).currency=="RUB" && byId.getValue(requireNotNull(p.target)).currency=="RUB")
        require(p.fee==0L && Math.negateExact(p.amount)==p.received)
        val change=if(from==null) requireNotNull(p.received) else p.amount
        val old=balances[loan.id]
        val next=Math.addExact(old ?: 0L,change)
        val lent=loan.type!=LOAN
        require((change>0)==(if(old==null) lent else !lent))
        require(if(lent) next>=0 else next<=0)
        balances[loan.id]=next
    }
}
