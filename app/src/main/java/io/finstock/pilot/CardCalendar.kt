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
    // Posting order within a day is not guaranteed, especially after import.
    // Compute each crossing once, after grouping the net credits by day.
    val days:List<CreditDay> by lazy {
        val daily=sortedMapOf<String,Long>()
        for(payment in payments) {
            val date=payment.revision.day
            val value=requireNotNull(payment.received)
            require(value>0L)
            daily[date]=Math.addExact(daily[date] ?: 0L,value)
        }
        var running=0L
        daily.map { (date,value)->
            val before=running
            running=Math.addExact(before,value)
            fun reached(target:StatementTarget)=target.amount?.let {it>before && it<=running}==true
            CreditDay(date,value,running,reached(mandatory),reached(grace))
        }.also {check(running==credited)}
    }
    val needsReview get()=mandatory.needsReview || grace.needsReview
    val missedDeadline get()=(mandatory.gap ?: 0L)>0 || (grace.gap ?: 0L)>0
    fun creditedAt(target:StatementTarget,through:String):Long? =
        target.due.takeIf {it.isNotEmpty() && it<=through}?.let {payments.creditedThrough(it)}
    val firstOpenDate get()=listOf(mandatory,grace)
        .filter {it.needsReview && it.due.isNotEmpty()}.minOfOrNull {it.due}
}

internal data class CreditDay(val date:String,val amount:Long,val total:Long,
                              val metMandatory:Boolean,val metGrace:Boolean)

// Compare calendar dates only. This is not a decision on the bank's grace period.
internal fun StatementTarget.completion(day:String?):String? {
    if(amount==null) return null
    if(amount==0L) return "Платёж не требуется по указанной сумме"
    if(day==null) return null
    val label="Сумма набрана "+dateLabel(day)
    if(due.isEmpty()) return label
    val days=LocalDate.parse(day).toEpochDay()-LocalDate.parse(due).toEpochDay()
    return label+when {
        days==0L -> " · в день срока"
        days<0L -> " · до срока"
        else -> " · позже срока на "+days+" дн."
    }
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

internal data class CardCredits(val wallet:Wallet,val start:String,val entries:List<UnlinkedCredit>) {
    val total=entries.sumOf {it.credit.toBigInteger()}.toBigDecimal(2).toPlainString().replace('.',',')
}

internal data class CardOverview(val periods:List<StatementReview>,val pending:List<CardCredits>)

internal fun Ledger.cardOverview(through:String):CardOverview {
    val periods=cardCalendar(through)
    if(periods.isEmpty()) return CardOverview(periods,emptyList())
    val credits=unlinkedCredits(through,periods.map {it.terms})
    val pending=periods.groupBy {it.wallet.id}.mapNotNull {(id,rows)->
        val entries=credits[id] ?: return@mapNotNull null
        CardCredits(rows.first().wallet,rows.minOf {it.terms.start},entries)
    }.sortedWith(compareBy<CardCredits> {it.wallet.name}.thenBy {it.wallet.id})
    return CardOverview(periods,pending)
}
