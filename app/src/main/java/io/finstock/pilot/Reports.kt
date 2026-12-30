package io.finstock.pilot

import androidx.room.withTransaction
import java.math.BigDecimal
import java.math.RoundingMode

val methods=listOf("По экземпляру","Средняя","FIFO")

private class CostLayer(var quantity:BigDecimal,var cost:Long?) {
    fun take(units:BigDecimal):Long? {
        require(units<=quantity && units.signum()>0)
        val amount=cost?.let {(it.toBigDecimal()*units).divide(quantity,0,RoundingMode.HALF_UP).longValueExact()}
        cost=if(amount==null) null else Math.subtractExact(requireNotNull(cost),amount)
        quantity-=units
        return amount
    }
}
private fun plusKnown(a:Long?,b:Long?)=if(a==null || b==null) null else Math.addExact(a,b)

data class Evaluation(val movements:Map<String,Long?>,val stockValues:Map<Pair<String,String>,Long?>)
fun SalesState.replay(method:String,end:String,usage:Map<String,List<Usage>>):Evaluation {
    val moves=stock.moves.filter {it.day<=end}
    val costs=mutableMapOf<String,Long?>()
    val values=mutableMapOf<Pair<String,String>,Long?>()
    val reversed=moves.filter {it.reason=="Отмена выбытия"}.map {it.reference}.toSet()
    val layers=mutableMapOf<Pair<String,String>,ArrayDeque<CostLayer>>()
    val completed=shop.stages.associateBy {it.id}
    val out=shop.outputs.groupBy {it.action}
    val inputs=mutableMapOf<String,MutableList<StockMove>>()
    val newCosts=mutableMapOf<String,Long?>()
    for(m in moves) {
        if(m.action in reversed || m.reason=="Отмена выбытия") continue
        val row=items.getValue(m.item)
        val key=row.variant to row.place
        val queue=layers.getOrPut(key) {ArrayDeque()}
        val delta=number(m.after)-number(m.before)
        val charge=when {
            method==methods.first()->m.amount
            delta.signum()>0->{
                if(m.reason=="Выпуск" && m.reference in completed && row.id !in newCosts) {
                    val stage=completed.getValue(m.reference)
                    val products=out.getValue(stage.id)
                    val result=costsByOutput(stage.direct,usage.getValue(stage.id),inputs.getValue(stage.id),
                        products.map {number(it.weight,12)},products.map {it.direct})
                    products.forEachIndexed {i,r->newCosts[r.item]=result[i]}
                }
                val price=if(row.id in newCosts) newCosts[row.id] else m.amount
                if(method==methods[1] && queue.isNotEmpty()) {
                    queue.first().quantity+=delta
                    queue.first().cost=plusKnown(queue.first().cost,price)
                } else queue.addLast(CostLayer(delta,price))
                price
            }
            else->{
                var remaining=-delta
                var used:Long?=0L
                while(remaining.signum()>0) {
                    val layer=queue.first()
                    val units=minOf(layer.quantity,remaining)
                    used=plusKnown(used,layer.take(units))
                    if(layer.quantity.signum()==0) queue.removeFirst()
                    remaining-=units
                }
                used
            }
        }
        costs[m.id]=charge
        if(m.reason==USE) inputs.getOrPut(m.reference) {mutableListOf()}.add(m.copy(amount=charge))
        if(method!=methods.first()) values[key]=queue.fold<CostLayer,Long?>(0L) {a,r->plusKnown(a,r.cost)}
    }
    if(method==methods.first()) {
        stock.on(end).filter {it.quantity.signum()>0}.groupBy {it.item.variant to it.item.place}.forEach {(k,l)->
            values[k]=l.fold<OnHand,Long?>(0L) {a,r->plusKnown(a,r.remainingCost)}
        }
    }
    return Evaluation(costs,values)
}

data class Figure(val day:String,val title:String,val value:Long?,val document:String="")
fun List<Figure>.sumKnown():Long?=fold<Figure,Long?>(0L) {a,r->plusKnown(a,r.value)}
data class PeriodResult(val earned:List<Figure>,val expected:List<Figure>,val common:List<Figure>,
    val taxes:List<Figure>,val privateIncome:List<Figure>,val revenue:List<Figure>,val hours:BigDecimal,
    val timed:List<Figure>,val inventory:List<Figure>,val adjustments:Int) {
    val gross=earned.sumKnown()
    val before=plusKnown(gross,common.sumKnown()?.let {Math.negateExact(it)})
    val net=plusKnown(before,taxes.sumKnown()?.let {Math.negateExact(it)})
    val personal=plusKnown(net,privateIncome.sumKnown())
    val hourly=earnedPerHour(timed.sumKnown(),hours)
    val noTime=earned.size-timed.size
}

data class Analytics(val sales:SalesState,val tax:Taxes,val usage:Map<String,List<Usage>>) {
    val book=sales.trade.book
    val allocated=sales.trade.data.links.map {it.document}.toSet()+tax.payments.map {it.document}
    val results by lazy {sales.data.deals.associate {it.id to sales.result(it)}}
    val events by lazy {sales.stock.moves.filter {it.reason in listOf(SHIP,USE)}.groupBy {it.reference}}
    val shipments by lazy {sales.data.transfers.groupBy {it.deal}}
    fun report(first:String,last:String,method:String,client:String=""):PeriodResult {
        require(first<=last && method in methods)
        val range=first..last
        val e=sales.replay(method,last,usage)
        val earned=mutableListOf<Figure>()
        val timed=mutableListOf<Figure>()
        val revenue=mutableListOf<Figure>()
        val expected=mutableListOf<Figure>()
        val common=mutableListOf<Figure>()
        val personal=mutableListOf<Figure>()
        var hours=BigDecimal.ZERO
        for(d in sales.data.deals.filter {client.isBlank() || it.customer==client}) {
            val r=results.getValue(d.id)
            val date=r.fulfilled ?: continue
            if(date>last) continue
            val profit=if(method==methods.first()) r.expected else {
                val moves=shipments[d.id].orEmpty().flatMap {events[it.id].orEmpty()}
                val costs=moves.fold<StockMove,Long?>(Math.addExact(d.direct,d.shipping)) {a,m->plusKnown(a,e.movements[m.id])}
                costs?.let {Math.subtractExact(r.total,it)}
            }
            val title=sales.trade.name(d.customer)+" · "+d.service.ifBlank {"Продажа"}+" · "+d.id.take(6)
            val whenPaid=r.recognized
            if(whenPaid==null || whenPaid>last) {
                if(date in range) expected.add(Figure(date,title,profit,d.id))
            } else if(whenPaid in range) {
                val figure=Figure(whenPaid,title,profit,d.id)
                earned.add(figure)
                revenue.add(figure.copy(value=r.total))
                if(r.hours!=null) {timed.add(figure);hours+=r.hours}
            }
        }
        if(client.isBlank()) for(row in book.live.filter {it.revision.day in range && it.revision.document !in allocated}) {
            val rev=row.revision
            val cost=book.valuation.costs.getValue(rev.document)
            val figure=Figure(rev.day,rev.label+" · "+rev.title,cost.rub,rev.document)
            if(rev.business && rev.kind==0) common.add(figure)
            if(rev.business && row.fee>0) common.add(figure.copy(title="Комиссия",value=cost.fee))
            if(!rev.business && rev.kind==1) personal.add(figure)
        }
        val bills=tax.latest.filter {client.isBlank() && it.business && it.end in range}
        val obligations=bills.map {Figure(it.end,it.name,it.total,it.id)}
        val inventory=e.stockValues.map { (key,value)->
            Figure(last,sales.trade.item(key.first).name+" · "+sales.stock.places.first {it.id==key.second}.name,value)
        }
        return PeriodResult(earned,expected,common,obligations,personal,revenue,hours,timed,inventory,
            bills.count { !it.confirmed || tax.stale(it) })
    }
}
suspend fun PilotDb.analytics()=withTransaction {
    val sales=salesState()
    Analytics(sales,taxes(),sales.shop.stages.associate {it.id to workshopDao().used(it.id)})
}
