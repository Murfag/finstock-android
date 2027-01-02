package io.finstock.pilot

internal val Wallet.isLoanSettlement get()=id.startsWith("loan-")

private const val INCREASE="pm-i-"
internal fun PmRow.loanDocument()=when(this["source"]) {
    "4" -> INCREASE+id
    "2","3" -> "pm-d-"+id
    else -> throw IllegalArgumentException("Unknown loan movement")
}

// Only an imported and linked increase can add to an existing principal.
// Never let an everyday payment turn a receivable into spendable funds.
internal fun Ledger.verifyLoans() {
    val loans=wallets.filter {it.isLoanSettlement}.associateBy {it.id}
    if(loans.isEmpty()) return
    require(wallets.any {!it.archived && !it.isLoanSettlement})

    val byId=wallets.associateBy {it.id}
    val balances=mutableMapOf<String,Long>()
    for(w in loans.values) {
        if(w.isTradeOpening) {
            w.checkPrincipal()
            balances[w.id]=w.opening
        } else require(w.currency=="RUB" && w.opening==0L && w.type in listOf(LOAN,"Другое"))
    }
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
        val lent=if(loan.isTradeOpening) loan.opening>0 else loan.type!=LOAN
        val increase=p.revision.document.startsWith(INCREASE)
        if(loan.isTradeOpening) require(!increase && p.revision.day>loan.since)
        if(increase) require(old!=null && p.revision.source=="FinancePM" && p.revision.version==1)
        require((change>0)==(if(old==null || increase) lent else !lent))
        require(if(lent) next>=0 else next<=0)
        balances[loan.id]=next
    }
}
