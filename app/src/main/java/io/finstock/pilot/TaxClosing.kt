package io.finstock.pilot

import java.time.LocalDate

// Use the current revision, as in the profit report. A user-entered deadline
// can fall before the end of the period. Until either occurs only cash is shown.
internal fun TaxBill.pendingAt(day:String)=end>day && due>day

internal fun List<Figure>.taxTotal():Long?=try {sumKnown()} catch(_:ArithmeticException) {null}

internal data class TaxClosing(
    val profile:String,
    val unpaid:List<Figure>,
    val late:List<Figure>,
    val today:List<Figure>,
    val later:List<Figure>,
    val excess:List<Figure>,
    val early:List<Figure>
) {
    fun sections()=listOf(
        "К оплате" to unpaid,
        "В том числе просрочено" to late,
        "В том числе срок в этот день" to today,
        "В том числе срок позже" to later,
        "Переплата" to excess,
        "Уплачено до конца периода и срока" to early
    )
    fun details()=sections().drop(1).flatMap {(label,rows)->
        rows.map {it.copy(title=profile+" · "+label+" · "+it.title)}
    }
}

internal fun Taxes.closingTaxes(day:String):List<TaxClosing> {
    LocalDate.parse(day)
    val paid=mutableMapOf<String,Long>()
    for(p in payments) if(cash.getValue(p.document).revision.day<=day)
        paid[p.bill]=Math.addExact(paid[p.bill] ?: 0L,p.amount)
    val bills=latest.filter {!it.pendingAt(day) || it.id in paid}
        .sortedWith(compareBy<TaxBill> {it.due}.thenBy {it.id})
    return listOf(true,false).mapNotNull {business->
        val group=bills.filter {it.business==business}
        if(group.isEmpty()) return@mapNotNull null
        val unpaid=mutableListOf<Figure>()
        val late=mutableListOf<Figure>()
        val today=mutableListOf<Figure>()
        val later=mutableListOf<Figure>()
        val excess=mutableListOf<Figure>()
        val early=mutableListOf<Figure>()
        for(b in group) {
            val amount=paid[b.id] ?: 0L
            val pending=b.pendingAt(day)
            val rest=b.total-amount
            if(!pending && rest==0L) continue
            val review=if(!b.confirmed || stale(b)) " · требует сверки" else ""
            val caption=b.name+" · "+b.regime+" · срок "+dateLabel(b.due)+review
            val row=Figure(day,caption,if(pending) amount else kotlin.math.abs(rest),b.id,origin=ReportOrigin.TAX)
            when {
                pending -> early.add(row)
                rest<0L -> excess.add(row)
                else -> {
                    unpaid.add(row)
                    when {
                        b.due<day -> late.add(row)
                        b.due==day -> today.add(row)
                        else -> later.add(row)
                    }
                }
            }
        }
        TaxClosing(if(business) "ИП" else "Личные",unpaid,late,today,later,excess,early)
    }
}
