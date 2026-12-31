package io.finstock.pilot

import java.math.BigDecimal
import java.time.LocalDate

/** Validate both sides of each sale before the preview can be confirmed. */
internal fun SalesState.checkSales() {
    val orders=data.orders.associateBy {it.id}
    val ordered=data.ordered.groupBy {it.orderId}
    val deals=data.deals.associateBy {it.id}
    val transfers=data.transfers.associateBy {it.id}
    val delivered=data.delivered.groupBy {it.delivery}
    val customers=trade.data.directory.map {it.id}.toSet()
    val variants=stock.catalog.variants.associateBy {it.id}
    val units=stock.catalog.units.associateBy {it.symbol}
    // Exclude only valid stage issues. A damaged delivery must still be
    // rejected, including a service whose consumables are optional.
    val dispatched=stock.moves.filter {(it.reason==SHIP || it.reason==USE) && !it.stageDebit}.groupBy {it.reference}
    fun expect(ok:Boolean,where:String) {if(!ok) throw ImportIssue(where)}
    fun product(p:Sold,at:String) {
        val v=variants[p.variant] ?: throw ImportIssue(at+" · variant · нет товара")
        val type=stock.catalog.typeOf(v)
        expect(type.role!="Услуга" && type.unit==p.unit,at+" · unit")
        expect(runCatching {units.getValue(p.unit).read(p.quantity).signum()>0 && p.total()>0}.getOrDefault(false),
            at+" · quantity или price")
    }
    for(o in data.orders) {
        val at="CustomerOrder · "+o.id.take(12)
        expect(o.customer in customers,at+" · customer")
        expect(o.due.isBlank() || runCatching {LocalDate.parse(o.due)>=LocalDate.parse(o.day)}.getOrDefault(false),
            at+" · due")
        expect(!ordered[o.id].isNullOrEmpty(),at+" · Ordered · нет строк")
    }
    for((i,p) in data.ordered.withIndex()) {
        val at="Ordered · строка "+(i+2)
        expect(p.orderId in orders,at+" · orderId")
        product(Sold(p.orderId,p.variant,p.quantity,p.price,p.unit),at)
    }
    for(d in data.deals) {
        val at="Deal · "+d.id.take(12)
        expect(d.customer in customers && d.currency=="RUB",at+" · customer или currency")
        expect(d.direct>=0L && d.freight>=0L && d.compensation in 0..d.freight &&
            (!d.clientPays || d.compensation==0L),at+" · direct, freight или compensation")
        expect(d.kg.isBlank() || runCatching {number(d.kg).signum()>0}.getOrDefault(false),at+" · kg")
        expect(sold(d.id).isNotEmpty(),at+" · Sold · нет строк")
        if(d.service.isNotBlank()) expect(sold(d.id).size==1 && d.orderId.isBlank(),at+" · service")
        if(d.orderId.isNotBlank()) {
            val o=orders[d.orderId] ?: throw ImportIssue(at+" · orderId")
            expect(d.customer==o.customer && o.day<=d.day,at+" · заказ на другого клиента или более позднюю дату")
        }
    }
    val demand=mutableMapOf<Pair<String,String>,BigDecimal>()
    for((i,p) in data.lines.withIndex()) {
        val at="Sold · строка "+(i+2)
        val d=deals[p.deal] ?: throw ImportIssue(at+" · deal")
        if(d.service.isBlank()) product(p,at)
        else expect(p.unit=="услуга" && p.quantity=="1" && runCatching {p.total()>0}.getOrDefault(false),
            at+" · услуга · quantity, unit или price")
        if(d.orderId.isNotBlank()) {
            val plan=ordered.getValue(d.orderId).singleOrNull {it.variant==p.variant}
                ?: throw ImportIssue(at+" · variant · нет в заказе")
            val key=d.orderId to p.variant
            val total=(demand[key] ?: BigDecimal.ZERO)+number(p.quantity)
            expect(total<=number(plan.quantity),at+" · Ordered · превышение количества по заказу")
            demand[key]=total
        }
    }
    val cancelled=stock.moves.filter {it.reason=="Отмена выбытия"}.map {it.reference}.toSet()
    for(m in stock.moves) {
        if(m.action.startsWith("delivery/")) expect(m.reference in transfers && m.action=="delivery/"+m.reference &&
            m.reason in setOf(SHIP,USE) && m.action !in cancelled,"StockMove · "+m.id.take(12)+" · Handover · отгрузка")
    }
    for((id,rows) in delivered) {
        val h=transfers[id] ?: throw ImportIssue("Delivered · delivery · нет отгрузки")
        for(p in rows) {
            val line=sold(h.deal).singleOrNull {it.variant==p.variant} ?: throw ImportIssue("Delivered · variant · нет в продаже")
            expect(line.unit==p.unit && runCatching {number(p.quantity).signum()>0}.getOrDefault(false),
                "Delivered · "+id.take(12)+" · unit или quantity")
        }
    }
    for(h in data.transfers) {
        val at="Handover · "+h.id.take(12)
        val d=deals[h.deal] ?: throw ImportIssue(at+" · deal")
        val rows=delivered[h.id].orEmpty()
        expect(h.day>=d.day && rows.isNotEmpty(),at+" · day или Delivered")
        val service=d.service.isNotBlank()
        val actual=mutableMapOf<String,BigDecimal>()
        for(m in dispatched[h.id].orEmpty()) {
            expect(m.action=="delivery/"+h.id && m.day==h.day && m.place==h.place &&
                m.reason==(if(service) USE else SHIP),at+" · StockMove · день, склад или назначение")
            val key=items.getValue(m.item).variant
            actual[key]=(actual[key] ?: BigDecimal.ZERO)+number(m.before)-number(m.after)
        }
        if(service) expect(rows.size==1 && rows.single().quantity=="1",at+" · Delivered · исполнение услуги")
        else expect(actual.size==rows.size && rows.all {actual[it.variant]?.compareTo(number(it.quantity))==0},
            at+" · Delivered · количество не совпадает с движениями склада")
    }
    for(d in data.deals) expect(sold(d.id).all {pending(it).signum()>=0},"Delivered · превышение объёма продажи")
}
