package io.finstock.pilot

import java.time.LocalDate

// A deadline gap is historical. A later payment reduces the current
// remainder but cannot change what had reached the card on that day.
internal data class StatementTarget(
    val amount:Long?, val due:String, val remaining:Long?, val gap:Long?
) {
    val needsReview get()=remaining!=0L || due.isEmpty()
}

internal data class StatementReview(
    val wallet:Wallet, val terms:Contract, val credited:Long,
    val mandatory:StatementTarget, val grace:StatementTarget, val payments:List<Posted>
) {
    val needsReview get()=mandatory.needsReview || grace.needsReview
    val missedDeadline get()=(mandatory.gap ?: 0L)>0 || (grace.gap ?: 0L)>0
    fun creditedAt(target:StatementTarget,through:String):Long? =
        target.due.takeIf {it.isNotEmpty() && it<=through}?.let {payments.creditedThrough(it)}
    val firstOpenDate get()=listOf(mandatory,grace)
        .filter {it.needsReview && it.due.isNotEmpty()}.minOfOrNull {it.due}
}

// Date filters payments and period starts. A correction replaces the
// statement for all dates, as it does in the individual statement view.
internal fun Ledger.cardCalendar(through:String):List<StatementReview> {
    LocalDate.parse(through)
    val accounts=wallets.filterNot {it.archived || it.isLoanSettlement}.associateBy {it.id}
    val periods=currentStatements().filter {it.wallet in accounts && it.start<=through}
        .associateBy {it.wallet to it.end}
    if(periods.isEmpty()) return emptyList()
    val links=settlements.mapNotNull {entry->
        val key=entry.wallet to entry.statementEnd
        if(key in periods) entry.document to key else null
    }.toMap()
    val byPeriod=mutableMapOf<Pair<String,String>,MutableList<Posted>>()
    for(post in live) {
        if(post.revision.day>through) continue
        val key=links[post.revision.document] ?: continue
        if(post.target==key.first) byPeriod.getOrPut(key) {mutableListOf()}.add(post)
    }
    return periods.map { (key,c)->
        val rows=byPeriod[key].orEmpty()
        val paid=rows.creditedThrough(through)
        fun target(amount:Long?,date:String)=StatementTarget(
            amount,date,amount?.let {(it-paid).coerceAtLeast(0L)},
            if(amount==null || date.isBlank() || date>through) null
            else (amount-rows.creditedThrough(date)).coerceAtLeast(0L)
        )
        StatementReview(accounts.getValue(c.wallet),c,paid,target(c.minimumDue,c.due),
            target(c.graceAmount,c.graceDate),rows)
    }.sortedWith(compareBy<StatementReview> {!it.needsReview}
        .thenBy {it.firstOpenDate==null}.thenBy {it.firstOpenDate}
        .thenBy {it.wallet.name}.thenByDescending {it.terms.end}.thenBy {it.wallet.id})
}
