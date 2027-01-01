package io.finstock.pilot

import java.math.BigDecimal

// A valuation may use FIFO or averaging. Quantities and lengths always come
// from the physical items that still existed at the close of the selected day.
internal data class StockPosition(
    val figure:Figure,val unit:String,val quantity:BigDecimal,val measured:BigDecimal?,
    val estimated:BigDecimal?,val missingLength:Int
) {
    fun line():Figure {
        val parts=mutableListOf(figure.title,quantity.label()+" "+unit)
        measured?.let {parts+="по замеру "+it.label()+" м"}
        estimated?.let {parts+="расчётно "+it.label()+" м"}
        if(missingLength>0) parts+="без длины "+missingLength
        return figure.copy(title=parts.joinToString(" · "))
    }
}

internal fun Stock.availableGroups(day:String)=on(day).filter {it.quantity.signum()>0}
    .groupBy {it.item.variant to it.item.place}

internal fun Stock.positions(day:String,inventory:List<Figure>,
    groups:Map<Pair<String,String>,List<OnHand>> = availableGroups(day)):List<StockPosition> {
    val variants=catalog.variants.associateBy {it.id}
    val types=catalog.types.associateBy {it.id to it.version}
    return inventory.map {line->
        require(line.day==day)
        val key=requireNotNull(line.lot)
        val rows=groups.getValue(key)
        val v=variants.getValue(key.first)
        val type=types.getValue(v.type to v.version)
        var measured:BigDecimal?=null
        var estimated:BigDecimal?=null
        var missing=0
        for(row in rows) {
            val metres=row.spanMetres()
            if(metres==null) {
                if(type.lengthTool) missing++
            } else if(row.isApproximateLength()) estimated=(estimated ?: BigDecimal.ZERO)+metres
            else measured=(measured ?: BigDecimal.ZERO)+metres
        }
        StockPosition(line,type.unit,rows.sumOf {it.quantity},measured,estimated,missing)
    }
}

internal data class StockBucket(val label:String,val amount:BigDecimal,val unit:String,val lines:List<Figure>) {
    val caption get()=label+" · "+amount.label()+if(unit.isEmpty()) "" else " "+unit
}

internal class StockSummary(positions:List<StockPosition>,turnover:StockTurnover,private val site:String) {
    private fun selected(line:Figure)=site.isEmpty() || requireNotNull(line.lot).second==site
    private val items=positions.filter {selected(it.figure)}
    val hasLengths=items.any {it.measured!=null || it.estimated!=null || it.missingLength>0}
    val balances=items.map {it.figure}
    // Internal moves affect a single place, not turnover across all places.
    private fun movementRows(external:List<Figure>,internalRows:List<Figure>)=
        if(site.isEmpty()) external else (external+internalRows).filter(::selected).sortedBy {it.day}
    val incoming=movementRows(turnover.incoming,turnover.arrivals)
    val outgoing=movementRows(turnover.outgoing,turnover.departures)
    val routes=turnover.routes.mapNotNull {route->
        route.row.takeIf {selected(it) || route.source==site}
    }
    val groups=buildList<StockBucket> {
        fun bucket(label:String,amount:BigDecimal,unit:String,rows:List<StockPosition>) {
            if(rows.isNotEmpty()) add(StockBucket(label,amount,unit,rows.map {it.line()}))
        }
        for((unit,rows) in items.groupBy {it.unit}.toSortedMap()) {
            bucket("Остаток",rows.sumOf {it.quantity},unit,rows)
        }
        val measured=items.filter {it.measured!=null}
        val estimated=items.filter {it.estimated!=null}
        bucket("Метраж по замеру",measured.sumOf {requireNotNull(it.measured)},"м",measured)
        bucket("Расчётный метраж",estimated.sumOf {requireNotNull(it.estimated)},"м",estimated)
        bucket("Без метража",items.sumOf {it.missingLength}.toBigDecimal(),"экз.",items.filter {it.missingLength>0})
        val missing=items.filter {it.figure.value==null}
        bucket("Позиции без стоимости",missing.size.toBigDecimal(),"",missing)
    }
}
