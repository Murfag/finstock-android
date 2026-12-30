package io.finstock.pilot

import androidx.room.Room
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WorkshopDbTest {
    @Test fun stageReviewCorrectsCostAndDatesButCannotRewriteDownstreamStock()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            val dao=db.workshopDao()
            stock.savePlace(Place("s","Цех"))
            for((name,unit) in listOf("roll" to "м","product" to "шт")) {
                cat.saveTemplate(Template(ItemType(name,1,name,unit),emptyList()))
                cat.createVariant(Variant(name,name,1,name,"",unit),emptyMap())
            }
            val day="2026-03-01"
            val raw=stock.receive("in","roll","s",day,"",START_STOCK,listOf(Intake("270",300000L))).single()
            val rules=listOf(Rule(role=STAGE,name="Создать"),
                Rule(role=INPUT,name="Материал",variant="roll",unit="м",formula="0.5"),
                Rule(role=OUTPUT,name="Продукт",variant="product",unit="шт",formula="1"))
            suspend fun state()=stock.snapshot(cat.catalog())
            db.recipeDao().save(ProcessPlan(Recipe("p",0,"Процесс"),rules),state(),"s","500",false)
            val batch=Production("b","p",1,"500","s","s")
            val work=Workshop(db)
            work.start(batch)
            work.finish(batch,Completion("cut","b",1,day),listOf(Usage("cut",raw,"270")),
                listOf(OutputPart("product","500","0.48","0.02")))
            val out=dao.output("cut").single().item
            suspend fun review(input:String,output:String,date:String="2026-03-02")=
                reviewStage(state(),dao.data(),dao.finished().single(),dao.used("cut"),
                    StageChange(date,mapOf(raw to input,out to output),"",false,"Повторный замер"))
            check(runCatching {review("230","480")}.exceptionOrNull() is StageIssue)
            check(runCatching {review("280","480")}.exceptionOrNull() is StageIssue)
            check(runCatching {review("250","480","2026-02-28")}.exceptionOrNull() is StageIssue)
            val candidate=review("250","480")
            check(candidate.revised.loss=="10" && candidate.items.single().cost==277778L)
            check(state().active().single().quantity.label()=="500")
            db.applyStageReview(candidate)
            val saved=db.exportAll()
            check(state().on(day).single().quantity.label()=="270")
            check(state().active().associate {it.item.id to it.remainingCost}==mapOf(raw to 22222L,out to 277778L))
            check(dao.finished().single().note.contains("Повторный замер"))
            check(db.inspect(Exchange.read(Exchange.write(saved))).same)
            check(runCatching {db.applyStageReview(candidate)}.exceptionOrNull() is StageIssue)
            check(db.exportAll().sheets==saved.sheets)
            val stale=review("255","490")
            stock.issue("dispatch","s","2026-03-03",SHIP,mapOf(out to "100"))
            val shipped=db.exportAll()
            check(runCatching {db.applyStageReview(stale)}.exceptionOrNull() is StageIssue)
            check(db.exportAll().sheets==shipped.sheets)
        }
    }

    @Test fun estimateMixedRollsByWeightAndKeepAllowanceSeparate() {
        val target=Target("b",0,1,INPUT,"v","270","м","15","кг")
        fun roll(id:String,kg:String,m:String,left:String=kg,variant:String="v")=OnHand(
            StockItem(id,variant,"s","",kg,null,START_STOCK,kg,measured=m),number(left),null,emptyList())
        val active=listOf(roll("a","10","200","8"),roll("b","5","90"),roll("t","1","","1","tape"))
        val picked=mapOf("a" to "6","b" to "5","t" to "1")
        check(mainSpan(target,active,picked)=="210")
        check(mainSpan(target,active,picked+("a" to "9"))==null)
        check(mainSpan(target,active+roll("c","4",""),picked+("c" to "1"))==null)
        val mixed=listOf(OutputPart("A","200","0,48","0,02"),OutputPart("B","250","0,38","0,02"))
        check(summarizeCut("210",mixed)==CutSummary("191","9","10"))
        check(runCatching {summarizeCut("199",mixed)}.isFailure)
        check(summarizeCut("",mixed).waste.isEmpty())
        val pieces=listOf("3","2","1").map {left->number(requireNotNull(
            mainSpan(target,listOf(roll("c","3","10",left)),mapOf("c" to "1"))))}
        check(pieces.reduce {a,b->a+b}.label()=="10")
    }

    @Test fun splitTimeAndMoney() {
        val parts=listOf(OutputPart("A","293","0.5"),OutputPart("B","489","0.40"))
        val weights=parts.map { it.basis() }
        check(splitFinal(342100,weights)==listOf(146500L,195600L))
        check(splitFinal(100,listOf(number("1"),number("1"),number("1")))==listOf(33L,33L,34L))
        check(runCatching {lengthLoss("342",parts)}.isFailure)
        check(lengthLoss("342.1",parts)=="0")
        check(lengthLoss("270",listOf(OutputPart("A","500","0.48","0.02")))=="20")
        val hours=workHours(number("540"),"200","500")
        check(hours.label()=="3,6" && earnedPerHour(180000,hours)==50000L)
        check(earnedPerHour(250000,number("2"))==125000L && earnedPerHour(250000,null)==null)
    }

    @Test fun transferRevalueAndRetry()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val catalog=db.catalogDao()
            catalog.seed()
            val stock=db.stockDao()
            val dao=db.workshopDao()
            val work=Workshop(db)
            for((name,unit) in listOf("material" to "м","product" to "шт","packed" to "шт")) {
                catalog.saveTemplate(Template(ItemType(name,1,name,unit),emptyList()))
                catalog.createVariant(Variant(name,name,1,name,"",unit),emptyMap())
            }
            stock.savePlace(Place("s","Склад"))
            stock.savePlace(Place("t","Выдача"))
            val day="2026-03-01"
            val raw=stock.receive("a","material","s",day,"Поставка",START_STOCK,listOf(Intake("270",300000))).single()
            val rules=listOf(Rule(role=STAGE,name="Создать"),Rule(role=INPUT,name="Материал",variant="material",unit="м",formula="0.5"),
                Rule(role=OUTPUT,name="Продукт",variant="product",unit="шт",formula="1"),
                Rule(role=STAGE,name="Упаковать"),Rule(role=INPUT,name="Продукт",variant="product",unit="шт",formula="1"),
                Rule(role=OUTPUT,name="Итог",variant="packed",unit="шт",formula="1"))
            db.recipeDao().save(ProcessPlan(Recipe("p",0,"Процесс"),rules),stock.snapshot(catalog.catalog()),"s","500",false)
            val batch=Production("b","p",1,"500","s","t")
            work.start(batch)
            dao.pause(batch)
            val first=Completion("c",batch.id,1,day)
            suspend fun complete(q:String)=work.finish(batch,first,listOf(Usage("c",raw,"270")),listOf(OutputPart("product",q,"0.50")))
            check(runCatching {complete("500")}.isFailure)
            dao.pause(dao.batches().single())
            check(runCatching {complete("500.1")}.isFailure)
            check(dao.finished().isEmpty() && stock.moves().size==1)
            complete("500")
            dao.record(WorkLog("time",batch.ref(),day,"Производство",540))
            check(runCatching {complete("500")}.isFailure)
            check(dao.finished().single().loss=="20")
            val intermediate=stock.snapshot(catalog.catalog()).active().single()
            check(intermediate.item.cost==300000L && intermediate.quantity.toInt()==500)
            val second=dao.batches().single()
            check(second.stage==2)
            work.finish(second,Completion("d",batch.id,2,"2026-03-02"),listOf(Usage("d",intermediate.item.id,"500")),
                listOf(OutputPart("packed","500")))
            check(dao.batches().single().state==FINISHED)
            suspend fun value()=stock.snapshot(catalog.catalog()).active().single().item.cost
            check(value()==300000L)
            val snapshot=db.analytics()
            val (cut,pack)=dao.finished()
            for(method in methods) {
                val one=snapshot.stageAudit(cut,method,day)
                check(one.inputs.single().item==raw && one.inputs.single().quantity=="270 м")
                check(one.outputs.single().item==intermediate.item.id && one.work.single().minutes==540)
                check(one.total==300000L && one.produced==one.total)
                check(runCatching {snapshot.stageAudit(pack,method,day)}.isFailure)
                val two=snapshot.stageAudit(pack,method,pack.day)
                check(two.inputs.single().item==one.outputs.single().item && two.work.isEmpty())
                check(two.total==300000L && two.outputs.single().cost==two.total)
            }
            val minutes=dao.data().minutesByItem(stock.snapshot(catalog.catalog())).getValue(dao.output("d").single().item)
            check(workHours(minutes,"200","500").label()=="3,6")
            stock.revalue(raw,null)
            work.reprice()
            check(value()==null)
            val incomplete=db.analytics().stageAudit(pack,methods.first(),pack.day)
            check(incomplete.total==null && incomplete.produced==null)
            stock.revalue(raw,315000L)
            work.reprice()
            check(value()==315000L)
            val snap=db.exportAll()
            check(db.inspect(Exchange.read(Exchange.write(snap))).same)
            suspend fun reject(sheet:String,column:String,wrong:String) {
                val damaged=snap.copy(sheets=snap.sheets.map {t->
                    if(t.name!=sheet) t else t.copy(rows=t.rows.mapIndexed {i,row->
                        if(i!=0) row else row.toMutableList().apply {set(t.columns.indexOf(column),wrong)}
                    })
                })
                val cause=runCatching {db.inspect(Exchange.read(Exchange.write(damaged)))}.exceptionOrNull()
                check(cause is ImportIssue && (cause.detail.contains(sheet) || cause.detail.contains(column))) {
                    "Unexpected check for "+sheet+" · "+column+" · "+cause
                }
                check(db.exportAll().sheets==snap.sheets)
            }
            reject("Completion","loss","19")
            reject("Completion","direct","500")
            reject("Completion","day","2026-03-03")
            reject("Usage","quantity","269")
            reject("Usage","directTo","3")
            reject("YieldRow","weight","20")
            reject("YieldRow","allowance","0,01")
            reject("Production","state",RUNNING)
            reject("Target","batch","unknown")
            for(method in methods) {
                val report=db.analytics().report(day,"2026-03-02",method)
                check(report.inventory.sumKnown()==315000L)
            }
        } finally {db.close()}
    }

    @Test fun confirmedTotalLossIsExpensedOnce()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val day="2026-04-04"
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            stock.savePlace(Place("s","Зал"))
            for(id in listOf("raw","item")) cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
            val raw=stock.receive("in","raw","s",day,"",START_STOCK,listOf(Intake("2"))).single()
            val rules=listOf(Rule(role=STAGE,name="Этап"),
                Rule(role=INPUT,name="Сырьё",variant="raw",unit="шт",formula="1"),
                Rule(role=OUTPUT,name="Продукт",variant="item",unit="шт",formula="1"))
            db.recipeDao().save(ProcessPlan(Recipe("p",0,"Процесс"),rules),stock.snapshot(cat.catalog()),"s","1",false)
            val batch=Production("b","p",1,"1","s","s")
            val work=Workshop(db)
            work.start(batch)
            suspend fun lose(note:String)=work.finish(batch,Completion("zero","b",1,day,700,note,totalLoss=true),
                listOf(Usage("zero",raw,"1")),emptyList())
            check(runCatching {lose("")}.isFailure)
            lose("Брак")
            check(runCatching {lose("Повтор")}.isFailure)
            check(db.analytics().report(day,day,methods.first()).net==null)
            db.completeOpeningCost(raw,10000,"Сверено")
            val stats=db.analytics()
            for(method in methods) {
                val period=stats.report(day,day,method)
                val lost=stats.stageAudit(stats.sales.shop.stages.single(),method,day)
                check(lost.total==5700L && lost.extra==700L && lost.produced==null)
                val export=statementRows(stats,day,day,method)
                check(export.table("Этапы производства").rows.single()[2]=="57.00")
                check(export.table("Выпуск").rows.isEmpty())
                check(lost.inputs.single().cost==5000L && lost.outputs.isEmpty())
                check(period.common.single().value==5700L && period.net== -5700L)
                check(period.inventory.single().value==5000L && period.earned.isEmpty())
                check(stats.report("2026-04-05","2026-04-30",method).net==0L)
            }
            check(db.journal().ledger().live.isEmpty())
        }
    }

    @Test fun stageExportExplainsEachOutputWithoutCountingTransfersAsProfit()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            stock.savePlace(Place("s","Цех"))
            for(id in listOf("material","label","short","long"))
                cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
            val day="2026-03-05"
            suspend fun receive(id:String,variant:String,price:Long)=
                stock.receive(id,variant,"s",day,"",START_STOCK,listOf(Intake("2",price))).single()
            receive("earlier","material",2000L)
            val chosen=receive("later","material",6000L)
            val tag=receive("tags","label",400L)
            val rules=listOf(Rule(role=STAGE,name="Подготовка"),
                Rule(role=INPUT,name="Основа",variant="material",unit="шт",formula="2"),
                Rule(role=INPUT,name="Этикетка",variant="label",unit="шт",formula="1"),
                Rule(role=OUTPUT,name="Первый",variant="short",unit="шт",formula="1"),
                Rule(role=OUTPUT,name="Второй",variant="long",unit="шт",formula="1"))
            db.recipeDao().save(ProcessPlan(Recipe("p",0,"Набор"),rules),stock.snapshot(cat.catalog()),"s","1",false)
            val batch=Production("b","p",1,"1","s","s")
            val work=Workshop(db)
            work.start(batch)
            val stage=Completion("mix","b",1,day,100)
            work.finish(batch,stage,listOf(Usage("mix",chosen,"2"),Usage("mix",tag,"1",1)),
                listOf(OutputPart("short","1",direct=50),OutputPart("long","1")))
            db.workshopDao().record(WorkLog("time",batch.ref(),day,"Производство",30))
            val a=db.analytics()
            for((i,method) in methods.withIndex()) {
                val common=listOf(6000L,4000L,2000L)[i]
                val audit=a.stageAudit(stage,method,day)
                check(audit.total==common+350L && audit.produced==audit.total)
                check(audit.outputs.map {it.cost}==listOf(common/2+100L,common/2+250L))
                val statement=statementRows(a,day,day,method)
                val costs=statement.table("Состав затрат этапа").rows
                check(costs.size==4 && costs.all {it[3]=="mix"})
                check(costs.any {it[1]!!.contains("Только для выпуска № 2") && it[2]=="2.00"})
                check(costs.sumOf {it[2]!!.toBigDecimal()}==(common+350L).toBigDecimal().movePointLeft(2))
                val summary=statement.table("Этапы производства").rows.single()
                check(summary[1]!!.contains("30 мин") && summary[2]==display(common+350L).replace(',','.'))
                check(statement.table("Выпуск").rows.size==2 && a.report(day,day,method).net==0L)
            }
            check(statementRows(a,"2026-03-06","2026-03-06",methods.first()).sheets.none {it.name=="Этапы производства"})
        }
    }
}
