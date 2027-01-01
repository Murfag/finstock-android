package io.finstock.pilot

import androidx.room.withTransaction
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

internal class StageIssue(message:String):IllegalArgumentException(message)
internal data class StageChange(val day:String,val quantities:Map<String,String>,val span:String,
    val estimated:Boolean,val reason:String,val basis:Map<String,String> = emptyMap(),
    val consumptionDay:String?=null)
internal data class StageReview(val previous:Completion,val change:StageChange,val revised:Completion,
    val movements:List<StockMove>,val items:List<StockItem>,val outputs:List<YieldRow>,val inputs:List<Usage>,
    val effects:List<String>)

internal fun reviewStage(s:Stock,d:ShopData,c:Completion,used:List<Usage>,change:StageChange):StageReview {
    fun guard(ok:Boolean,text:String) {if(!ok) throw StageIssue(text)}
    val day=change.day
    guard(day.length==10 && LocalDate.parse(day).toString()==day,"Проверьте дату")
    guard(change.reason.isNotBlank(),"Укажите причину исправления")
    val batch=d.batches.single {it.id==c.batch}
    val history=d.stages.filter {it.batch==batch.id}
    guard(history.lastOrNull()==c,"Завершение изменено или есть следующий этап. Обновите задание.")
    val oldDay=s.moves.first {it.reference==c.id && it.stageDebit}.day
    val consumed=change.consumptionDay ?: if(oldDay==c.day) day else oldDay
    guard(c.copy(day=day).validConsumptionDay(consumed),"Проверьте даты расхода и подтверждения потери")
    guard(history.dropLast(1).all {it.day<=consumed},"Нельзя перенести раньше предыдущего этапа")
    val items=s.items.associateBy {it.id}
    val events=s.moves.groupBy {it.item}
    val variants=s.catalog.variants.associateBy {it.id}
    val main=d.plans.first {it.batch==batch.id && it.stage==c.stage && it.role==INPUT}
    val products=d.outputs.filter {it.action==c.id}
    val expected=(used.map {it.item}+products.map {it.item}).toSet()
    guard(expected==change.quantities.keys && used.all {it.action==c.id},"Изменился состав этапа")
    val effects=mutableListOf<String>()
    fun quantity(id:String,old:String,input:Boolean):BigDecimal {
        val x=items.getValue(id)
        val v=variants.getValue(x.variant)
        val type=s.catalog.typeOf(v)
        val qty=s.catalog.units.single {it.symbol==type.unit}.read(change.quantities.getValue(id))
        guard(qty.signum()>0,"Количество должно быть положительным")
        val prefix=(if(input) "Расход" else "Выпуск")+" · "+v.name+" · "+id.take(8)
        val rows=events.getValue(id)
        guard(rows.last().reference==c.id && (if(input) rows.last().stageDebit else rows.last().reason=="Выпуск"),
            prefix+". Есть последующее движение. Исправление заблокировано.")
        guard(rows.dropLast(1).all {it.day<=consumed},prefix+". Дата раньше поступления или списания.")
        guard(s.places.any {it.id==rows.last().place && !it.archived},prefix+". Склад в архиве.")
        if(input) {
            val available=number(rows.last().before)
            guard(qty<=available && (type.partialUse || qty.compareTo(available)==0),prefix+". Проверьте остаток и делимость.")
        }
        if(number(old).compareTo(qty)!=0) effects.add(prefix+" · "+old+" → "+qty.label()+" "+type.unit)
        return qty
    }
    val movements=mutableListOf<StockMove>()
    var length=BigDecimal.ZERO
    val inputs=used.map {u->
        val x=items.getValue(u.item)
        val old=events.getValue(u.item).last()
        val q=quantity(u.item,u.quantity,true)
        val before=number(old.before)
        val after=before-q
        if(x.variant==main.variant) length+=q
        val cost=x.cost?.let {price->
            fun left(n:BigDecimal)=(n*price.toBigDecimal()).divide(number(x.initial),0,RoundingMode.HALF_UP).longValueExact()
            left(before)-left(after)
        }
        if(old.amount!=cost) effects.add("Затраты "+x.id.take(8)+" · "+rubles(old.amount)+" → "+rubles(cost))
        movements+=old.copy(day=consumed,after=after.label(),amount=cost)
        u.copy(quantity=q.label())
    }
    val parts=products.map {out->
        val x=items.getValue(out.item)
        val q=quantity(x.id,x.initial,false)
        val basis=if(out.length.isNotBlank() || products.size==1) "" else {
            val value=change.basis.getValue(x.id)
            guard(number(value).signum()>0,"Нужна положительная база распределения")
            if(number(value).compareTo(number(out.weight,12))!=0)
                effects.add("База "+x.id.take(8)+" · "+out.weight+" → "+value)
            value
        }
        OutputPart(x.variant,q.label(),out.length,out.allowance,basis,out.direct,out.timeShare)
    }
    val measured=main.baseUnit=="м" && parts.all {it.length.isNotBlank()}
    val span=if(measured) length.label() else change.span
    val estimated=!measured && span.isNotBlank() && change.estimated
    val loss=try {lengthLoss(span,parts)} catch(_:Exception){throw StageIssue("Проверьте длину, припуск и фактический расход")}
    if(c.totalLoss && consumed!=oldDay) effects.add("Дата расхода · "+oldDay+" → "+consumed)
    if(day!=c.day) effects.add((if(c.totalLoss) "Дата подтверждения" else "Дата")+" · "+c.day+" → "+day)
    if(span!=c.span || estimated!=c.estimated || loss!=c.loss) {
        fun metres(n:String,estimate:Boolean)=if(n.isBlank()) "неизвестно" else (if(estimate) "≈ " else "")+n+" м"
        effects.add("Метраж · "+metres(c.span,c.estimated)+" → "+metres(span,estimated))
        effects.add("Потери · "+metres(c.loss,c.estimated)+" → "+metres(loss,estimated))
    }
    guard(effects.isNotEmpty(),"Ни одно значение не изменилось")
    val costs=if(c.totalLoss) emptyList() else costsByOutput(c.direct,inputs,movements,parts.map {it.basis()},parts.map {it.direct})
    val revisedItems=products.mapIndexed {i,y->
        val x=items.getValue(y.item)
        val old=events.getValue(x.id).single()
        val q=parts[i].quantity
        effects.add("Стоимость выпуска "+x.id.take(8)+" · "+rubles(x.cost)+" → "+rubles(costs[i]))
        movements+=old.copy(day=day,after=q,amount=costs[i])
        x.copy(initial=q,cost=costs[i])
    }
    val revisedOutputs=products.mapIndexed {i,y->y.copy(weight=parts[i].basis().label())}
    val note=listOf(c.note,"Исправление · "+change.reason.trim(),effects.joinToString("\n")).filter {it.isNotBlank()}.joinToString("\n")
    guard(note.length<=32767,"История превышает предел ячейки Excel")
    return StageReview(c,change,c.copy(day=day,span=span,loss=loss,estimated=estimated,note=note),
        movements,revisedItems,revisedOutputs,inputs,effects)
}

internal suspend fun PilotDb.applyStageReview(review:StageReview)=withTransaction {
    val dao=workshopDao()
    val shop=dao.data()
    val stock=stockDao().snapshot(catalogDao().catalog())
    val check=reviewStage(stock,shop,review.previous,dao.used(review.previous.id),review.change)
    if(check!=review) throw StageIssue("Остатки или стоимость изменились. Повторите проверку.")
    dao.reviseInputs(review.inputs)
    dao.reviseOutputs(review.outputs)
    dao.reviseMovements(review.movements)
    dao.reviseItems(review.items)
    dao.reviseCompletion(review.revised)
    checkProduction(salesState())
}
