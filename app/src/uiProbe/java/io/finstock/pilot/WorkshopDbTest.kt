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
                check(one.total==300000L && one.produced==one.total && one.includedWaste==22222L)
                check(runCatching {snapshot.stageAudit(pack,method,day)}.isFailure)
                val two=snapshot.stageAudit(pack,method,pack.day)
                check(two.inputs.single().item==one.outputs.single().item && two.work.isEmpty())
                check(two.total==300000L && two.outputs.single().cost==two.total)
                val previous=snapshot.issueTrace(IssueKey(pack.id,two.inputs.single().movement),method,pack.day)
                check(previous.made==cut && previous.purchased==null)
                val firstMove=IssueKey(cut.id,one.inputs.single().movement)
                val source=snapshot.issueTrace(firstMove,method,pack.day)
                check(source.made==null && source.purchased==null && source.move.item==raw)
                check(source.history.first().reason==START_STOCK && source.selected==300000L)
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

    @Test fun earlierMaterialIssueKeepsProfitOnLossConfirmationAndSurvivesCorrection()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            splitLossExample(db)
            val dao=db.workshopDao()
            val c=dao.finished().single()
            val day="2026-03-29"
            val confirmed=c.day
            val raw=dao.used(c.id).single().item
            suspend fun snapshot()=db.stockDao().snapshot(db.catalogDao().catalog())
            val saved=db.exportAll()
            check(db.inspect(Exchange.read(Exchange.write(saved))).same)
            val damaged=saved.copy(sheets=saved.sheets.map {sheet->
                if(sheet.name!="Completion") sheet else sheet.copy(rows=sheet.rows.map {row->
                    row.toMutableList().apply {set(sheet.columns.indexOf("day"),day)}
                })
            })
            check(runCatching {db.inspect(Exchange.read(Exchange.write(damaged)))}.exceptionOrNull() is ImportIssue)
            check(db.exportAll().sheets==saved.sheets)
            suspend fun revise(whenIssued:String?,whenClosed:String=confirmed)=
                reviewStage(snapshot(),dao.data(),dao.finished().single(),dao.used(c.id),
                    StageChange(whenClosed,mapOf(raw to "1"),"",false,"Сверка дат",consumptionDay=whenIssued))
            check(runCatching {revise("2026-03-28")}.exceptionOrNull() is StageIssue)
            check(runCatching {revise("2026-04-05")}.exceptionOrNull() is StageIssue)
            val first=revise("2026-03-30")
            db.applyStageReview(first)
            check(snapshot().on("2026-03-30").single().quantity.label()=="1")
            check(runCatching {db.applyStageReview(first)}.exceptionOrNull() is StageIssue)
            db.applyStageReview(revise(null,"2026-04-06"))
            check(snapshot().moves.single {it.reason==USE}.day=="2026-03-30")
            check(db.analytics().report(confirmed,confirmed,methods.first()).common.isEmpty())
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun materialPeriodFollowsExactIssueAndClosesAmountsWithoutCountingTheNextUse()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            splitLossExample(db)
            val raw=db.stockDao().items().single().id
            val work=Workshop(db)
            val batch=Production("new","p",1,"1","s","s")
            work.start(batch)
            work.finish(batch,Completion("second","new",1,"2026-04-09",300,"Поздний брак",totalLoss=true),
                listOf(Usage("second",raw,"1")),emptyList(),"2026-03-31")
            val a=db.analytics()
            for(method in methods) {
                val march=a.materialPeriod("2026-03-01","2026-03-31",method)
                check(march.closing.sumKnown()==10000L && march.issued.size==2 && march.impact.isEmpty())
                val traced=march.closing.associate {it.document to a.issueTrace(it,method,"2026-03-31")}
                check(traced.getValue("zero").history.size==2)
                check(traced.getValue("second").history.size==3)
                check(traced.values.all {it.selected==5000L && it.physical==5000L && it.history.last()==it.move})
                val mid=a.materialPeriod("2026-04-01","2026-04-08",method)
                check(mid.sections().map {it.second.sumKnown()}==listOf(10000L,0L,5000L,5000L,700L,-5700L))
                check(mid.closing.single().document=="second" && mid.confirmed.single().document=="zero")
                check(mid.impact.sumKnown()==a.report("2026-04-01","2026-04-08",method).net)
                val all=a.materialPeriod("2026-03-31","2026-04-09",method)
                check(all.sections().map {it.second.sumKnown()}==listOf(0L,10000L,10000L,0L,1000L,-11000L))
                check(!a.materialPeriod("2026-04-10","2026-05-31",method).visible)
                val printed=statementRows(a,"2026-04-01","2026-04-08",method)
                check(printed.table("Строки сверки сырья").rows.none {line->line.any {it?.contains("Поздний брак")==true}})
            }
            check(db.journal().ledger().live.isEmpty())
        }
    }

    @Test fun materialSourceKeepsPhysicalInvoiceLineWhenValuationChanges()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            stock.savePlace(Place("s","Цех"))
            for(id in listOf("raw","item")) cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
            val trade=db.tradeDao()
            trade.saveParty(Party("supplier","Тестовый поставщик"))
            trade.saveParty(Party("carrier","Доставка"))
            trade.saveParty(Party("client","Покупатель",customer=true))
            val purchases=Purchases(db)
            val first=PurchasePart("raw",listOf("1"),900L,weightKg="1",batch="A")
            purchases.receive(Purchase("bill",1,"supplier","carrier","s","2026-03-28",400L),
                listOf(first,first.copy(total=2700L,weightKg="3",batch="B")))
            val item=stock.items().single {it.batch=="B"}
            val rules=listOf(Rule(role=STAGE,name="Этап"),
                Rule(role=INPUT,name="Сырьё",variant="raw",unit="шт",formula="1"),
                Rule(role=OUTPUT,name="Продукт",variant="item",unit="шт",formula="1"))
            db.recipeDao().save(ProcessPlan(Recipe("p",0,"Процесс"),rules),stock.snapshot(cat.catalog()),"s","1",false)
            val batch=Production("b","p",1,"1","s","s")
            val work=Workshop(db)
            work.start(batch)
            work.finish(batch,Completion("w","b",1,"2026-04-04",700,"Брак",totalLoss=true),
                listOf(Usage("w",item.id,"1")),emptyList(),"2026-03-31")
            suspend fun verify(version:Int,total:Long,expected:List<Long>) {
                val a=db.analytics()
                for((i,method) in methods.withIndex()) {
                    val march=a.materialPeriod("2026-03-01","2026-03-31",method)
                    val april=a.materialPeriod("2026-04-01","2026-04-30",method)
                    val row=march.closing.single()
                    check(row.materialMove==april.opening.single().materialMove)
                    val trail=a.issueTrace(row,method,"2026-03-31")
                    check(trail.batch=="B" && trail.made==null && trail.move.item==item.id)
                    check(trail.purchased==PurchaseOrigin("bill",version,"Тестовый поставщик",1,total,300L,"1"))
                    check(trail.physical==total+300 && trail.selected==expected[i])
                    val movement=a.stockTurnover("2026-03-31","2026-03-31",method).outgoing.single()
                    val stock=a.stockProof(movement,method)
                    check(stock.bill==trail.purchased && movement.value== -expected[i])
                    if(method=="FIFO") {
                        check(stock.fifo.single().bill==PurchaseOrigin("bill",version,"Тестовый поставщик",0,900L,100L,"1"))
                        val left=a.report("2026-03-01","2026-03-31",method).inventory.single()
                        check(a.stockProof(left,method).fifo.single().bill==trail.purchased)
                    }
                    check(row.value==expected[i] && april.confirmed.single().value==expected[i])
                    check(april.impact.sumKnown()==-expected[i]-700L)
                    check(april.impact.sumKnown()==a.report("2026-04-01","2026-04-30",method).net)
                    val customer=statementRows(a,"2026-04-01","2026-04-30",method,"client")
                    check(customer.sheets.none {it.name in setOf("Сверка сырья без выпуска","Строки сверки сырья")})
                }
            }
            verify(1,2700L,listOf(3000L,2000L,1000L))
            purchases.revise("bill",1,listOf(900L,3100L),listOf("1","3"),400L,"carrier","Уточнена цена")
            verify(2,3100L,listOf(3400L,2200L,1000L))
            check(db.journal().ledger().live.isEmpty())
        }
    }

    @Test fun matchingStageAndServiceNumbersKeepSeparateCostsThroughWorkbookRestore()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val issue="2026-03-31"
        val visit="2026-04-02"
        val close="2026-04-04"
        suspend fun verify(db:PilotDb) {
            val a=db.analytics()
            val source=a.sales.stock.items.single()
            val stage=a.sales.shop.stages.single()
            val service=a.sales.data.deals.single()
            val charges=a.dealMoves(service.id,close)
            check(charges.single().action=="delivery/zero" && charges.single().reasonLabel=="На услугу")
            check(a.results.getValue(service.id).earned==5000L)
            for(method in methods) {
                val cost=a.materialPeriod(issue,close,method)
                check(cost.issued.single().day==issue && cost.impact.sumKnown()==-5700L)
                check(a.stageAudit(stage,method,close).total==5700L)
                check(a.dealDetail(service.id,close,method).inventory==5000L)
                check(a.report(visit,visit,method).net==5000L)
                check(a.report(visit,close,method).net== -700L)
                check(a.lossTiming(issue,a.report(issue,visit,method))==null)
                val timing=requireNotNull(a.lossTiming(issue,a.report(issue,close,method)))
                check(timing.monthly(close).map {it.value}==listOf(0L,-5700L,-700L,5000L))
                check(timing.confirmed.sumKnown()==timing.issued.sumKnown())
                val april=requireNotNull(a.lossTiming(visit,a.report(visit,close,method)))
                check(april.issued.sumKnown()==5000L && april.confirmed.sumKnown()== -700L)
                check(april.moved.single().origin==ReportOrigin.LOSS && april.issued.single().origin==ReportOrigin.SALE)
                check(a.report(visit,close,method).net== -700L)
                val flow=a.stockTurnover(issue,close,method)
                check(flow.outgoing.sumKnown()==-10000L && flow.outgoing.size==2)
                check(flow.outgoing.map {it.document}.toSet()==setOf("zero"))
                check(flow.outgoing.map {it.stockMove}.toSet().size==2)
                check(flow.outgoing.last().title.contains("На услугу"))
                val statement=statementRows(a,issue,close,method)
                check(statement.table("Этапы производства").rows.single()[2]=="57.00")
                check(statement.table("Сравнение дат потерь").rows.map {it[2]}==listOf("0.00","-57.00","-7.00","50.00"))
                check(statement.table("Расчёт сделок").rows.size==2)
            }
            val change=StageChange(close,mapOf(source.id to "1"),"",false,"Недопустимая правка",consumptionDay=issue)
            val failure=runCatching {reviewStage(a.sales.stock,a.sales.shop,stage,db.workshopDao().used(stage.id),change)}
            check(failure.exceptionOrNull() is StageIssue && failure.exceptionOrNull()?.message.orEmpty().contains("последующее движение"))
        }
        fresh().withDatabase {db->
            splitLossExample(db)
            db.journal().setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("client","Клиент",supplier=false,customer=true))
            val sales=Sales(db)
            val item=db.stockDao().items().single()
            sales.create(Deal("visit","client",visit,service="Уход"),listOf(Sold("visit","work","1","100","услуга")))
            sales.deliver(Handover("zero","visit",visit,"s"),mapOf(item.id to "1"))
            sales.receipt("client",SettlementInput("",visit,10000L,"card"),mapOf("visit" to 10000L))
            verify(db)
            val saved=Exchange.read(Exchange.write(db.exportAll()))
            fresh().withDatabase {copy->
                copy.replace(copy.inspect(saved))
                verify(copy)
                check(copy.inspect(saved).same)
                val bad=saved.copy(sheets=saved.sheets.map {sheet->
                    if(sheet.name!="StockMove") sheet else sheet.copy(rows=sheet.rows.map {row->
                        val col=sheet.columns.indexOf("action")
                        if(row[col]=="delivery/zero") row.toMutableList().apply {set(col,"delivery/unrelated")} else row
                    })
                })
                check(runCatching {copy.inspect(bad)}.exceptionOrNull() is ImportIssue)
                check(copy.inspect(saved).same)
            }
        }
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
            check(statementRows(db.analytics(),day,day,methods.first()).table("Прибыль по месяцам")
                .rows.map {it[2]}==listOf("Нет полной оценки","Нет полной оценки"))
            db.completeOpeningCost(raw,10000,"Сверено")
            val stats=db.analytics()
            for(method in methods) {
                val period=stats.report(day,day,method)
                val lost=stats.stageAudit(stats.sales.shop.stages.single(),method,day)
                check(lost.total==5700L && lost.extra==700L && lost.produced==null)
                val sameDay=stats.materialPeriod(day,day,method)
                check(sameDay.sections().map {it.second.sumKnown()}==listOf(0L,5000L,5000L,0L,700L,-5700L))
                val export=statementRows(stats,day,day,method)
                check(export.table("Этапы производства").rows.single()[2]=="57.00")
                check(export.table("Прибыль по месяцам").rows.map {it[2]}==listOf("-57.00","-57.00"))
                check(period.monthly(ProfitMetric.NET).single().rows.single().origin==ReportOrigin.LOSS)
                check(export.table("Выпуск").rows.isEmpty())
                check(lost.includedWaste==null && export.sheets.none {it.name=="В том числе потери сырья"})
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
            stageExports(db) {_,snapshot->check(Exchange.write(snapshot,true).size>0)}
        }
    }

    @Test fun delayedLossUsesIssueSiteEvenAfterRemainderWentBack()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            stock.savePlace(Place("a","Склад"))
            stock.savePlace(Place("b","Цех"))
            cat.createVariant(Variant("film","film",1,"Плёнка","","кг"),
                mapOf("width" to "15","gauge" to "50","material" to "ПВД"))
            cat.createVariant(Variant("bag","pack",1,"Пакет","","шт"),emptyMap())
            val issue="2026-03-31"
            val confirmation="2026-04-02"
            val roll=stock.receive("first","film","a",issue,"",START_STOCK,listOf(Intake("4",4000L))).single()
            suspend fun move(id:String,from:String,to:String,date:String) {
                val s=stock.snapshot(cat.catalog())
                stock.relocate(Relocation(id,s.places.single {it.id==from},s.places.single {it.id==to},date,s.active()))
            }
            move("there","a","b",issue)
            val rules=listOf(Rule(role=STAGE,name="Нарезка"),
                Rule(role=INPUT,name="Плёнка",variant="film",unit="кг",formula="1"),
                Rule(role=OUTPUT,name="Пакеты",variant="bag",unit="шт",formula="10"))
            db.recipeDao().save(ProcessPlan(Recipe("cut",0,"Раскрой"),rules),stock.snapshot(cat.catalog()),"b","1",false)
            val batch=Production("p","cut",1,"1","b","b")
            val work=Workshop(db)
            work.start(batch)
            work.finish(batch,Completion("lost","p",1,confirmation,100,"Брак",totalLoss=true),
                listOf(Usage("lost",roll,"1")),emptyList(),issue)
            move("back","b","a","2026-04-01")
            val a=db.analytics()
            for(method in methods) {
                val march=a.materialPeriod(issue,issue,method)
                val april=a.materialPeriod("2026-04-01",confirmation,method)
                val pending=march.closing.single()
                val trace=a.issueTrace(pending,method,confirmation)
                check(trace.history.map {it.place}==listOf("a","b","b"))
                check(a.routeName(trace.history[1])=="Склад → Цех")
                check(listOf(pending,march.issued.single(),april.opening.single(),april.confirmed.single())
                    .all {it.title.contains(" · Цех · "+roll) && it.value==1000L})
                check(march.impact.isEmpty() && april.impact.sumKnown()== -1100L)
                val file=statementRows(a,issue,issue,method)
                check(file.table("Сырьё до закрытия этапа").rows.single()[1]!!.contains(" · Цех · "+roll))
                check(file.table(STOCK_ROUTES).rows.single()[3]=="move/there")
                check(a.closing(method,confirmation).stockValues["film" to "a"]==3000L)
            }
        }
    }

    private suspend fun transferredOutput(db:PilotDb,day:String,end:String):String {
        val cat=db.catalogDao()
        cat.seed()
        val stock=db.stockDao()
        stock.savePlace(Place("a","Склад"))
        stock.savePlace(Place("b","Цех"))
        stock.savePlace(Place("c","Упаковка"))
        cat.createVariant(Variant("film","film",1,"Плёнка","","кг"),
            mapOf("width" to "15","gauge" to "50","material" to "ПВД"))
        cat.createVariant(Variant("bag","pack",1,"Пакет","","шт"),emptyMap())
        val roll=stock.receive("first","film","a",day,"",START_STOCK,listOf(Intake("4",4000L),Intake("4",8000L))).last()
        suspend fun transfer(id:String,from:String,to:String,date:String,unit:String) {
            val s=stock.snapshot(cat.catalog())
            stock.relocate(Relocation(id,s.places.single {it.id==from},s.places.single {it.id==to},date,
                s.active().filter {it.item.id==unit}))
        }
        transfer("raw","a","b",day,roll)
        val rules=listOf(Rule(role=STAGE,name="Нарезка"),
            Rule(role=INPUT,name="Плёнка",variant="film",unit="кг",formula="2"),
            Rule(role=OUTPUT,name="Пакеты",variant="bag",unit="шт",formula="20"))
        db.recipeDao().save(ProcessPlan(Recipe("cut",0,"Раскрой"),rules),stock.snapshot(cat.catalog()),"b","1",false)
        val batch=Production("p","cut",1,"1","b","c")
        val work=Workshop(db)
        work.start(batch)
        val stage=Completion("done","p",1,day,100,span="10")
        val review=reviewProduction(batch,stage,listOf(Usage("done",roll,"2")),
            listOf(OutputPart("bag","20","0.48","0.02")),db.workshopDao().plan("p"),stock.snapshot(cat.catalog()))
        check(review.raw.single().site=="Цех" && review.total==4100L)
        work.confirm(review)
        val product=db.workshopDao().output("done").single().item
        transfer("finished","c","a",end,product)
        return product
    }

    @Test fun comparisonValuesProductionBeforeAndAfterDispatchAndPartialSale()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val day="2026-03-05"
            val end="2026-03-06"
            val product=transferredOutput(db,day,end)
            val dao=db.stockDao()
            dao.issue("sold","a",end,SHIP,mapOf(product to "10"))
            val before=db.exportAll()
            val a=db.analytics()
            val costs=listOf(4100L,3100L,2100L)
            val dispatch=a.compareCosts("bag","c",day)
            check(dispatch.map {it.left}==costs && dispatch.all {it.used==0L})
            check(a.compareCosts("bag","c",end).all {it.left==0L && it.used==0L})
            check(a.compareCosts("bag","a",day).all {it.left==0L && it.used==0L})
            val sales=a.compareCosts("bag","a",end,5000L)
            check(sales.map {it.method}==methods)
            for((i,r) in sales.withIndex()) {
                val report=a.report(day,end,r.method)
                val sold=a.stockTurnover(end,end,r.method).outgoing.single()
                check(r.used==costs[i]/2 && r.used== -requireNotNull(sold.value))
                check(r.left==costs[i]/2 && r.left==report.inventory.single {it.lot==("bag" to "a")}.value)
                check(r.profit==5000L-costs[i]/2)
            }
            check(db.exportAll()==before)
        }
    }

    @Test fun productionPricesTransferredFilmAndKeepsOriginalOutputSiteInReports()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val day="2026-03-05"
            val end="2026-03-06"
            transferredOutput(db,day,end)
            val a=db.analytics()
            for((i,method) in methods.withIndex()) {
                val material=listOf(4000L,3000L,2000L)[i]
                val total=material+100L
                val audit=a.stageAudit(db.workshopDao().finished().single(),method,end)
                check(audit.inputs.single().title=="Плёнка · Цех" && audit.inputs.single().cost==material)
                check(audit.outputs.single().title=="Пакет · Упаковка" && audit.produced==total)
                check(a.closing(method,end).stockValues["bag" to "a"]==total)
                check(a.closing(method,end).stockValues.values.sumOf {requireNotNull(it)}==12100L)
                val report=statementRows(a,day,end,method)
                val value=display(total).replace(',','.')
                check(report.table("Состав затрат этапа").rows.first()[1]!!.contains("Плёнка · Цех"))
                val output=report.table("Выпуск").rows.single()
                check(output[1]!!.contains("Упаковка") && output[2]==value)
                val arrival=report.table(STOCK_ROUTES).rows.single {it[3]=="move/finished"}
                check(arrival[1]!!.contains("Упаковка → Склад") && arrival[2]==value)
                Exchange.checkReport(Exchange.write(report,true),report)
            }
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun mixedProductionPreviewChecksEveryChargeAndRejectsStaleValue()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            val dao=db.workshopDao()
            val work=Workshop(db)
            val day="2026-03-05"
            stock.savePlace(Place("s","Сырьё"))
            stock.savePlace(Place("t","Готовое"))
            cat.createVariant(Variant("film","film",1,"Основа","","кг"),
                mapOf("width" to "15","gauge" to "50","material" to "ПВД"))
            for(id in listOf("short","long","tape")) cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
            val a=stock.receive("first","film","s",day,"A",START_STOCK,listOf(Intake("5",10001L))).single()
            val b=stock.receive("second","film","s",day,"B",START_STOCK,listOf(Intake("4"))).single()
            val tape=stock.receive("extra","tape","t",day,"C",START_STOCK,listOf(Intake("2",400L))).single()
            val rules=listOf(Rule(role=STAGE,name="Нарезка"),
                Rule(role=INPUT,name="Плёнка",variant="film",unit="кг",formula="3"),
                Rule(role=OUTPUT,name="Длинный",variant="long",unit="шт",formula="2"),
                Rule(role=OUTPUT,name="Короткий",variant="short",unit="шт",formula="4"))
            db.recipeDao().save(ProcessPlan(Recipe("cut",0,"Раскрой"),rules),stock.snapshot(cat.catalog()),"s","1",false)
            val batch=Production("b","cut",1,"1","s","t")
            work.start(batch)
            val stage=Completion("done","b",1,day,100,span="6")
            val used=listOf(Usage("done",a,"2"),Usage("done",b,"1"),Usage("done",tape,"1",1))
            val parts=listOf(OutputPart("long","2","1.48","0.02",direct=50),
                OutputPart("short","4","0.48","0.02"))
            suspend fun preview()=reviewProduction(batch,stage,used,parts,dao.plan("b"),stock.snapshot(cat.catalog()))
            val before=db.exportAll()
            val draft=preview()
            check(draft.total==null && draft.output.all {it.cost==null} && db.exportAll()==before)
            db.completeOpeningCost(b,4000L,"Накладная")
            val after=db.exportAll()
            check(runCatching {work.confirm(draft)}.exceptionOrNull() is ProductionIssue)
            check(db.exportAll()==after)
            val review=preview()
            check(review.raw.map {it.left}==listOf("3","3","1"))
            check(review.raw.map {it.cost}==listOf(4000L,1000L,200L))
            check(review.raw.last().site=="Готовое" && review.raw.last().directTo==1)
            check(review.record.loss=="1" && review.extras==150L && review.total==5350L && review.includedWaste==833L)
            check(review.output.map {it.cost}==listOf(3110L,2240L))
            check(db.exportAll()==after)
            work.confirm(review)
            val posted=db.exportAll()
            check(runCatching {work.confirm(review)}.isFailure && db.exportAll()==posted)
            val audit=db.analytics().stageAudit(dao.finished().single(),methods.first(),day)
            check(audit.total==review.total && audit.produced==review.total)
            check(audit.outputs.map {it.cost}==review.output.map {it.cost})
            val report=db.analytics()
            for((i,method) in methods.withIndex()) {
                val breakdown=report.stageAudit(dao.finished().single(),method,day)
                val expected=listOf(833L,778L,1000L)[i]
                check(breakdown.includedWaste==expected)
                val table=statementRows(report,day,day,method).table("В том числе потери сырья")
                check(table.rows.single()[2]==display(expected).replace(',','.'))
                check(table.rows.single()[3]=="done" && report.report(day,day,method).net==0L)
            }
            check(db.journal().ledger().live.isEmpty())
        }
    }

    @Test fun independentCostAndTimeWeightsConserveKopecks()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            val dao=db.workshopDao()
            val work=Workshop(db)
            val day="2026-04-15"
            stock.savePlace(Place("store","Цех"))
            for(id in listOf("parts","pair","kit"))
                cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
            val source=stock.receive("opening","parts","store",day,"",START_STOCK,listOf(Intake("3",10001L))).single()
            val plan=listOf(Rule(role=STAGE,name="Сборка"),
                Rule(role=INPUT,name="Детали",variant="parts",unit="шт",formula="3"),
                Rule(role=OUTPUT,name="Пара",variant="pair",unit="шт",formula="2"),
                Rule(role=OUTPUT,name="Комплект",variant="kit",unit="шт",formula="1"))
            db.recipeDao().save(ProcessPlan(Recipe("p",0,"Сборка"),plan),stock.snapshot(cat.catalog()),"store","1",false)
            val batch=Production("b","p",1,"1","store","store")
            work.start(batch)
            dao.record(WorkLog("work",batch.ref(),day,"Производство",120))
            val inputs=listOf(Usage("c",source,"3"))
            val outputs=listOf(OutputPart("pair","2",weight="1",timeShare="3"),
                OutputPart("kit","1",weight="2",timeShare="1",direct=200L))
            val stage=Completion("c","b",1,day)
            val before=stock.snapshot(cat.catalog())
            val review=reviewProduction(batch,stage,inputs,outputs,dao.plan("b"),before)
            check(review.total==10201L && review.output.map {it.cost}==listOf(3333L,6868L))
            check(review.includedWaste==null)
            work.confirm(review)
            val after=stock.snapshot(cat.catalog())
            val minutes=dao.data().minutesByItem(after)
            val made=after.active().associateBy {it.item.variant}
            val pair=made.getValue("pair").item
            val kit=made.getValue("kit").item
            check(pair.cost==3333L && kit.cost==6868L)
            check(minutes.getValue(pair.id).label()=="90" && minutes.getValue(kit.id).label()=="30")
            val analytics=db.analytics()
            for(method in methods) {
                val audit=analytics.stageAudit(stage,method,day)
                check(audit.total==review.total && audit.produced==review.total && audit.includedWaste==null)
            }
        }
    }
}
