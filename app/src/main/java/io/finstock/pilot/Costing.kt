package io.finstock.pilot

import java.math.BigDecimal
import java.math.RoundingMode

data class CostResult(val method:String,val used:Long?,val left:Long?,val revenue:Long?) {
    val profit=if(revenue!=null && used!=null) Math.subtractExact(revenue,used) else null
}

// One variant and one warehouse. Recompute from the event stream without writing to stock.
fun Stock.compare(variant:String,place:String,day:String,revenue:Long?):List<CostResult> {
    if(moves.any {it.day<=day && it.reason==RELOCATE}) return compareAcrossSites(variant,place,day,revenue)
    val selected=items.filter { it.variant==variant && it.place==place }.map { it.id }.toSet()
    val past=moves.filter { it.item in selected && it.day<=day }
    val reversed=past.filter { it.reason=="Отмена выбытия" }.map { it.reference }.toSet()
    val events=past.filterNot { it.action in reversed || it.reason=="Отмена выбытия" }
    val names=listOf("Фактический","Средний","FIFO")
    if(events.any { it.amount==null }) return names.map { CostResult(it,null,null,revenue) }
    class Layer(var units:BigDecimal=BigDecimal.ZERO,var cost:Long=0) {
        fun take(q:BigDecimal):Long {
            require(q.signum()>0 && q<=units)
            val amount=(q*cost.toBigDecimal()).divide(units,0,RoundingMode.HALF_UP).longValueExact()
            units-=q
            cost=Math.subtractExact(cost,amount)
            return amount
        }
    }
    val queue=ArrayDeque<Layer>()
    val pooled=Layer()
    var total=0L
    var actual=0L
    var fifo=0L
    for(move in events) {
        val delta=number(move.after)-number(move.before)
        val amount=requireNotNull(move.amount)
        if(delta.signum()>0) {
            queue.addLast(Layer(delta,amount))
            pooled.units+=delta
            pooled.cost=Math.addExact(pooled.cost,amount)
            total=Math.addExact(total,amount)
        } else {
            var need=-delta
            actual=Math.addExact(actual,amount)
            pooled.take(need)
            while(need.signum()>0) {
                val layer=queue.first()
                val consumed=minOf(need,layer.units)
                fifo=Math.addExact(fifo,layer.take(consumed))
                need-=consumed
                if(layer.units.signum()==0) queue.removeFirst()
            }
        }
    }
    return listOf(actual,total-pooled.cost,fifo).mapIndexed { i,cost->CostResult(names[i],cost,total-cost,revenue) }
}

// A transfer is never an expense. Under FIFO and average cost its destination
// inherits the exact value taken from the source, including rounding.
private fun Stock.compareAcrossSites(variant:String,place:String,day:String,revenue:Long?):List<CostResult> {
    val ids=items.filter {it.variant==variant}.mapTo(hashSetOf()) {it.id}
    val reversed=moves.filter {it.reason=="Отмена выбытия" && it.day<=day}.mapTo(hashSetOf()) {it.reference}
    val events=bySite.filter {it.day<=day && it.item in ids && it.action !in reversed && it.reason!="Отмена выбытия"}
    val names=listOf("Фактический","Средний","FIFO")
    if(events.any {it.place==place && it.amount==null}) return names.map {CostResult(it,null,null,revenue)}
    fun sum(a:Long?,b:Long?)=if(a!=null && b!=null) Math.addExact(a,b) else null
    return methods.mapIndexed {i,method->
        val queues=mutableMapOf<String,ArrayDeque<CostLayer>>()
        var used:Long?=0L
        var physical:Long?=0L
        var carried:Long?=null
        for(m in events) {
            val queue=queues.getOrPut(m.place) {ArrayDeque()}
            val delta=number(m.after)-number(m.before)
            if(delta.signum()>0) {
                val price=if(m.reason==SITE_IN) carried else m.amount
                if(i!=0) queue.addReceipt(method,m,delta,price)
                if(m.place==place && i==0) physical=sum(physical,m.amount)
            } else {
                val amount=if(i==0) m.amount else queue.issueCost(-delta)
                if(m.reason==SITE_OUT) carried=amount
                else if(m.place==place) used=sum(used,amount)
                if(m.place==place && i==0) physical=sum(physical,amount?.let {Math.negateExact(it)})
            }
        }
        val left=if(i==0) physical else queues[place].orEmpty().fold<CostLayer,Long?>(0L) {a,l->sum(a,l.cost)}
        CostResult(names[i],used,left,revenue)
    }
}

data class PurchasePart(val variant:String,val quantities:List<String>,val total:Long,val weightKg:String="",val batch:String="")
data class CostBreakdown(val freight:Long?,val price:List<Long>,val shares:List<Long>?) {
    fun total(index:Int)=shares?.let { Math.addExact(price[index],it[index]) }
}
private fun proportions(cost:Long,values:List<BigDecimal>):List<Long> {
    require(values.all { it.signum()>0 })
    val scale=values.maxOf { it.scale() }
    val exact=values.map { it.movePointRight(scale).toBigIntegerExact() }
    val gcd=exact.reduce { a,b->a.gcd(b) }
    return allocate(cost,exact.map { it.divide(gcd).longValueExact() })
}
fun splitPurchase(lines:List<PurchasePart>,freight:Long):List<CostBreakdown> {
    require(lines.isNotEmpty() && freight>=0)
    val shipping=when {
        freight==0L -> lines.map { 0L }
        lines.any { it.weightKg.isBlank() } -> null
        else -> proportions(freight,lines.map { number(it.weightKg) })
    }
    return lines.mapIndexed { i,line->
        require(line.quantities.isNotEmpty() && line.total>=0)
        val amounts=line.quantities.map { number(it) }
        val fee=shipping?.get(i)
        CostBreakdown(fee,proportions(line.total,amounts),fee?.let { proportions(it,amounts) })
    }
}
