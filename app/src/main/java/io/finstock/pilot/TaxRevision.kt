package io.finstock.pilot

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

// The business report recognises a liability at the end of its period.
// Use signed contributions, not payments or due dates. Compare totals
// after overrides even when the two bills belong to different years.
internal data class TaxMonthChange(val month:String,val before:Long,val after:Long) {
    val profitDelta=Math.subtractExact(before,after)
    fun label():String {
        val period=month.substringAfter('-')+"."+month.substringBefore('-')
        val signed=if(profitDelta>0L) "+"+rubles(profitDelta) else rubles(profitDelta)
        return period+" · изменение чистой прибыли "+signed
    }
}

internal fun TaxBill.monthChanges(next:TaxBill):List<TaxMonthChange> {
    require(next.id==id && next.version==version+1 && next.business==business)
    require(total>=0 && next.total>=0)
    if(!business) return emptyList()
    val from=end.take(7)
    val to=next.end.take(7)
    return listOf(from,to).distinct().sorted().map {month->
        TaxMonthChange(month,if(month==from) total else 0L,if(month==to) next.total else 0L)
    }
}

@Composable
internal fun TaxMonthImpact(before:TaxBill,after:TaxBill) {
    if(before.business!=after.business || after.start>after.end || after.total<0L) return
    if(before.end==after.end && before.total==after.total && before.due==after.due) return
    if(before.end!=after.end) Text("Конец периода · "+dateLabel(before.end)+" → "+dateLabel(after.end))
    if(before.due!=after.due) Text("Срок платежа · "+dateLabel(before.due)+" → "+dateLabel(after.due))
    if(!before.business) {
        Text("Личное обязательство не меняет прибыль ИП.")
        return
    }
    Text("Влияние этой версии на прибыль ИП",style=MaterialTheme.typography.titleMedium)
    for(row in before.monthChanges(after)) Text(row.label())
    Text("Начисление учитывается на конец периода. Платежи и прибыль до налогов не меняются.")
}

// The user may have removed an override or introduced a new one. Regardless
// of that choice, do not save a correction against a different balance.
internal data class TaxRevisionReview(
    val original:TaxBill,val proposal:TaxBill,
    val allocations:Map<String,Long>,val sourceRevisions:Map<String,Int?>,
    val documents:Map<String,TaxBasis>,val shared:List<SharedEvidence>
)

internal fun Taxes.revisionReview(next:TaxBill,items:List<TaxBasis>):TaxRevisionReview? {
    val prior=latest.firstOrNull {it.id==next.id} ?: return null
    val documents=items.associateBy {it.document}
    require(documents.size==items.size)
    val keys=documents.keys+sources(prior).map {it.document}
    return TaxRevisionReview(prior,next,payments.filter {it.bill==prior.id}.associate {it.document to it.amount},
        keys.associateWith {cash[it]?.revision?.version},documents,sharedEvidence(next,items))
}
