package io.finstock.pilot

import androidx.room.withTransaction

internal data class RevisionInput(val bill:String,val version:Int,val prices:List<Long>,val weights:List<String>,
    val freight:Long,val carrier:String?,val reason:String,val day:String)
internal data class PurchaseReview(val input:RevisionInput,val previous:Purchase,val affected:List<String>)
private class PreviewComplete(val review:PurchaseReview):RuntimeException()

// Execute exactly the same repricing rules for the confirmation and the preview.
// An exception must leave the outermost transaction to prevent Room from committing the trial.
internal suspend fun PilotDb.purchaseReview(input:RevisionInput,confirm:PurchaseReview?=null):PurchaseReview {
    try {
        return withTransaction {
            val before=salesState()
            val old=before.trade.data.latest.single {it.id==input.bill}
            val used=before.stock.moves.groupBy {it.item}
            val lines=mutableListOf<String>()
            Purchases(this@purchaseReview).revise(input.bill,input.version,input.prices,input.weights,input.freight,
                input.carrier,input.reason,input.day)
            val after=salesState()
            val prev=before.stock.on("9999-12-31").associateBy {it.item.id}
            val next=after.stock.on("9999-12-31").associateBy {it.item.id}
            val changed=linkedSetOf<String>()
            val issued=before.stock.moves.filter {it.reason==RECEIPT && it.reference==old.id}
            for(m in issued) changed.add(m.item)
            val yields=before.shop.outputs.groupBy {it.action}
            val documents=before.data.transfers.associate {it.id to it.deal}
            val deals=linkedSetOf<String>()
            val queue=ArrayDeque(changed)
            while(queue.isNotEmpty()) {
                for(m in used[queue.removeFirst()].orEmpty()) {
                    if(m.reason!=USE && m.reason!=SHIP) continue
                    documents[m.reference]?.let {deals.add(it)}
                    for(y in yields[m.reference].orEmpty()) if(changed.add(y.item)) queue.addLast(y.item)
                }
            }
            if(old.day!=input.day) lines+="Приёмка · "+dateLabel(old.day)+" → "+dateLabel(input.day)
            val names=before.stock.catalog.variants.associate {it.id to it.name}
            for(id in changed) {
                val a=prev.getValue(id)
                val b=next.getValue(id)
                val name=names.getValue(a.item.variant)
                lines+=(if(a.item.source==RECEIPT) "Приход" else "Выпуск")+" · "+name+" · "+id.take(8)+
                    " · "+rubles(a.item.cost)+" → "+rubles(b.item.cost)
                if(b.quantity.signum()>0) lines+="Остаток · "+rubles(a.remainingCost)+" → "+rubles(b.remainingCost)
            }
            for(d in before.data.deals.filter {it.id in deals}) {
                val a=before.result(d)
                val b=after.result(d)
                val status=when {
                    b.recognized!=null -> "прибыль"
                    b.fulfilled!=null -> "ожидается"
                    else -> "исполнено частично"
                }
                lines+="Продажа · "+d.id.take(8)+" · "+before.trade.name(d.customer)+" · "+status+
                    if(b.fulfilled!=null) " · "+rubles(a.expected)+" → "+rubles(b.expected) else ""
            }
            val reviewed=PurchaseReview(input,old,lines)
            if(confirm==null) throw PreviewComplete(reviewed)
            check(confirm==reviewed) {"Влияние исправления изменилось"}
            reviewed
        }
    } catch(r:PreviewComplete) {
        return r.review
    }
}
