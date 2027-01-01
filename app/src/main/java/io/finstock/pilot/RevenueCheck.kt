package io.finstock.pilot

// The rows keep receipt IDs, not deal IDs. One receipt can settle several
// sales in different months or remain partly unallocated.
internal data class RevenueCheck(
    val received:List<Figure>,
    val deferred:List<Figure>,
    val earlier:List<Figure>,
    val reconciled:Boolean
) {
    fun total(rows:List<Figure>)=runCatching {rows.sumKnown()}.getOrNull()
    val result=runCatching {
        Math.addExact(Math.subtractExact(requireNotNull(received.sumKnown()),requireNotNull(deferred.sumKnown())),
            requireNotNull(earlier.sumKnown()))
    }.getOrNull()
}

internal fun SalesState.revenueCheck(range:ClosedRange<String>,client:String,revenue:List<Figure>):RevenueCheck {
    val recognized=revenue.associateBy {it.document}
    val shares=mutableMapOf<String,Long>()
    val covered=mutableMapOf<String,Long>()
    // Only credits backing the report's recognized deals participate.
    // Never expose a later assignment or a later customer payment.
    for(part in data.credits) {
        if(part.deal !in recognized) continue
        val link=receipts[part.document] ?: continue
        if(client.isNotBlank() && link.party!=client) continue
        if(cash.getValue(part.document).revision.day>range.endInclusive) continue
        shares[part.document]=Math.addExact(shares[part.document] ?: 0L,part.amount)
        covered[part.deal]=Math.addExact(covered[part.deal] ?: 0L,part.amount)
    }
    val received=mutableListOf<Figure>()
    val deferred=mutableListOf<Figure>()
    val earlier=mutableListOf<Figure>()
    val names=trade.data.directory.associate {it.id to it.name}
    for((doc,link) in receipts) {
        if(client.isNotBlank() && link.party!=client) continue
        val payment=cash.getValue(doc)
        val day=payment.revision.day
        if(day>range.endInclusive) continue
        val part=shares[doc] ?: 0L
        if(day<range.start && part==0L) continue
        val name=names.getValue(link.party)
        val row=Figure(day,name+" · платёж "+doc.take(8),payment.amount,doc)
        val full=" · весь платёж "+rubles(payment.amount)
        if(day<range.start) {
            earlier.add(row.copy(title=name+" · учтено из прежней оплаты"+full,value=part))
        } else {
            received.add(row)
            val balance=Math.subtractExact(payment.amount,part)
            if(balance>0) deferred.add(row.copy(title=name+" · вне выручки периода"+full,value=balance))
        }
    }
    val matched=recognized.size==revenue.size && revenue.all {it.day in range && covered[it.document]==it.value}
    return RevenueCheck(received,deferred,earlier,matched)
}
