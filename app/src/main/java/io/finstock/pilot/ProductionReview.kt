package io.finstock.pilot

import java.time.LocalDate
import java.math.RoundingMode

internal class ProductionIssue(message:String):IllegalArgumentException(message)

internal data class RawReview(val item:StockItem,val last:String,val name:String,val site:String,
    val unit:String,val quantity:String,val left:String,val cost:Long?,val directTo:Int)
internal data class ProductReview(val name:String,val unit:String,val cost:Long?)
internal data class ProductionReview(val batch:Production,val record:Completion,val inputs:List<Usage>,
    val parts:List<OutputPart>,val raw:List<RawReview>,val output:List<ProductReview>,val site:String,
    val total:Long?,val extras:Long,val includedWaste:Long?,val consumptionDay:String=record.day)

internal fun Completion.validConsumptionDay(issued:String)=runCatching {
    day.length==10 && LocalDate.parse(day).toString()==day &&
        (issued==day || (totalLoss && issued<day && issued.length==10 && LocalDate.parse(issued).toString()==issued))
}.getOrDefault(false)

// This is a share of the main material already charged to the finished goods.
// Never create an additional expense or include labour, packaging or supplements.
internal val Completion.hasCutBreakdown:Boolean
    get()=!totalLoss && span.isNotBlank() && loss.isNotBlank()

internal fun Completion.wasteShare(material:List<Long?>):Long? {
    if(!hasCutBreakdown || material.isEmpty()) return null
    var amount=0L
    for(cost in material) amount=Math.addExact(amount,cost ?: return null)
    val quantity=number(span)
    val waste=number(loss,12)
    require(quantity.signum()>0 && waste.signum()>=0 && waste<=quantity)
    return (amount.toBigDecimal()*waste).divide(quantity,0,RoundingMode.HALF_UP).longValueExact()
}

internal fun Completion.wasteLabel(amount:Long?)="В том числе потери основного сырья · "+
    (if(estimated && amount!=null) "≈ " else "")+rubles(amount)

// No database write, even temporarily. Re-evaluated inside the posting transaction.
internal fun reviewProduction(batch:Production,c:Completion,inputs:List<Usage>,parts:List<OutputPart>,
                              stage:List<Target>,stock:Stock,consumptionDay:String=c.day):ProductionReview {
    require(c.batch==batch.id && c.stage==batch.stage && c.direct>=0 && c.id.isNotBlank())
    if(!c.validConsumptionDay(consumptionDay))
        throw ProductionIssue("Дата расхода должна совпадать с датой этапа или предшествовать подтверждению полной потери.")
    require(batch.state==RUNNING && stage.all {it.batch==batch.id && it.stage==c.stage})
    require(parts.isEmpty()==c.totalLoss)
    if(c.totalLoss && c.note.isBlank()) throw ProductionIssue("Укажите причину полной потери.")
    require(inputs.isNotEmpty() && inputs.distinctBy {it.item}.size==inputs.size)
    require(inputs.all {it.action==c.id && (it.directTo==-1 || it.directTo in parts.indices)})
    require(parts.all {it.timeShare.isBlank()} || parts.all {number(it.timeShare).signum()>0})
    require(parts.all {it.length.isBlank()} || parts.all {it.length.isNotBlank()})
    val variants=stock.catalog.variants.associateBy {it.id}
    val places=stock.places.associateBy {it.id}
    val units=stock.catalog.units.associateBy {it.symbol}
    val active=stock.active().associateBy {it.item.id}
    val raw=inputs.map {line->
        val on=active[line.item] ?: throw ProductionIssue("Материал уже списан. Проверьте наличие.")
        val item=on.item
        val last=on.events.last()
        require(item.place==batch.fromSite || item.place==batch.toSite)
        val v=variants.getValue(item.variant)
        val type=stock.catalog.typeOf(v)
        val qty=units.getValue(type.unit).read(line.quantity)
        val left=on.quantity-qty
        if(last.day>consumptionDay) throw ProductionIssue(v.name+" · дата раньше последнего движения.")
        if(qty.signum()<=0 || left.signum()<0) throw ProductionIssue(v.name+" · проверьте расход. Доступно "+on.quantity.label()+" "+type.unit+".")
        if(!type.partialUse && left.signum()!=0) throw ProductionIssue(v.name+" · используйте экземпляр целиком.")
        RawReview(item,last.id,v.name,places.getValue(item.place).name,type.unit,line.quantity,left.label(),
            item.costBetween(on.quantity,left),line.directTo)
    }
    val required=stage.filter {it.role==INPUT}
    val selected=raw.map {it.item.variant}.toSet()
    required.firstOrNull {it.variant !in selected}?.let {
        throw ProductionIssue("Укажите расход материала «"+variants.getValue(it.variant).name+"».")
    }
    val main=required.first()
    val span=if(main.baseUnit=="м" && parts.all {it.length.isNotBlank()})
        raw.filter {it.item.variant==main.variant}.sumOf {number(it.quantity)}.label() else c.span
    val record=c.copy(span=span,loss=lengthLoss(span,parts))
    val site=places.getValue(batch.toSite)
    val costs=if(c.totalLoss) emptyList() else distributeCosts(c.direct,inputs,raw.associate {it.item.id to it.cost},
        parts.map {it.basis()},parts.map {it.direct})
    val output=parts.mapIndexed {i,part->
        require(stage.any {it.role==OUTPUT && it.variant==part.variant})
        val v=variants.getValue(part.variant)
        val type=stock.catalog.typeOf(v)
        require(!site.archived && !v.archived && type.role!="Услуга")
        require(units.getValue(type.unit).read(part.quantity).signum()>0)
        ProductReview(v.name,type.unit,costs[i])
    }
    val extras=parts.fold(c.direct) {sum,p->Math.addExact(sum,p.direct)}
    val total=if(raw.any {it.cost==null}) null else raw.fold(extras) {sum,row->Math.addExact(sum,requireNotNull(row.cost))}
    if(!c.totalLoss && total!=null) check(costs.fold(0L) {sum,cost->Math.addExact(sum,requireNotNull(cost))}==total)
    val included=record.wasteShare(raw.filter {it.item.variant==main.variant}.map {it.cost})
    return ProductionReview(batch,record,inputs.toList(),parts.toList(),raw,output,site.name,total,extras,included,consumptionDay)
}
