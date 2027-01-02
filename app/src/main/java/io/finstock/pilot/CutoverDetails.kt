package io.finstock.pilot

import java.math.BigDecimal

/** Compare as multisets. A second identical row is still a second observation. */
internal fun controlDelta(before:List<String>,after:List<String>):List<String> {
    fun extra(left:List<String>,right:List<String>,marker:String):List<String> {
        val remaining=right.groupingBy {it}.eachCount().toMutableMap()
        return buildList {
            for(line in left) {
                val n=remaining[line] ?: 0
                if(n>0) remaining[line]=n-1 else add(marker+line)
            }
        }
    }
    return extra(before,after,"Было · ")+extra(after,before,"Стало · ")
}

/** Internal view only. Never reuse this for a customer quotation. */
internal fun SalesState.cutoverDetails(active:List<OnHand>,sources:List<SourceRow>,identify:Boolean=false):List<String> {
    val places=stock.places.associate {it.id to it.name}
    val variants=stock.catalog.variants.associateBy {it.id}
    val customers=trade.data.directory.associate {it.id to it.name}
    val orders=data.orders.associateBy {it.id}
    val deals=data.deals.associateBy {it.id}
    val soldByOrder=data.lines.groupBy {deals.getValue(it.deal).orderId to it.variant}
    val result=mutableListOf<String>()
    for((source,rows) in sources.groupBy {it.source}.toSortedMap()) {
        val title=when {
            source.startsWith("pm-")->"FinancePM"
            source.startsWith("note-")->"Блокнот"
            source.startsWith(TRADE_CHANGE_SOURCE)->"Исправления начального долга"
            else->"Другой источник"
        }
        result.add("Источник · $title · строк ${rows.size} · $source")
    }
    for(b in shop.batches.filter {it.state!=FINISHED}) {
        val ref=if(b.orderRef.isBlank()) "" else " · заказ "+b.orderRef
        result.add("Производство · ${b.state} · этап ${b.stage} · ${b.id} · ${b.recipe} v${b.version} · ${b.qty}$ref")
    }
    // Parts already assigned to a sale must not also appear as unassigned quantities.
    for(line in data.ordered) {
        val order=orders.getValue(line.orderId)
        val sold=soldByOrder[line.orderId to line.variant].orEmpty().fold(BigDecimal.ZERO) {a,l->a+number(l.quantity)}
        val left=number(line.quantity)-sold
        if(left.signum()>0) {
            val due=if(order.due.isBlank()) "" else " · срок "+order.due
            result.add("Осталось оформить по заказу · ${order.id} · ${customers.getValue(order.customer)} · "+
                "${variants.getValue(line.variant).name} · ${left.label()} ${line.unit}$due")
        }
    }
    val shipmentDeals=data.transfers.associate {it.id to it.deal}
    val shipped=data.delivered.groupBy {shipmentDeals.getValue(it.delivery) to it.variant}
    for(line in data.lines) {
        val sent=shipped[line.deal to line.variant].orEmpty().fold(BigDecimal.ZERO) {a,l->a+number(l.quantity)}
        val left=number(line.quantity)-sent
        if(left.signum()<=0) continue
        val d=deals.getValue(line.deal)
        val label=if(d.service.isNotBlank()) "Оказать услугу · "+d.service
                  else "Отгрузить · "+variants.getValue(line.variant).name
        val ref=if(d.orderId.isBlank()) "" else " · заказ "+d.orderId
        result.add("$label · ${left.label()} ${line.unit} · ${customers.getValue(d.customer)} · сделка ${d.id}$ref")
    }
    for(row in active) {
        val item=row.item
        val v=variants.getValue(item.variant)
        val cost=row.remainingCost?.let {display(it)+" RUB"} ?: "без стоимости"
        val unit=stock.catalog.typeOf(v).unit
        val identity=if(identify) " · склад "+item.place+" · позиция "+item.variant else ""
        result.add("Экземпляр · ${places.getValue(item.place)} · ${v.name} · ${row.quantity.label()} $unit · "+
            "$cost · ${item.batch} · ${item.id}"+identity)
    }
    return result
}
