package io.finstock.pilot

import java.math.BigDecimal

data class CostResult(val method:String,val used:Long?,val left:Long?,val revenue:Long?) {
    val profit=if(revenue!=null && used!=null) Math.subtractExact(revenue,used) else null
}

// The report replay includes earlier production stages, dispatch valuations,
// reversals and corrections. Physical amounts on a receipt alone cannot price
// the same output under FIFO or averaging.
internal fun Analytics.compareCosts(variant:String,place:String,day:String,revenue:Long?=null):List<CostResult> {
    val key=variant to place
    require(place in places && sales.stock.catalog.variants.any {it.id==variant})
    val debits=sales.stock.moves.filter {
        it.place==place && it.day<=day && (it.reason==SHIP || it.reason==USE) &&
            sales.items.getValue(it.item).variant==variant
    }
    return methods.map {method->
        val values=closing(method,day)
        var used:Long?=0L
        for(m in debits) {
            // A missing movement is reversed. A present null is unpriced.
            if(m.id !in values.movements) continue
            val amount=values.movements[m.id]
            if(amount==null) {used=null;break}
            used=Math.addExact(requireNotNull(used),amount)
        }
        val balance=values.stockValues
        CostResult(method,used,if(key in balance) balance[key] else 0L,revenue)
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
