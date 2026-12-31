package io.finstock.pilot

import java.math.BigDecimal

/**
 * Reconcile the production sheets after loading a workbook within the preview
 * transaction. Never reprice a malformed document to make it look consistent.
 */
internal suspend fun PilotDb.checkProduction(s:SalesState) {
    val dao=workshopDao()
    val shop=s.shop
    val batches=shop.batches.associateBy {it.id}
    val completions=shop.stages.associateBy {it.id}
    val sites=s.stock.places.map {it.id}.toSet()
    val moves=s.stock.moves.filter {it.stageDebit || it.reason=="Выпуск"}.groupBy {it.reference}
    val used=dao.allUsage().groupBy {it.action}
    val made=dao.allYields().groupBy {it.action}
    val targets=dao.allTargets().groupBy {it.batch}
    val completed=shop.stages.groupBy {it.batch}
    fun expect(ok:Boolean,where:String) {if(!ok) throw ImportIssue(where)}
    expect(targets.keys.all {it in batches},"Target · batch · нет задания")
    expect(used.keys.all {it in completions},"Usage · action · нет завершения")
    expect(made.keys.all {it in completions},"YieldRow · action · нет завершения")
    expect(completed.keys.all {it in batches},"Completion · batch · нет задания")
    for(b in shop.batches) {
        val plan=targets[b.id].orEmpty()
        val steps=plan.groupBy {it.stage}
        val history=completed[b.id].orEmpty()
        val at="Production · "+b.id.take(12)
        expect(b.fromSite in sites && b.toSite in sites,at+" · fromSite или toSite")
        expect(plan.isNotEmpty() && steps.keys==(1..steps.size).toSet() &&
            steps.values.all {rows->rows.any {it.role==INPUT} && rows.any {it.role==OUTPUT}},
            at+" · Target · этапы и входы")
        expect(history.size<=steps.size && history.withIndex().all {(i,c)->c.stage==i+1 &&
            (i==0 || c.day>=history[i-1].day) && (!c.totalLoss || i==history.lastIndex)},
            at+" · Completion · порядок или дата")
        val closed=history.size==steps.size || history.lastOrNull()?.totalLoss==true
        expect(if(closed) b.state==FINISHED && b.stage==history.size else
            b.state in setOf(RUNNING,PAUSED) && b.stage==history.size+1,at+" · state или stage")
    }
    val products=mutableSetOf<String>()
    for((i,c) in shop.stages.withIndex()) {
        val at="Completion · строка "+(i+2)
        val b=batches.getValue(c.batch)
        val plan=targets.getValue(c.batch).filter {it.stage==c.stage}
        val inputs=used[c.id].orEmpty()
        val outputs=made[c.id].orEmpty()
        val events=moves[c.id].orEmpty()
        val consume=events.filter {it.reason==USE}
        val produce=events.filter {it.reason=="Выпуск"}
        expect(c.direct>=0L && (!c.totalLoss || c.note.isNotBlank()),at+" · direct или note")
        expect(inputs.isNotEmpty() && inputs.size==consume.size,at+" · Usage · количество списаний")
        val consumed=consume.first().day
        expect(c.validConsumptionDay(consumed) && (c.stage==1 || completed.getValue(c.batch)[c.stage-2].day<=consumed),
            at+" · StockMove · day · дата расхода")
        expect(outputs.isEmpty()==c.totalLoss && outputs.size==produce.size,at+" · YieldRow · количество выпусков")
        val variants=mutableSetOf<String>()
        val main=plan.first {it.role==INPUT}
        var amount=BigDecimal.ZERO
        val debits=consume.associateBy {it.item}
        for(u in inputs) {
            val m=debits[u.item] ?: throw ImportIssue(at+" · Usage · item · нет списания")
            val x=s.items.getValue(m.item)
            val actual=number(m.before)-number(m.after)
            expect(m.day==consumed && m.place in listOf(b.fromSite,b.toSite) && m.action=="use/"+c.id+"/"+m.place,
                at+" · Usage · дата или склад")
            expect(runCatching {actual.compareTo(number(u.quantity))==0}.getOrDefault(false) &&
                (u.directTo==-1 || u.directTo in outputs.indices),at+" · Usage · quantity или directTo")
            expect(x.source!="Выпуск" || u.item in products,at+" · Usage · выпуск ещё не произведён")
            variants.add(x.variant)
            if(x.variant==main.variant) amount+=actual
        }
        expect(plan.filter {it.role==INPUT}.all {it.variant in variants},at+" · Usage · нет планового входа")
        val credits=produce.associateBy {it.item}
        val parts=outputs.mapIndexed {j,y->
            val m=credits[y.item] ?: throw ImportIssue(at+" · YieldRow · item · нет прихода")
            val x=s.items.getValue(y.item)
            val area=at+" · YieldRow · позиция "+(j+1)
            expect(products.add(y.item) && y.position==j && m.action=="make/"+c.id+"/"+j &&
                m.day==c.day && m.place==b.toSite && x.batch==c.batch &&
                plan.any {it.role==OUTPUT && it.variant==x.variant},area+" · item, position или день")
            val part=OutputPart(x.variant,x.initial,y.length,y.allowance,y.weight,y.direct,y.timeShare)
            expect(runCatching {part.basis().compareTo(number(y.weight,12))==0 &&
                (y.timeShare.isBlank() || number(y.timeShare).signum()>0)}.getOrDefault(false),
                area+" · weight, length, allowance или timeShare")
            part
        }
        expect(parts.all {it.timeShare.isBlank()} || parts.all {it.timeShare.isNotBlank()},at+" · timeShare")
        expect(parts.all {it.length.isBlank()} || parts.all {it.length.isNotBlank()},at+" · length")
        if(main.baseUnit=="м" && parts.all {it.length.isNotBlank()})
            expect(c.span==amount.label(),at+" · span · метраж не совпадает со списанием")
        expect(runCatching {lengthLoss(c.span,parts)==c.loss}.getOrDefault(false),at+" · loss · нарушен баланс длины")
        if(!c.totalLoss) {
            val expected=runCatching {costsByOutput(c.direct,inputs,consume,parts.map {it.basis()},parts.map {it.direct})}
                .getOrElse {throw ImportIssue(at+" · direct · невозможно распределить стоимость")}
            expect(outputs.map {s.items.getValue(it.item).cost}==expected,at+" · YieldRow · себестоимость выпуска")
        }
    }
    expect(s.stock.items.none {it.source=="Выпуск" && it.id !in products},"YieldRow · выпуск без этапа")
    expect(s.stock.moves.none {it.reason==USE && it.action.startsWith("use/") && it.reference !in completions},
        "Usage · списание без этапа")
}
