package io.finstock.pilot

// The most recent bill revision is used for all dates, just as in the profit
// report. A payment before both the deadline and period end is an advance until recognition.
internal data class TaxPosition(
    val bill:TaxBill,val opening:Long,val charge:Long,val paid:Long,val closing:Long,
    val through:String,val needsReview:Boolean
) {
    val advance get()=bill.pendingAt(through)
    val overdue get()=closing>0L && bill.due<through
    private val label get()=bill.name+" · версия "+bill.version+" · срок "+dateLabel(bill.due)+
        (if(needsReview) " · требует сверки" else "")
    fun figure()=Figure(through,label,kotlin.math.abs(closing),bill.id,origin=ReportOrigin.TAX)
    fun lines(first:String):List<Figure> {
        val row=figure()
        return buildList {
            if(opening!=0L) add(row.copy(day=first,title="На начало · "+label,value=opening))
            val day=minOf(bill.end,bill.due)
            if(day in first..through) add(row.copy(day=day,title=(if(day<bill.end) "Наступил срок · " else "Начислено · ")+label,value=charge))
            if(paid!=0L) add(row.copy(title="Оплачено за период · "+label,value=-paid))
            val state=when {
                advance -> "Аванс"
                closing<0L -> "Переплата"
                overdue -> "Просрочено"
                closing>0L -> "К оплате"
                else -> "Закрыто"
            }
            add(row.copy(title="На конец · "+state+" · "+label,value=closing))
        }
    }
}

internal fun Taxes.positions(first:String,last:String):List<TaxPosition> {
    require(first<=last)
    val previous=mutableMapOf<String,Long>()
    val current=mutableMapOf<String,Long>()
    for(p in payments) {
        val day=cash.getValue(p.document).revision.day
        if(day>last) continue
        val bucket=if(day<first) previous else current
        bucket[p.bill]=Math.addExact(bucket[p.bill] ?: 0L,p.amount)
    }
    return latest.mapNotNull {bill->
        if(!bill.business) return@mapNotNull null
        val prior=previous[bill.id] ?: 0L
        val paid=current[bill.id] ?: 0L
        val day=minOf(bill.end,bill.due)
        val opening=(if(day<first) bill.total else 0L)-prior
        if(opening==0L && paid==0L && day !in first..last) return@mapNotNull null
        val charge=if(day in first..last) bill.total else 0L
        val closing=Math.subtractExact(Math.addExact(opening,charge),paid)
        TaxPosition(bill,opening,charge,paid,closing,last,!bill.confirmed || stale(bill))
    }
}
