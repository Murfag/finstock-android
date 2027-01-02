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
class MigrationDbTest {
    private val stepSource="""{"version":2,
      "accounts":[{"id":1,"name":"Карта","active":1,"currencyId":1,"balance":"1000.00"}],
      "currencies":[{"id":1,"shortName":"RUB","point":0}],
      "categories":[{"id":1,"parentId":0,"type":1,"name":"Оплата"}],"transfers":[],
      "arrears":[{"id":"loan","available":1,"accountId":1,"name":"Сверка"}],
      "transactions":[
        {"id":"a","available":1,"source":2,"type":2,"sum":"500","date":"1704067200000","accountId":1},
        {"id":"b","available":1,"source":4,"type":2,"sum":"100","date":"1704067200000","accountId":1},
        {"id":"c","available":1,"source":3,"type":1,"sum":"200","date":"1704153600000","accountId":1},
        {"id":"d","available":1,"source":0,"type":1,"categoryId":1,"sum":"25","date":"1704153600000","accountId":1}],
      "arrear_transaction_relations":[
        {"id":1,"arrearId":"loan","transactionId":"c"},
        {"id":2,"arrearId":"loan","transactionId":"b"},
        {"id":3,"arrearId":"loan","transactionId":"a"}]}"""

    @Test fun loanStepsReproduceCashAndDebtWithoutPostingPreview()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val trial=db.migrate(context,stepSource,true,opts)
            val group=trial.reconciliation.single()
            check(group.kind==PmReviewKind.COMPLETE && !group.included)
            val steps=group.steps
            check(steps.map {it.event}==listOf("Открытие","Увеличение","Возврат"))
            check(steps.map {it.line}==steps.map {it.line}.sorted())
            check(steps.map {it.cash}==listOf(-50000L,-10000L,20000L))
            check(steps.map {it.before}==listOf(0L,50000L,60000L))
            check(steps.map {it.after}==listOf(50000L,60000L,40000L))
            check("01.01.2024 · 03:00" in steps.first().heading() && "вам должны" in steps.last().change())
            val base=trial.statements.single().closing
            check(base==102500L && trial.loans.isEmpty())
            val include=opts.copy(loans=setOf(requireNotNull(group.debt)))
            val accepted=db.migrate(context,stepSource,true,include)
            check(accepted.reconciliation.single().steps==steps)
            check(accepted.statements.single().closing==base+steps.sumOf {it.cash})
            check(accepted.loans.single().signed==steps.last().after)
            db.checkMigration(context,accepted,stepSource,true,include)
            check(db.journal().wallets().isEmpty())
        }
    }

    @Test fun borrowedMoneyAndMissingReferenceKeepOnlyKnownSteps()=runBlocking {
        val raw=org.json.JSONObject(stepSource).apply {
            for(i in 0..2) getJSONArray("transactions").getJSONObject(i).put("type",if(i==2) 2 else 1)
            getJSONArray("arrear_transaction_relations").put(
                org.json.JSONObject("""{"id":4,"arrearId":"loan","transactionId":"unknown"}"""))
        }.toString()
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val trial=db.migrate(context,raw,true,opts)
            val group=trial.reconciliation.single()
            val gap=requireNotNull(group.check)
            check(group.kind==PmReviewKind.GAP && !group.included && group.missing.size==1)
            check(gap.signed== -40000L && group.steps.size==3)
            check(group.steps.none {it.lent} && group.steps.map {it.cash}==listOf(50000L,10000L,-20000L))
            check("вы должны" in group.steps.last().change() && group.steps.last().after==40000L)
            val accepted=db.migrate(context,raw,true,opts.copy(confirmedGaps=mapOf(gap.debt to gap)))
            check(accepted.reconciliation.single().steps==group.steps)
            check(accepted.statements.single().closing==142500L && accepted.loans.single().signed==gap.signed)
            check(db.journal().wallets().isEmpty())
        }
    }

    @Test fun unsupportedLoanDirectionDoesNotInventAmountsOrLoseValidReceipts()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            for(i in 0..2) {
                val raw=org.json.JSONObject(stepSource).apply {
                    getJSONArray("transactions").getJSONObject(i).put("type",99)
                }.toString()
                val trial=db.migrate(context,raw,true,opts)
                val group=trial.reconciliation.single()
                check(group.kind==PmReviewKind.CONFLICT && group.steps.isEmpty() && group.check==null)
                val unknown=financeChecks(trial.archive).single {it.check==PmCheck.UNKNOWN}.items.keys.single()
                check("направление" in group.problems.getValue(unknown.line))
                check(trial.statements.single().closing==102500L && trial.loans.isEmpty())
                val bad=opts.copy(loans=setOf(requireNotNull(group.debt)))
                check(runCatching {db.migrate(context,raw,true,bad)}.exceptionOrNull() is ImportIssue)
            }
            check(db.journal().wallets().isEmpty())
        }
    }

    @Test fun unknownUnlinkedDirectionIsArchivedWithoutGroupingAsIncome()=runBlocking {
        val raw=org.json.JSONObject(stepSource).apply {
            getJSONArray("transactions").getJSONObject(3).remove("type")
        }.toString()
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val trial=db.migrate(context,raw,true,opts)
            check(trial.statements.single().closing==100000L)
            val other=trial.reconciliation.single {it.kind==PmReviewKind.OTHER}
            check("не рассчитан" in other.detail && "Приход" !in other.detail)
            val row=trial.archive.single {it.line==other.lines.single()}
            check(row.type==REVIEW && "Неизвестное направление" in row.note)
            check(trial.trial.next.table("Movement").rows.isEmpty())
            check(db.journal().wallets().isEmpty())
        }
    }

    @Test fun relocatedNotebookRollKeepsOpeningGroupAndRejectsBrokenRouteInExcel()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val dao=db.stockDao()
            dao.savePlace(Place("home","Дом"))
            val raw="ПНД\n14см45мк 280р/кг 4кг(190м);4кг(190м);2кг"
            val trial=db.migrate(context,raw,false,opts)
            db.replace(trial.trial)
            val row=trial.archive.single {it.type==PRESENT}
            val later="2026-12-31"
            suspend fun stock()=dao.snapshot(db.catalogDao().catalog())
            val book=stock()
            val id=dao.notebookLine(row).first().itemId
            val sites=book.places
            val origin=sites.single {it.name=="Склад"}
            dao.relocate(Relocation("archived",origin,sites.single {it.id=="home"},later,book.active().filter {it.item.id==id}))
            check(dao.notebookLine(row,opts.day).all {it.site=="Склад"})
            check(dao.notebookLine(row).single {it.site=="Дом"}.itemId==id)
            dao.issue("cut","home",later,USE,mapOf(id to "1"))
            db.completeOpeningGroup(checkNotNull(stock().openingGroup(id)),10001L,"Ведомость")
            val moved=dao.notebookLine(row).single {it.site=="Дом"}
            check(moved.value==3001L && moved.remaining=="3" && moved.metres=="190")
            check(db.migrate(context,raw,false,opts).trial.same)
            val file=Exchange.read(Exchange.write(db.exportAll()))
            Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {copy->
                val empty=copy.exportAll()
                for((column,value) in listOf("reference" to "from/home","amount" to "1","after" to "3",
                        "place" to origin.id,"action" to "fake","day" to "2027-01-01")) {
                    val bad=file.copy(sheets=file.sheets.map {t->
                        if(t.name!="StockMove") t else t.copy(rows=t.rows.map {r->
                            if(r[t.columns.indexOf("reason")]!=RELOCATE) r else
                                r.toMutableList().apply {set(t.columns.indexOf(column),value)}
                        })
                    })
                    check(bad!=file && runCatching {copy.inspect(bad)}.exceptionOrNull() is ImportIssue)
                    check(copy.exportAll().sheets==empty.sheets)
                }
                copy.replace(copy.inspect(file))
                check(copy.stockDao().notebookLine(row)==dao.notebookLine(row))
                check(copy.stockDao().notebookLine(row,opts.day).all {it.site=="Склад"})
            }
        }
    }

    @Test fun notebookCutoffReconcilesAcrossSitesAfterRepricingReversalAndReplay()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val dao=db.stockDao()
            dao.savePlace(Place("home","Дом"))
            val film="14см45мк 280р/кг 4кг(190м);4кг(190м);2кг"
            val raw="ПНД\n"+film+"\n"+film
            val form=MigrationForm().apply {day=dateLabel(opts.day)}
            form.result=db.migrate(context,raw,false,opts)
            form.setRollPlace(2,1,"Дом")
            val trial=db.migrate(context,raw,false,form.options())
            db.replace(trial.trial)
            val row=trial.archive.single {it.line==2}
            val other=trial.archive.single {it.line==3}
            val initial=dao.notebookLine(row)
            val ids=initial.map {it.itemId}
            val later="2026-12-31"
            val site=initial.first().siteId
            suspend fun stock()=dao.snapshot(db.catalogDao().catalog())
            suspend fun review(end:String)=NotebookBalance(dao.notebookLine(row,end))
            check(runCatching {review("2026-12-29")}.isFailure)
            dao.issue("first",site,opts.day,USE,mapOf(ids[0] to "1"))
            dao.issue("second",site,opts.day,USE,mapOf(ids[0] to "1"))
            dao.reverseIssue("second",1)
            dao.issue("home-use","home",later,USE,mapOf(ids[1] to "4"))
            val before=review(opts.day)
            check(before.left.label()=="9" && before.active==3 && before.later==1)
            check(before.issuedCost.missing==1 && before.residual.missing==3)
            val after=review(later)
            check(after.active==2 && after.residual.missing==2 && after.issuedCost.missing==2)
            check(after.items[1].value==0L && after.items[1].cost==null)
            db.completeOpeningGroup(checkNotNull(stock().openingGroup(ids[1])),10001L,"Ведомость")
            val day=review(opts.day)
            check(day.items.map {it.value}==listOf(3001L,4000L,2000L))
            check(day.residual.known==9001L.toBigInteger() && day.issuedCost.known==1000L.toBigInteger())
            check(day.items.filter {it.later}.single().site=="Дом")
            val end=review(later)
            check(end.items.map {it.remaining}==listOf("3","0","2"))
            check(end.issuedCost.known==5000L.toBigInteger() && end.residual.known==5001L.toBigInteger())
            check(end.issuedCost.known+end.residual.known==end.initialCost.known)
            check(dao.notebookLine(other).all {it.cost==null && it.initial==it.remaining})
            val book=stock()
            for(d in listOf(opts.day,later)) {
                val byId=book.on(d).associateBy {it.item.id}
                for(item in review(d).items) {
                    val live=byId.getValue(item.itemId)
                    check(item.left.compareTo(live.quantity)==0 && item.value==live.remainingCost)
                }
            }
            check(db.migrate(context,raw,false,opts).trial.same)
            val file=Exchange.read(Exchange.write(db.exportAll()))
            Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {copy->
                copy.replace(copy.inspect(file))
                check(copy.stockDao().notebookLine(row,opts.day)==day.items)
                check(copy.stockDao().notebookLine(row)==end.items)
            }
        }
    }

    @Test fun notebookBagBalanceKeepsUnitsAndDoesNotInferCostFromSalePrice()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="Пакет\nПВД 18см*43см 65мк 70шт 3,74р."
            val trial=db.migrate(context,raw,false,opts)
            db.replace(trial.trial)
            val row=trial.archive.single {it.type==PRESENT}
            val dao=db.stockDao()
            val item=dao.notebookLine(row).single()
            check(item.unit=="шт" && item.cost==null && item.value==null && item.spent==0L)
            dao.issue("out",item.siteId,opts.day,SHIP,mapOf(item.itemId to "25"))
            val part=NotebookBalance(dao.notebookLine(row))
            check(part.left.label()=="45" && part.issuedCost.missing==1 && part.residual.missing==1)
            db.completeOpeningCost(item.itemId,701L,"Учебная оценка")
            val known=NotebookBalance(dao.notebookLine(row))
            check(known.issuedCost.known==250L.toBigInteger() && known.residual.known==451L.toBigInteger())
            check("В наличии · 45 шт · 4,51 ₽" in known.lines())
        }
    }

    @Test fun notebookTotalsKeepUnknownRemaindersSeparateAndExceedLongSafely() {
        val first=NotebookItem("note","a","Дом","1","",Long.MAX_VALUE,"film","1","home",false)
        val second=first.copy(itemId="b")
        val unknown=first.copy(itemId="c",cost=null)
        val total=NotebookBalance(listOf(first,second,unknown))
        check(total.residual.known==Long.MAX_VALUE.toBigInteger()*2.toBigInteger())
        check(total.residual.missing==1 && total.issuedCost.missing==0)
        check(total.residual.label()=="учтено 184467440737095516,14 ₽ · без оценки 1")
        check(runCatching {NotebookBalance(listOf(first,unknown.copy(kind="bag")))}.isFailure)
        check(runCatching {NotebookBalance(listOf(first.copy(remaining="2")))}.isFailure)
    }

    @Test fun oneOpeningDocumentForMixedSitesRepricesConsumedRollAndKeepsArchiveLinks()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val dao=db.stockDao()
            dao.savePlace(Place("home","Дом"))
            val film="14см45мк 280р/кг 4кг(190м);4кг(180м);2кг"
            val raw="ПНД\n"+film+"\n"+film
            val form=MigrationForm().apply {day=dateLabel(opts.day)}
            form.result=db.migrate(context,raw,false,opts)
            form.setRollPlace(2,1,"Дом")
            val trial=db.migrate(context,raw,false,form.options())
            db.replace(trial.trial)
            val row=trial.archive.single {it.line==2}
            val plain=trial.archive.single {it.line==3}
            suspend fun stock()=dao.snapshot(db.catalogDao().catalog())
            val opened=dao.notebookLine(row)
            check(opened.map {it.site}==listOf("Склад","Дом","Склад"))
            check(opened.map {it.position}==listOf(1,2,3))
            check(dao.notebookLine(plain).all {it.position==null && it.cost==null})
            val ids=opened.map {it.itemId}
            val initial=checkNotNull(stock().openingGroup(ids[1]))
            check(initial.rollSites==opened.map {it.site})
            check(initial.rows.map {it.item.id}==ids)
            check(initial.rows[1].events.first().rollLabel()=="Блокнот · строка 2 · рулон № 2")
            dao.issue("cut","home",opts.day,USE,mapOf(ids[1] to "4"))
            check(runCatching {db.completeOpeningGroup(initial,10001L,"Документ")}.isFailure)
            val review=checkNotNull(stock().openingGroup(ids.last()))
            val cash=db.journal().ledger().balances
            db.completeOpeningGroup(review,10001L,"Учебное поступление")
            check(db.journal().ledger().balances==cash)
            val result=dao.notebookLine(row)
            check(result.map {it.cost}==listOf(4001L,4000L,2000L))
            check(result.map {it.remaining}==listOf("4","0","2"))
            check(result[1].description().contains("180 м") && result[1].description().contains("осталось 0 кг"))
            check(dao.notebookLine(plain).all {it.cost==null})
            val after=stock()
            check(after.moves.single {it.action=="cut"}.amount==4000L)
            check(after.active().sumOf {it.remainingCost ?: 0L}==6001L)
            check(after.openingGroup(ids[1])==null)
            val done=db.exportAll()
            check(db.inspect(Exchange.read(Exchange.write(done))).same)
            check(runCatching {db.completeOpeningGroup(review,10001L,"Повтор")}.isFailure)
            check(db.exportAll()==done)
        }
    }

    @Test fun archiveOrdersRollTenAfterNineAndNeverMixesLinesTwoAndTwenty()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val film="14см45мк 280р/кг "+List(10) {"4кг"}.joinToString(";")
            val raw=(listOf("ПНД",film)+List(17) {""}+film).joinToString("\n")
            val form=MigrationForm().apply {day=dateLabel(opts.day)}
            form.result=db.migrate(context,raw,false,opts)
            form.setRollPlace(2,9,"Дом")
            form.setRollPlace(20,1,"Дом")
            val trial=db.migrate(context,raw,false,form.options())
            db.replace(trial.trial)
            val dao=db.stockDao()
            suspend fun line(i:Int)=dao.notebookLine(trial.archive.single {it.line==i})
            val a=line(2)
            val b=line(20)
            check(a.map {it.position}==(1..10).toList() && a.last().site=="Дом")
            check(b.size==10 && b[1].site=="Дом")
            check(a.none {x->b.any {it.itemId==x.itemId}})
            db.completeOpeningCost(a.last().itemId,500L,"Один рулон")
            val stock=dao.snapshot(db.catalogDao().catalog())
            check(stock.openingGroup(a.first().itemId)==null)
            check(stock.openingGroup(b.first().itemId)?.rows?.size==10)
        }
    }

    @Test fun mixedRollWarehousesKeepSourceOrderCountsAndBackup()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            db.stockDao().savePlace(Place("home","Дом"))
            val before=db.exportAll()
            val film="14см45мк 280р/кг 4кг(190м);4кг(180м);5кг"
            val text="ПНД Белая\n"+film+"\n"+film
            val form=MigrationForm().apply {raw=text;day=dateLabel(opts.day);year="2026"}
            val first=db.migrate(context,text,false,form.options())
            form.result=first
            check(first.matchingLines.size==2)
            val values="4(190);4(180);5"
            for(i in 2..3) form.countLine(i,first.counts.getValue(i),values)
            form.approved=true
            form.setRollPlace(2,1," дОМ ")
            check(!form.approved && form.retry)
            val options=form.options()
            val stage=db.migrate(context,text,false,options)
            form.result=stage
            form.retry=false
            val item=stage.counts.getValue(2)
            check(item.rollWarehouses==listOf("Склад","Дом","Склад"))
            check(stage.archive.single {it.line==2}.raw==film)
            check(item.receiptIds.toSet().size==3 && stage.matchingLines.isEmpty())
            check(form.countProblems().keys==setOf(2))
            form.countLine(2,item,"4(180);4(190);5")
            check(!form.canApprove())
            form.countLine(2,item,values)
            check(form.canApprove())
            val report=form.trialReport()
            check(report.table("Рулоны").rows.map {it.last()}==item.rollWarehouses+List(3) {"Склад"})
            db.compareTrialReport(form,stage,Exchange.write(report,true))
            check(runCatching {db.checkMigration(context,stage,text,false,opts)}.exceptionOrNull() is ImportIssue)
            db.checkMigration(context,stage,text,false,options)
            check(db.exportAll()==before)
            db.replace(stage.trial)
            val stock=db.stockDao()
            check(stock.items().single {it.place=="home"}.measured=="180")
            val done=db.exportAll()
            check(db.migrate(context,text,false,opts).trial.same)
            check(db.inspect(Exchange.read(Exchange.write(done))).same)
            val damaged=done.copy(sheets=done.sheets.map {sheet->
                if(sheet.name!="StockMove") sheet else {
                    val col=sheet.columns.indexOf("action")
                    sheet.copy(rows=sheet.rows.map {row->row.mapIndexed {i,v->
                        if(i==col) v?.replace("@2@home","@1@home") else v
                    }})
                }
            })
            check(damaged!=done && runCatching {db.inspect(damaged)}.isFailure)
            check(db.exportAll()==done)
        }
    }

    @Test fun mixedRollDestinationsRequireReviewAfterMaterialHeaderChanges()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val text="ПНД Белая\n14см45мк 280р/кг 4кг;5кг\n18см60мк 295р/кг 7кг"
            val form=MigrationForm().apply {raw=text;day=dateLabel(opts.day);year="2026"}
            suspend fun trial():MigrationTrial {
                val t=db.migrate(context,text,false,form.options())
                form.result=t
                form.retry=false
                return t
            }
            trial()
            form.setRollPlace(2,1,"Дом")
            val a=trial()
            check(a.counts.getValue(2).rollWarehouses==listOf("Склад","Дом") && form.canApprove())
            form.approved=true
            form.edits=mapOf(1 to "ПВД Белая")
            val b=trial()
            check(form.changedPlacements.keys==setOf(2))
            check("ПНД" in form.changedPlacements.getValue(2).name && "ПВД" in b.counts.getValue(2).productName)
            check(!form.canApprove() && !form.approved)
            check(runCatching {form.trialReport()}.exceptionOrNull() is ImportIssue)
            check(runCatching {db.checkMigration(context,b,text,false,form.options())}.exceptionOrNull() is ImportIssue)
            check(runCatching {form.keepPlacement(a,2)}.isFailure)
            check(runCatching {form.setRollPlace(2,1,"Дом")}.isFailure)
            form.keepPlacement(b,2)
            check(form.canApprove() && !form.approved)
            db.compareTrialReport(form,b,Exchange.write(form.trialReport(),true))
            db.checkMigration(context,b,text,false,form.options())
            check(db.exportAll().sheets==before.sheets)
            db.replace(b.trial)
            check(db.migrate(context,text,false,opts).trial.same)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            check(db.journal().ledger().live.isEmpty())
        }
    }

    @Test fun bagPriceKeepsWarehouseButGaugeRequiresSeparateStockCheck()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val line="ПВД 18см*43см 65мк 70шт 3,74р."
            val text="Пакет\n"+line
            val form=MigrationForm().apply {raw=text;day=dateLabel(opts.day);year="2026"}
            suspend fun trial():MigrationTrial {
                val t=db.migrate(context,text,false,form.options())
                form.result=t
                form.retry=false
                return t
            }
            trial()
            form.setLinePlace(2,"Цех · Дом")
            val a=trial()
            form.countLine(2,a.counts.getValue(2),"70")
            form.edits=mapOf(2 to line.replace("3,74","3,75"))
            val price=trial()
            check(price.counts.getValue(2).salePrice=="3.75")
            check(form.changedPlacements.isEmpty() && form.countProblems().isEmpty() && form.canApprove())
            form.edits=mapOf(2 to line.replace("65мк","70мк"))
            val gauge=trial()
            check(form.changedPlacements.keys==setOf(2) && !form.canApprove())
            form.keepPlacement(gauge,2)
            check(form.changedPlacements.isEmpty() && form.countProblems().keys==setOf(2) && !form.canApprove())
            val current=gauge.counts.getValue(2)
            check(current.warehouse=="Цех · Дом")
            form.countLine(2,current,"70")
            check(form.canApprove() && !form.readyToApply())
        }
    }

    @Test fun obsoleteRollSequenceCanBeResetWithoutDiscardingOtherDestinations()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val film="14см45мк 280р/кг 4кг;5кг"
            val text="ПНД Белая\n"+film+"\n18см60мк 295р/кг 7кг"
            val form=MigrationForm().apply {raw=text;day=dateLabel(opts.day);year="2026"}
            form.result=db.migrate(context,text,false,form.options())
            form.setRollPlace(2,1,"Дом")
            form.setLinePlace(3,"Гараж")
            form.result=db.migrate(context,text,false,form.options())
            form.retry=false
            form.edits=mapOf(2 to film.replace("4кг;5кг","5кг;4кг"))
            form.reopenOptions()
            check(runCatching {db.migrate(context,text,false,form.options())}.exceptionOrNull() is ImportIssue)
            check(form.result==null)
            form.resetPlacement(2)
            check(form.retry && form.options().placementProducts.keys==setOf(3))
            val t=db.migrate(context,text,false,form.options())
            form.result=t
            form.retry=false
            check(t.counts.getValue(2).warehouse=="Склад" && "Дом" !in t.placeNames)
            check(t.counts.getValue(3).warehouse=="Гараж" && form.canApprove())
        }
    }

    @Test fun reversedEditDoesNotReviveApprovalAndExcludedLineLosesItsRoute()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val text="ПНД Белая\n14см45мк 280р/кг 4кг;5кг\n18см60мк 295р/кг 7кг"
            val form=MigrationForm().apply {raw=text;day=dateLabel(opts.day);year="2026"}
            suspend fun trial() {
                form.result=db.migrate(context,text,false,form.options())
                form.retry=false
            }
            trial()
            form.setLinePlace(2,"Дом")
            form.setLinePlace(3,"Гараж")
            form.edits=mapOf(1 to "ПВД Белая")
            trial()
            check(form.changedPlacements.keys==setOf(2,3))
            form.edits=emptyMap()
            trial()
            check(form.changedPlacements.keys==setOf(2,3) && !form.canApprove())
            form.ignored=setOf(2)
            trial()
            check(form.changedPlacements.keys==setOf(3) && form.options().placementProducts.keys==setOf(3))
            form.ignored=emptySet()
            trial()
            val current=requireNotNull(form.result)
            check(current.counts.getValue(2).warehouse=="Склад")
            form.keepPlacement(current,3)
            check(form.canApprove() && form.linePlaces==mapOf(3 to "Гараж"))
            form.reset()
            check(form.options().placementProducts.isEmpty() && form.changedPlacements.isEmpty())
        }
    }

    @Test fun rollRoutingRejectsChangedOrderAndResetsToOneWarehouse()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val film="14см45мк 280р/кг 4кг;5кг"
            val text="ПНД Белая\n"+film
            val form=MigrationForm().apply {raw=text;day=dateLabel(opts.day);year="2026"}
            form.result=db.migrate(context,text,false,form.options())
            form.setRollPlace(2,1,"Дом")
            val options=form.options()
            val changed=options.copy(edits=mapOf(2 to film.replace("4кг;5кг","5кг;4кг")))
            check(runCatching {db.migrate(context,text,false,changed)}.exceptionOrNull() is ImportIssue)
            val a=db.migrate(context,text,false,options)
            form.result=a
            form.retry=false
            form.countLine(2,a.counts.getValue(2),"4;5")
            form.setRollPlace(2,1,null)
            form.setRollPlace(2,0,"Дом")
            form.result=db.migrate(context,text,false,form.options())
            form.retry=false
            check(form.countProblems().keys==setOf(2))
            form.setLinePlace(2,"Гараж")
            check(form.options().rollPlaces.isEmpty())
            val b=db.migrate(context,text,false,form.options())
            check(b.counts.getValue(2).warehouse=="Гараж" && "Дом" !in b.placeNames)
            form.reset()
            check(form.options().rollPlaces.isEmpty())
        }
    }

    @Test fun oneNotebookRoutesEachLineToItsWarehouseAndRechecksOnlyMovedCounts()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            db.stockDao().savePlace(Place("home","Дом"))
            val before=db.exportAll()
            val film="14см45мк 280р/кг 4кг(190м);4кг(190м)"
            val text=listOf("ПНД Белая",film,film,"Пакет","ПВД 18см*43см 65мк 70шт 3,74р.").joinToString("\n")
            val form=MigrationForm().apply {raw=text;day=dateLabel(opts.day);year="2026"}
            val first=db.migrate(context,text,false,form.options())
            form.result=first
            check(first.matchingLines.keys==setOf(2,3))
            for(i in listOf(2,3)) form.countLine(i,first.counts.getValue(i),"4(190);4(190)")
            check(form.countProblems().isEmpty())
            val oldSheet=Exchange.write(form.trialReport(),true)
            form.approved=true
            form.setLinePlace(3,"  дОМ  ")
            check(form.retry && !form.approved && !form.canApprove())
            check(runCatching {form.trialReport()}.isFailure)
            form.setLinePlace(5,"Гараж")
            val options=form.options()
            val stage=db.migrate(context,text,false,options)
            form.result=stage
            form.retry=false
            check(stage.counts.mapValues {it.value.warehouse}==mapOf(2 to "Склад",3 to "Дом",5 to "Гараж"))
            check(stage.placeNames.toSet()==setOf("Склад","Дом","Гараж"))
            check(stage.matchingLines.isEmpty())
            check(form.countProblems().keys==setOf(3))
            check(!form.canApprove())
            check(stage.counts.values.flatMap {it.receiptIds}.toSet().size==5)
            check(runCatching {db.compareTrialReport(form,stage,oldSheet)}.isFailure)
            form.countLine(3,stage.counts.getValue(3),"4(190);4(190)")
            form.countLine(5,stage.counts.getValue(5),"70")
            check(form.canApprove())
            val report=form.trialReport()
            check(report.table("Наличие").rows.map {it[1].orEmpty().substringBefore(" · ")}==listOf("Склад","Дом","Гараж"))
            check(report.table("Итоги").rows.single {it[0]=="Склад"}[1].orEmpty().startsWith("Складов · 3"))
            db.compareTrialReport(form,stage,Exchange.write(report,true))
            check(runCatching {db.checkMigration(context,stage,text,false,opts)}.exceptionOrNull() is ImportIssue)
            db.checkMigration(context,stage,text,false,options)
            check(db.exportAll()==before)
            db.replace(stage.trial)
            val stock=db.stockDao()
            val locations=stock.places().associate {it.id to it.name}
            check(locations.size==3 && locations["home"]=="Дом")
            check(stock.items().groupingBy {locations.getValue(it.place)}.eachCount()==mapOf("Склад" to 2,"Дом" to 2,"Гараж" to 1))
            val done=db.exportAll()
            check(db.migrate(context,text,false,opts).trial.same && db.exportAll()==done)
            check(db.inspect(Exchange.read(Exchange.write(done))).same)
            form.reset()
            check(form.options().linePlaces.isEmpty())
        }
    }

    @Test fun excludedStockDoesNotCreateWarehousesAndArchivedDestinationRequiresCorrection()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val stock=db.stockDao()
            stock.savePlace(Place("active","Цех"))
            stock.savePlace(Place("closed","Закрытый",archived=true))
            val text="ПНД Белая\n14см45мк 280р/кг 4кг\n18см45мк 280р/кг 6кг"
            val old=db.exportAll()
            val used=opts.copy(linePlaces=mapOf(2 to "Цех",3 to "закрытый"))
            check(runCatching {db.migrate(context,text,false,used)}.exceptionOrNull() is ImportIssue)
            check(db.exportAll()==old)
            val excluded=used.copy(ignored=setOf(3),linePlaces=mapOf(2 to "Цех",3 to "Новый"))
            val stage=db.migrate(context,text,false,excluded)
            check(stage.placeNames==listOf("Цех") && stage.counts.keys==setOf(2))
            val form=MigrationForm().apply {raw=text;result=stage}
            check(runCatching {form.setLinePlace(3,"Склад")}.isFailure)
            check(runCatching {form.setLinePlace(2," ")}.isFailure)
            form.setLinePlace(2,"Цех")
            form.setLinePlace(2,null)
            check(form.options().linePlaces.isEmpty())
            db.replace(stage.trial)
            check(stock.places().map {it.id}.toSet()==setOf("active","closed"))
            check(stock.items().single().place=="active")
        }
    }

    @Test fun trialAmountsSurviveExcelAndIncludeSignedDifference()=runBlocking {
        val books=trialSheets(context)
        check(books.size==2)
        for(book in books.values) {
            val bytes=Exchange.write(book,true)
            Exchange.checkReport(bytes,book)
            check(runCatching {Exchange.read(bytes)}.exceptionOrNull() is ImportIssue)
        }
        val accounts=books.getValue("trial-accounts.xlsx").table("Счета")
        check(accounts.rows.single().takeLast(2)==listOf("-0,25","Расхождение"))
        val rolls=books.getValue("trial-rolls.xlsx").table("Рулоны")
        check(rolls.rows.size==3 && rolls.rows.count {it[2]=="4"}==2)
        check(rolls.rows.map {it[3]}.toSet()==setOf("190","185.5","—") ||
            rolls.rows.map {it[3]}.toSet()==setOf("190","185,5","—"))
    }

    @Test fun trialNumericCellsRespectPrecisionIdentifiersAndOriginalControls() {
        val accounts=TableData("Счета",listOf("ID","Введено","Отклонение"),emptyList())
        check(Exchange.reportNumber(accounts,0,"0011")==null)
        check(Exchange.reportNumber(accounts,1,"  −42,30 ")=="-42.30")
        check(Exchange.reportNumber(accounts,2,"+0,25")=="0.25")
        check(Exchange.reportNumber(accounts,1,"9999999999999,99")=="9999999999999.99")
        for(value in listOf("99999999999999,99","=1+1","1e13","1,234","—","23/01"))
            check(Exchange.reportNumber(accounts,1,value)==null)
        val rolls=TableData("Рулоны",listOf("Вес, кг","Длина, м"),emptyList())
        check(Exchange.reportNumber(rolls,0,"0,0001")=="0.0001")
        check(Exchange.reportNumber(rolls,1,"185.5")=="185.5")
        check(Exchange.reportNumber(rolls,0,"12345678901234.56")==null)
        check(Exchange.reportNumber(rolls,1,"—")==null)
        check(Exchange.reportNumber(rolls,1,"0.0000000000001")==null)
        check(Exchange.reportNumber(accounts.copy(name="Наличие"),1,"205")==null)
        val sample=accounts.copy(rows=listOf(listOf("0011","=1+1","99999999999999,99")))
        val book=Snapshot(listOf(sample))
        Exchange.checkReport(Exchange.write(book,true),book)
    }

    @Test fun trialSpreadsheetSeparatesControlsFromProfileAndBlocksObsoleteChecks()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val before=db.exportAll()
            val review=db.migrate(context,financeLoanSample,true,opts)
            val enabled=review.archive.filter {it.type==LOAN_REVIEW}.map {it.line}.toSet()
            val trial=db.migrate(context,financeLoanSample,true,opts.copy(loans=enabled))
            val form=MigrationForm().apply {
                pm=true
                raw=financeLoanSample
                result=trial
                requireAll(true)
                compareBalance("11","9701")
                checkLoan("loan-out","300")
            }
            val report=form.trialReport()
            check(report.table("Счета").rows.single().last()=="Расхождение")
            val debts=report.table("Займы").rows
            check(debts.single {it[0]=="loan-out"}.drop(1)==listOf("Вам должны","300,00","300","Совпало"))
            check(debts.single {it[0]=="loan-in"}.last()=="Без сверки")
            check(report.table("Изменения").rows.map {it.single()}==trial.changes)
            check(report.sheets.none {it.name in listOf("Wallet","SourceRow")})
            val bytes=Exchange.write(report,true)
            Exchange.checkReport(bytes,report)
            check(runCatching {Exchange.read(bytes)}.exceptionOrNull() is ImportIssue)
            form.compareBalance("11","9700")
            check(runCatching {Exchange.checkReport(bytes,form.trialReport())}.exceptionOrNull() is ImportIssue)
            form.updateRub(3,"20")
            check(runCatching {form.trialReport()}.exceptionOrNull() is ImportIssue)
            form.reopenOptions()
            check(runCatching {form.trialReport()}.exceptionOrNull() is ImportIssue)
            check(db.exportAll().sheets==before.sheets)
        }
    }

    @Test fun trialSpreadsheetListsEachRollAndDistinguishesWeightOnlyChecks()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val raw="ПНД Белая\n13см45мк 300р/кг 4кг(190м);4кг(185м)"
            val trial=db.migrate(context,raw,false,opts)
            val form=MigrationForm().apply {result=trial}
            val item=trial.counts.getValue(2)
            form.countLine(2,item,"4;4")
            val first=form.trialReport()
            check(first.table("Наличие").rows.single().last()=="Совпало только по весу")
            val rolls=first.table("Рулоны").rows
            check(rolls.size==2 && rolls.map {it[2]}==listOf("4","4"))
            check(rolls.map {it[3]}.toSet()==setOf("185","190"))
            form.countLine(2,item,"4(185);4(190)")
            val report=form.trialReport()
            check(report.table("Наличие").rows.single().last()=="Совпало")
            Exchange.checkReport(Exchange.write(report,true),report)
            form.beginTrial()
            check(runCatching {form.trialReport()}.exceptionOrNull() is ImportIssue)
            check(db.exportAll().sheets==before.sheets)
        }
    }

    @Test fun reopeningFinanceTrialDropsApprovalsAndRebuildsGapInNewZone()=runBlocking {
        val original=org.json.JSONObject(financeLoanSample).apply {
            getJSONArray("arrear_transaction_relations").put(
                org.json.JSONObject("""{"id":5,"arrearId":"out","transactionId":"missing"}"""))
        }.toString()
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val form=MigrationForm().apply {
                pm=true
                raw=original
                day="30.12.2026"
                requireAll(true)
            }
            suspend fun preview():MigrationTrial {
                form.beginTrial()
                val trial=db.migrate(context,form.raw,form.pm,form.options())
                form.result=trial
                form.retry=false
                return trial
            }
            val groups=preview().reconciliation
            val gap=groups.mapNotNull {it.check}.single()
            form.confirmGap(gap,"300",true)
            form.loans=setOf(requireNotNull(groups.single {it.kind==PmReviewKind.COMPLETE}.debt))
            preview()
            form.compareBalance("11","9700")
            form.checkLoan("loan-out","300")
            form.checkLoan("loan-in","0")
            form.approved=true
            check(form.readyToApply())
            form.reopenOptions()
            check(form.retry && form.editingOptions && form.result==null && !form.readyToApply())
            check(form.pm && form.raw==original && form.strict && form.loans.isEmpty())
            check(form.balances.isEmpty() && form.loanAmounts.isEmpty() && form.confirmedGaps.isEmpty())
            form.zone="UTC"
            form.codes="2=USD,2=EUR"
            check(runCatching {preview()}.exceptionOrNull() is ImportIssue)
            check(form.retry && !form.editingOptions && form.result==null && !form.canApprove())
            form.codes=""
            val rebuilt=preview()
            check(rebuilt.loans.isEmpty() && !form.canApprove() && form.coverage().missing==1)
            check(rebuilt.reconciliation.mapNotNull {it.check}.single()!=gap)
            check(runCatching {form.confirmGap(gap,"300",true)}.isFailure)
            check(db.journal().wallets().isEmpty())
        }
    }

    @Test fun reopeningNotebookKeepsEditsButRequiresNewCountsWithoutCurrencyCodes()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val form=MigrationForm().apply {
                raw="ПНД Белая\n14см45мк 280р/кг 4кг\n14см45мк 280р/кг 6кг"
                day="30.12.2026"
                codes="незаконченный ввод FinancePM"
                edits=mapOf(2 to "14см45мк 280р/кг 5кг")
                ignored=setOf(3)
                requireAll(true)
            }
            val trial=db.migrate(context,form.raw,false,form.options())
            form.result=trial
            form.countLine(2,trial.counts.getValue(2),"5")
            form.approved=true
            check(form.readyToApply())
            form.reopenOptions()
            form.day="31.12.2026"
            form.place="Второй склад"
            form.beginTrial()
            val next=db.migrate(context,form.raw,false,form.options())
            form.result=next
            form.retry=false
            check(next.cutoff=="2026-12-31" && next.counts.keys==setOf(2))
            check(next.counts.getValue(2).amounts==listOf("5"))
            check(form.strict && form.counts.isEmpty() && !form.canApprove())
            check(db.exportAll().sheets==before.sheets)
        }
    }

    @Test fun confirmedLoanGapOnlyPostsKnownMovementsAndPreservesMissingReferences()=runBlocking {
        val raw=org.json.JSONObject(financeLoanSample).apply {
            getJSONArray("arrear_transaction_relations").put(
                org.json.JSONObject("""{"id":5,"arrearId":"out","transactionId":"missing"}"""))
        }.toString()
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val preview=db.migrate(context,raw,true,opts)
            val row=preview.reconciliation.single {it.kind==PmReviewKind.GAP}
            val full=preview.reconciliation.single {it.kind==PmReviewKind.COMPLETE}
            val gap=requireNotNull(row.check)
            check(row.lines.size==2 && gap.missing.size==1 && gap.lent && gap.signed==30000L)
            check(preview.statements.single().skipped.size==4 && preview.loans.isEmpty())
            val form=MigrationForm().apply {result=preview}
            check(runCatching {form.confirmGap(gap,"300",false)}.isFailure)
            check(runCatching {form.confirmGap(gap,"300.01",true)}.isFailure)
            form.confirmGap(gap,"300,00",true)
            val input=opts.copy(loans=setOf(requireNotNull(full.debt)),confirmedGaps=form.confirmedGaps)
            for(bad in listOf(input.copy(day="2026-12-29"),input.copy(zone="UTC"),
                input.copy(loans=input.loans+gap.debt),input.copy(confirmedGaps=mapOf(gap.debt to gap.copy(signed=-30000L))))) {
                check(runCatching {db.migrate(context,raw,true,bad)}.exceptionOrNull() is ImportIssue)
            }
            check(runCatching {db.migrate(context,raw.replace("Дом","Счёт"),true,input)}.exceptionOrNull() is ImportIssue)
            val selected=db.migrate(context,raw,true,input)
            check(selected.archive.single {it.line==gap.missing.single()}.type==REVIEW)
            check(selected.statements.single().closing==970000L && selected.statements.single().skipped.isEmpty())
            check(selected.loans.single {it.id=="loan-out"}.signed==30000L)
            check(selected.reconciliation.all {it.included})
            db.checkMigration(context,selected,raw,true,input)
            check(db.journal().wallets().isEmpty())
            form.reset()
            check(form.confirmedGaps.isEmpty())
        }
    }

    @Test fun reconciliationDistinguishesMismatchesAndNeverInfersLinksFromEqualCash()=runBlocking {
        val orphan=org.json.JSONObject(financeLoanSample).apply {
            val links=getJSONArray("arrear_transaction_relations")
            links.remove(1)
            links.remove(0)
            for(i in 0..1) getJSONArray("transactions").getJSONObject(i).put("name","Пара").put("sum","500")
        }.toString()
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val trial=db.migrate(context,orphan,true,opts)
            val unlinked=trial.reconciliation.single {it.kind==PmReviewKind.UNLINKED}
            check(unlinked.lines.size==2 && "не подтверждена" in unlinked.detail)
            check(trial.statements.single().skipped.size==4)
            val broken=financeLoanSample.replace(""""sum":"200"""",""""sum":"501"""")
            val group=db.migrate(context,broken,true,opts).reconciliation.single {it.kind==PmReviewKind.CONFLICT}
            check(group.check==null && group.problems.values.any {"превышает" in it})
            val repeated=financeLoanSample.replace(""""transactionId":"b"""",""""transactionId":"a"""")
            val duplicate=db.migrate(context,repeated,true,opts).reconciliation.single {it.kind==PmReviewKind.CONFLICT}
            check(duplicate.problems.values.any {"Повторная связь" in it} && duplicate.check==null)
            val extra=org.json.JSONObject(orphan).apply {
                getJSONArray("transactions").getJSONObject(0).put("source",5)
            }.toString()
            val pending=db.migrate(context,extra,true,opts)
            check(pending.reconciliation.single {it.kind==PmReviewKind.OTHER}.lines.size==1)
        }
    }

    @Test fun loanLinkChecksSeparateMissingRepeatedAndCrossAccountReferencesByFile() {
        fun row(n:Int,section:String,json:String)=SourceRow("pm-a",n,"",REVIEW,json,section+" · Только архив")
        fun link(n:Int,loan:Int,tx:Int)=row(n,"arrear_transaction_relations","""{"arrearId":$loan,"transactionId":$tx}""")
        fun move(n:Int,id:Int,wallet:Int,amount:String)=row(n,"transactions","""{"id":$id,"accountId":$wallet,"sum":"$amount"}""")
        val rows=listOf(link(1,1,40),link(2,1,41),link(3,1,42),link(4,1,42),link(5,2,43),link(6,1,44),
            row(7,"arrears","""{"id":1,"accountId":20}"""),move(8,40,20,"5.000"),
            move(9,42,20,"0"),move(10,43,20,"5.004"),move(11,44,21,"6"),
            move(12,41,20,"5").copy(source="pm-b"))
        val checks=financeChecks(rows).associate {it.check to it.items.mapKeys {entry->entry.key.line}}
        val links=checks.getValue(PmCheck.LOAN_LINK)
        check(links.keys==setOf(2,3,4,5,6))
        check("Нет исходной операции" in links.getValue(2) && "заём № 7" in links.getValue(2))
        check(listOf(3,4).all {"нескольких связях" in links.getValue(it)})
        check("Нет записи займа" in links.getValue(5))
        check("Разные счета" in links.getValue(6) && "операция № 11" in links.getValue(6))
        check(checks.getValue(PmCheck.MONEY).keys==setOf(9,10))
        check(financeChecks(rows.reversed()).single {it.check==PmCheck.LOAN_LINK}.items.keys.map {it.line}.toSet()==links.keys)
    }

    private val context get()=RuntimeEnvironment.getApplication()
    private val opts=Cutover("2026-12-30",2026,"Склад","Europe/Moscow",emptyMap())
    private val sample="""{"version":2,
        "accounts":[{"id":11,"name":"Дом","active":1,"currencyId":1,"balance":"10000.0"},{"id":12,"name":"Поездки","active":1,"currencyId":2,"balance":"0.0"}],
        "currencies":[{"id":1,"shortName":"руб.","point":0},{"id":2,"shortName":"USD","point":2}],
        "categories":[{"id":2,"type":2,"name":"Кафе","parentId":1},{"id":1,"type":2,"name":"Еда","parentId":0}],
        "transactions":[
        {"id":"a","available":1,"source":0,"type":2,"sum":"125.5","date":"1704067200000","categoryId":2,"accountId":11},
        {"id":"b","available":1,"source":0,"type":2,"sum":"125.5","date":"1704067200000","categoryId":2,"accountId":11},
        {"id":"c","available":1,"source":1,"type":2,"sum":"8300.0","date":"1704067200000","accountId":11},
        {"id":"d","available":1,"source":1,"type":1,"sum":"100.0","date":"1704067200000","accountId":12},
        {"id":"e","available":1,"source":3,"type":1,"sum":"10.0","date":"1704067200000","accountId":12}],
        "transfers":[{"id":"p","available":1,"transactionIdFrom":"c","transactionIdTo":"d"}]}"""
    @Test fun monthlyHistorySurvivesTransferWithoutStockOrCash()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="""02.09
32см75мк 4кг (100шт.35см; 50шт.20см)
2кг (-20шт.40см)
2кг+3кг
01.10
12см70мк 5кг (40шт.25см)"""
            val moved=db.migrate(context,raw,false,opts.copy(edits=mapOf(3 to "2кг (20шт.40см)")))
            val totals=historyTotals(moved.archive)
            check(totals.size==2 && totals[0]=="2026-09 · записей 2 · 6 кг · 170 шт · 53 м без припусков")
            check("5 кг · 40 шт · 10 м" in totals[1])
            db.replace(moved.trial)
            check(db.stockDao().items().isEmpty() && db.journal().ledger().live.isEmpty())
            check(db.journal().ledger().balances.getValue("card")==1000000L)
            val another=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {
                another.replace(another.inspect(Exchange.read(Exchange.write(db.exportAll()))))
                check(historyTotals(another.sourceDao().rows())==totals)
                check(another.migrate(context,raw,false,opts).trial.same)
            } finally {another.close()}
        } finally {db.close()}
    }

    @Test fun separateNotesMessagesLengthsSettingsAndUncertainStockBeforeApplying()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="""ПВД прозрачная
12см65мк 300р/кг 4кг;4кг
65мкм:
✅12см 55м/кг
Если 300р./кг.
Добрый день! Готово
Пакеты:
180*410=500 шт.
ПВД 12см65мк 300р/кг 7кг
07.09
12см65мк 2кг (70шт.25см)
ПВД 12см 65мк отрез 320мм
приПой 124 время 250°"""
            val preview=db.migrate(context,raw,false,opts)
            val rows=preview.archive
            check(filterSources(rows,LENGTH_GUIDE,"").map {it.line}==listOf(3,4,5))
            check(filterSources(rows,CUSTOMER_TEXT,"").map {it.line}==listOf(6,7,8))
            check(filterSources(rows,SHOP_SETTINGS,"").map {it.line}==listOf(12,13))
            check(filterSources(rows,SHOP_SETTINGS,"припой").single().line==13)
            check(filterSources(rows,ARCHIVE,"2026-09").single().line==11)
            check(filterSources(rows,REVIEW,"").single().line==9)
            check("На сверку · 1" in preview.totals)
            db.replace(preview.trial)
            check(db.stockDao().items().map {it.initial}==listOf("4","4"))
            check(db.journal().ledger().live.isEmpty())
            check(db.migrate(context,raw,false,opts).trial.same)
            check(db.exportAll()==Exchange.read(Exchange.write(db.exportAll())))
        } finally {db.close()}
    }

    @Test fun optInLoansRequireCompleteLinksAndNeverEnterIncome()=runBlocking {
        val raw=financeLoanSample
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val review=db.migrate(context,raw,true,opts)
            val choices=review.archive.filter {it.type==LOAN_REVIEW}
            check(choices.size==2 && "вам должны 300,00" in choices.first().note)
            check(review.trial.next.table("Movement").rows.isEmpty())
            val opts2=opts.copy(loans=choices.map {it.line}.toSet())
            for(broken in listOf(raw.replace("\"b\"}","\"missing\"}"),raw.replace("\"200\"","\"501\""),
                raw.replace("\"b\"}","\"a\"}"))) {
                check(runCatching {db.migrate(context,broken,true,opts2)}.exceptionOrNull() is ImportIssue)
                check(db.journal().wallets().isEmpty())
            }
            val transfer=db.migrate(context,raw,true,opts2)
            check(review.statements.single().skipped.size==4)
            val loanFlow=transfer.statements.single().flows.getValue(LOAN_IMPORTED)
            check(loanFlow.incoming.pmMoney()=="900,00" && loanFlow.outgoing.pmMoney()=="1200,00")
            check(transfer.statements.single().closing==970000L)
            check(transfer.loans.associate {it.id to it.signed}==mapOf("loan-out" to 30000L,"loan-in" to 0L))
            val controls=MigrationForm().apply {result=transfer;approved=true}
            controls.checkLoan("loan-out","299,99")
            check(controls.hasDifferences() && !controls.approved && !controls.readyToApply())
            controls.checkLoan("loan-out","300.00")
            controls.checkLoan("loan-in","0")
            controls.approved=true
            check(controls.readyToApply())
            controls.result=review
            check(controls.hasDifferences())
            controls.reset()
            check(controls.loanAmounts.isEmpty() && !controls.approved)
            check(db.journal().wallets().isEmpty())
            db.replace(transfer.trial)
            val source=db.exportAll()
            val crossed=source.copy(sheets=source.sheets.map {table->
                if(table.name!="SourceRow") table else table.copy(rows=table.rows.map {row->
                    val index=table.columns.indexOf("raw")
                    row.toMutableList().apply {
                        set(index,row[index]?.replace("\"arrearId\":\"out\"","\"arrearId\":\"in\""))
                    }
                })
            })
            check(crossed!=source)
            val rejected=runCatching {db.inspect(crossed)}.exceptionOrNull()
            check(rejected is ImportIssue && "SourceRow" in rejected.detail)
            check(db.exportAll().sheets==source.sheets)
            val book=db.journal().ledger()
            check(book.balances==mapOf("pm-11" to 970000L,"loan-out" to 30000L,"loan-in" to 0L))
            check(book.wallets.single {it.archived}.id=="loan-in")
            val a=db.analytics()
            val first="2024-01-01"
            val last="2024-01-02"
            val mid=book.walletPeriods(first..first)
            check(mid.moneyAccounts().single().end.quantity==1040000L)
            check(mid.loanDues(false).single().settlement=="loan-in")
            check(mid.loanDues(false).sumKnown()==70000L && mid.loanDues(true).sumKnown()==30000L)
            val snapshot=statementRows(a,first,last,methods.first())
            check(snapshot.table("Остатки денег").rows.single()[2]=="9700.00")
            check(snapshot.table("Займы · мне должны").rows.single()[2]=="300.00")
            check(snapshot.table("Займы · я должен").rows.isEmpty())
            check(snapshot.table("Расчёты по займам").rows.size==4)
            check(snapshot.table("Движения").rows.size==4)
            check(book.live.size==4 && book.live.all {it.revision.kind==2})
            check(book.cashLines("2024-01-01".."2026-12-30").all {it.kind in 2..3})
            check(db.migrate(context,raw,true,opts2).trial.same)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            check(a.sales.trade.tender.single().id=="pm-11")
            val journal=db.journal()
            val repay=Draft(kind=2,wallet="loan-out",target="pm-11",amount="300",day=last)
            for(bad in listOf(repay.copy(amount="301"),repay.copy(fee="1"),repay.copy(day="2023-12-31"),
                repay.copy(kind=0,target="",label="Еда"),repay.copy(wallet="pm-11",target="loan-out"))) {
                check(runCatching {journal.commit(bad)}.isFailure)
                check(journal.ledger().balances==book.balances)
            }
            check(journal.commit(repay))
            check(journal.ledger().balances.getValue("loan-out")==0L)
            check(journal.ledger().balances.getValue("pm-11")==1000000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        } finally {db.close()}
    }

    @Test fun increasedLoanStaysSeparateFromIncomeOnReplayAndRestore()=runBlocking {
        val raw="""{"version":2,
          "accounts":[{"id":1,"name":"Дом","active":1,"currencyId":1,"balance":"0.0"}],
          "currencies":[{"id":1,"shortName":"RUB","point":0}],
          "categories":[{"id":19,"type":2,"name":"Другое","parentId":0}],
          "transfers":[],
          "arrears":[{"id":"1","available":1,"accountId":1,"name":"Demo","balance":"0.0"}],
          "transactions":[
            {"id":"1","available":1,"source":0,"type":2,"categoryId":19,"sum":"123.0","date":"1798675200000","accountId":1},
            {"id":"2","available":1,"source":2,"type":1,"sum":"500.0","date":"1798761600000","accountId":1},
            {"id":"3","available":1,"source":4,"type":1,"sum":"100.0","date":"1798761600000","accountId":1},
            {"id":"4","available":1,"source":3,"type":2,"sum":"200.0","date":"1798761600000","accountId":1}],
          "arrear_transaction_relations":[
            {"id":1,"arrearId":"1","transactionId":"4"},
            {"id":2,"arrearId":"1","transactionId":"2"},
            {"id":3,"arrearId":"1","transactionId":"3"}]}"""
        val cutoff=opts.copy(day="2027-01-01")
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val preview=db.migrate(context,raw,true,cutoff)
            val choice=preview.archive.single {it.type==LOAN_REVIEW}
            check("Получено 600,00" in choice.note && "вы должны 400,00" in choice.note)
            check(preview.statements.single().closing==-12300L && preview.loans.isEmpty())
            val include=cutoff.copy(loans=setOf(choice.line))
            for (bad in listOf(raw.replace("\"source\":4","\"source\":2"),
                raw.replace("\"source\":4","\"source\":5"),
                raw.replace("\"source\":4,\"type\":1","\"source\":4,\"type\":2"),
                raw.replace("200.0","600.01"),raw.replace("100.0","0.0"))) {
                check(runCatching {db.migrate(context,bad,true,include)}.exceptionOrNull() is ImportIssue)
            }
            check(db.journal().wallets().isEmpty())
            val trial=db.migrate(context,raw,true,include)
            check(trial.statements.single().closing==27700L && trial.loans.single().signed==-40000L)
            db.replace(trial.trial)
            val current=db.exportAll()
            check(db.migrate(context,raw,true,include).trial.same)
            val copy=Exchange.read(Exchange.write(current))
            Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {fresh->
                fresh.replace(fresh.inspect(copy))
                val ledger=fresh.journal().ledger()
                check(ledger.balances==mapOf("pm-1" to 27700L,"loan-1" to -40000L))
                check(ledger.live.count {it.revision.kind==2}==3)
                check(ledger.live.single {it.revision.kind!=2}.amount==-12300L)
                check(ledger.live.single {it.revision.title=="Увеличение займа"}.received==10000L)
                val extra=Draft(day=cutoff.day,kind=2,wallet="loan-1",target="pm-1",amount="1")
                check(runCatching {fresh.journal().commit(extra)}.isFailure)
                check(fresh.exportAll()==current)
            }
        }
    }

    @Test fun stageAndRestore()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val empty=db.exportAll()
            val m=db.migrate(context,sample,true,opts)
            check(m.archive.count {it.type==REVIEW}==1)
            check(empty==db.exportAll())
            db.replace(m.trial)
            val book=db.journal().ledger()
            check(book.balances==mapOf("pm-11" to 144900L,"pm-12" to 10000L))
            check(book.live.size==3 && book.live.count {it.revision.kind==2}==1)
            check(Directory(book.categories).path("pm-2")=="Еда → Кафе")
            check(db.migrate(context,sample,true,opts).trial.same)
            val note="""[ ] ПНД Прозрачная
[X] 10см40мк 295р./кг 5кг;5кг;5кг;5кг;5,2кг(420м);4.6кг;
[ ] 40см 80мк 295р./кг24.7кг;26 5кг;
22.11
1.5кг(125шт.37см)8.9кг остаток
27.11
20см80мк 7.8кг(1000шт.25см)3.6кг остаток
8кг(100шт.35см)"""
            val n=db.migrate(context,note,false,opts)
            check(n.archive.count {it.type==REVIEW}==3) {n.archive.map {it.line to it.type}.toString()}
            check(n.archive.single {it.type==ARCHIVE}.day=="2026-11-27")
            check(db.stockDao().items().isEmpty())
            val no=db.migrate(context,note,false,opts.copy(ignored=setOf(2)))
            check(no.trial.next.table("StockItem").rows.isEmpty())
            db.replace(n.trial)
            val items=db.stockDao().items()
            check(items.size==6 && items.all {it.cost==null} && items.sumOf {number(it.initial)}.label()=="29,8")
            check(items[4].measured=="420")
            check(db.migrate(context,note,false,opts).trial.same)
            check(db.exportAll()==Exchange.read(Exchange.write(db.exportAll())))
            db.replace(db.inspect(empty))
            check(db.exportAll()==empty)
        } finally {db.close()}
    }
    @Test fun archiveSizesPreserveMixedLengthsAndCorrectionsWithoutDoublingWeight()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="""05.08
24,5см70мк
3кг(100шт.20см;20шт.35см;15шт.20,0см)
2кг(-30шт.20см)
24.50см 70мкм 1,5кг(10шт.35см)
24,5см80мк 1кг(5шт.40см)
06.08
3кг(50шт.20см)
07.08.26
24,5см70мк 4кг(10шт.20см)
01.09
24,5см70мк 5кг(15шт.35см)
24,5см70мк 6кг"""
            val preview=db.migrate(context,raw,false,opts)
            check(preview.archive.single {it.line==10}.type==REVIEW)
            check(archiveSizes(preview.archive).groups.sumOf {it.pieces}==165L)
            val changes=opts.copy(edits=mapOf(4 to "2кг(30шт.20см)",9 to "07.08.2026"),confirmedMass=preview.massReadings.filterKeys {it==13})
            val ready=db.migrate(context,raw,false,changes)
            check(ready.archive.single {it.line==8}.type==REVIEW)
            check(ready.archive.single {it.line==13}.type==MASS_ARCHIVE)
            val view=archiveSizes(ready.archive)
            check(view.omitted==0 && view.groups.size==3 && view.groups.first().month=="2026-09")
            val group=view.groups[1]
            check(group.size==MaterialSize("24,5","70") && group.month=="2026-08")
            check(group.kg.label()=="10,5" && group.pieces==185L && group.metres.label()=="41,5")
            check(group.lengths.map {it.count}==listOf(155L,30L))
            check(group.lengths.first().rows.map {it.line}==listOf(3,4,10))
            check(group.lengths.last().rows.map {it.line}==listOf(3,5))
            check(group.lengths.first().rows[1].raw.contains("-30шт"))
            check(group.lengths.sumOf {it.metres}.compareTo(group.metres)==0)
            check(view.groups.sumOf {it.kg}.label()=="16,5")
            db.replace(ready.trial)
            check(db.stockDao().items().isEmpty() && db.journal().ledger().live.isEmpty())
            check(archiveSizes(db.sourceDao().rows())==view)
            val restored=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {
                restored.replace(restored.inspect(Exchange.read(Exchange.write(db.exportAll()))))
                check(archiveSizes(restored.sourceDao().rows())==view)
            } finally {restored.close()}
            check(db.migrate(context,raw,false,opts).trial.same)
            val old=ready.archive.first {it.type==ARCHIVE}.copy(note="Неизвестные размеры")
            check(archiveSizes(listOf(old)).omitted==1)
        } finally {db.close()}
    }

    @Test fun explicitChoiceForArchiveRemaindersDoesNotCreateStock()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="""03.09
21см70мк 11,45кг(333шт.35см; 122шт.30см)ост.4.2кг
2кг(90шт.30см)8кг остаток
2кг(-10шт.30см)8кг остаток"""
            val draft=db.migrate(context,raw,false,opts)
            val (one,two,bad)=draft.archive.filter {it.type==REVIEW}
            val choices=remainderChoices(one,one.raw)
            check(choices.size==2 && "7,25 кг" in choices.last().caption)
            check(remainderChoices(two,two.raw).size==1)
            check(remainderChoices(bad,bad.raw).isEmpty())
            val edited=mapOf(one.line to choices.last().corrected,two.line to remainderChoices(two,two.raw).single().corrected)
            val ready=db.migrate(context,raw,false,opts.copy(edits=edited))
            val totals=historyTotals(ready.archive).single()
            check("9,25 кг" in totals && "545 шт" in totals)
            check(ready.archive.first {it.line==one.line}.raw==one.raw)
            db.replace(ready.trial)
            check(db.stockDao().items().isEmpty() && db.journal().ledger().live.isEmpty())
            check(historyTotals(db.sourceDao().rows()).single()==totals)
            check(db.migrate(context,raw,false,opts).trial.same)
        } finally {db.close()}
    }
    @Test fun rejectAmbiguity()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            for(raw in listOf(sample.replace("From\":\"c","From\":\"z"),sample.replace("\"version\":2","\"version\":2,\"version\":2"),
                sample.replace("\"id\":\"b","\"id\":\"a"),sample.replace("USD","?"))) {
                check(runCatching {db.migrate(context,raw,true,opts)}.isFailure)
            }
            check(db.journal().wallets().isEmpty())
        } finally {db.close()}
    }
    @Test fun confirmBagStockWithWrappedLineAndNoInventedCost()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val line="[X] 18см*43см 65мк-135"
            val raw="Пакет\n$line\n\nшт.3.74р.\nПВД 18см*43см 65мк 70шт 3,74р."
            val draft=db.migrate(context,raw,false,opts)
            check(draft.archive.single {it.type==REVIEW}.line==2)
            check(draft.trial.next.table("StockItem").rows.size==1)
            val chosen=opts.copy(edits=mapOf(2 to "ПВД "+cleanNote(line)))
            val skipped=db.migrate(context,raw,false,chosen.copy(ignored=setOf(4)))
            check(skipped.trial.next.table("StockItem").rows.size==1)
            val verified=db.migrate(context,raw,false,chosen)
            check(db.stockDao().items().isEmpty())
            check(verified.archive.single {it.line==2}.raw==line)
            db.replace(verified.trial)
            val catalog=db.catalogDao().catalog()
            val stock=db.stockDao().snapshot(catalog)
            val v=catalog.variants.single()
            check(v.type=="bag" && v.priceUnit=="шт" && number(v.price).label()=="3,74")
            check(catalog.values.getValue(v.id)["length"]=="43")
            check(stock.active().size==2 && stock.active().sumOf {it.quantity}.label()=="205")
            check(stock.active().all {it.remainingCost==null})
            check(db.migrate(context,raw,false,opts).trial.same)
            check(db.journal().ledger().live.isEmpty())
        } finally {db.close()}
    }

    @Test fun cutoverListsEveryRollAndPreservesMultiplicitiesOnRestore()=runBlocking {
        check(controlDelta(listOf("a","a","b"),listOf("b","a"))==listOf("Было · a"))
        check(controlDelta(listOf("a","b"),listOf("b","a","a"))==listOf("Стало · a"))
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val notes="[ ] ПНД Прозрачная\n[ ] 14см40мк 300р./кг 4кг;4кг;5,2кг;"
            val t=db.migrate(context,notes,false,opts)
            val added=t.changes.filter {it.startsWith("Стало · Экземпляр · ")}
            check(added.size==3 && added.distinct().size==3 && added.count {" · 4 кг · " in it}==2)
            check(added.single {" · 5,2 кг · " in it}.contains("без стоимости"))
            check(db.exportAll()==before)
            db.replace(t.trial)
            val details=db.controlTotals()
            check(details==t.totals.drop(t.totals.indexOf("После переноса")+1))
            check(db.migrate(context,notes,false,opts).changes.isEmpty())
            val archive=Exchange.read(Exchange.write(db.exportAll()))
            db.replace(db.inspect(before))
            check(db.controlTotals().none {it.startsWith("Экземпляр · ")})
            db.replace(db.inspect(archive))
            check(db.controlTotals()==details)
        } finally {db.close()}
    }

    @Test fun optionalBasisDoesNotCreateIncomeOrChangeTheForeignBalance()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val file="""{"version":2,
                "accounts":[{"id":"u","name":"Поездка","active":1,"currencyId":2,"balance":"90"}],
                "currencies":[{"id":2,"shortName":"USD","point":2}],
                "categories":[{"id":1,"type":1,"name":"Поступление","parentId":0},
                    {"id":2,"type":2,"name":"Оплата","parentId":0}],
                "transactions":[
                    {"id":"one","type":1,"available":1,"source":0,"categoryId":1,"sum":"10","date":"1704067200000","accountId":"u"},
                    {"id":"two","type":2,"available":1,"source":0,"categoryId":2,"sum":"10","date":"1704153600000","accountId":"u"}],
                "transfers":[]}"""
            val before=db.exportAll()
            val trial=db.migrate(context,file,true,opts)
            val opening=trial.valuations.single {it.opening}
            val income=trial.valuations.single {!it.opening}
            check(opening.rub==null && income.rub==null)
            check(trial.archive.count {"Рублёвая стоимость неизвестна" in it.note}==2)
            val form=MigrationForm()
            form.approved=true
            form.updateRub(income.line,"930,00")
            form.updateRub(opening.line,"7470")
            check(!form.approved && form.pendingRub)
            val values=form.rublesByLine()
            check(values==mapOf(income.line to 93000L,opening.line to 747000L))
            form.updateRub(opening.line,"1,001")
            check(runCatching {form.rublesByLine()}.exceptionOrNull() is ImportIssue)
            form.reset()
            check(form.rublesByLine().isEmpty() && !form.pendingRub)
            for(bad in listOf(mapOf(2 to 100L),mapOf(opening.line to -1L),mapOf(income.line to 0L))) {
                check(runCatching {db.migrate(context,file,true,opts.copy(manualRub=bad))}.exceptionOrNull() is ImportIssue)
            }
            val ready=db.migrate(context,file,true,opts.copy(manualRub=values))
            check(db.exportAll()==before && ready.archive.map {it.raw}==trial.archive.map {it.raw})
            db.replace(trial.trial)
            val unknown=db.journal().ledger()
            check(unknown.valuation.costs.getValue("pm-t-two").rub==null)
            db.replace(db.inspect(before))
            db.replace(ready.trial)
            val known=db.journal().ledger()
            check(known.balances==unknown.balances && known.balances.getValue("pm-u")==9000L)
            check(known.live.size==2 && known.valuation.costs.getValue("pm-t-two").rub==84000L)
            check(known.valuation.state.getValue("pm-u")==CurrencyState(9000L,756000L))
            check(db.migrate(context,file,true,opts).trial.same)
            check(runCatching {db.migrate(context,file,true,opts.copy(manualRub=values))}.exceptionOrNull() is ImportIssue)
            val copy=Exchange.read(Exchange.write(db.exportAll()))
            db.replace(db.inspect(before))
            db.replace(db.inspect(copy))
            check(db.journal().ledger().valuation.state==known.valuation.state)
        } finally {db.close()}
    }

    @Test fun missingActivityIsNotMistakenForAnInactiveEntry()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val unknown=sample.replaceFirst("\"available\":1,","")
            val result=db.migrate(context,unknown,true,opts)
            val suspect=result.archive.single {"Не указано состояние" in it.note}
            check(suspect.type==REVIEW)
            check(result.archive.count {it.type=="Операция"}==1)
            val noFlag=sample.replaceFirst("\"active\":1,","")
            check(runCatching {db.migrate(context,noFlag,true,opts)}.exceptionOrNull() is ImportIssue)
            val form=MigrationForm()
            form.pm=true
            form.codes="2=USD, 2=EUR"
            check(runCatching {form.options()}.exceptionOrNull() is ImportIssue)
            check(db.journal().wallets().isEmpty())
        } finally {db.close()}
    }

    @Test fun financeBatchMatchesManualPostingAndRollsBackOnLaterConflict()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        val regular=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            for(j in listOf(db.journal(),regular.journal())) {
                j.setup(Profile(),legacyWallets[0],legacyWallets[1])
                j.saveCategory(Category("c",0,"Покупки"))
            }
            val rows=(1..260).map {n->
                val key="pm-t-"+n
                if(n==3) Draft(action=key,kind=2,wallet="card",target="cash",amount="830",received="10",day=opts.day)
                else Draft(action=key,kind=0,wallet=if(n==4) "cash" else "card",amount="1",categoryId="c",day=opts.day)
            }
            val dao=db.journal()
            val empty=db.exportAll()
            check(runCatching {dao.importFinanceRows(rows+rows.first())}.isFailure)
            check(db.exportAll().sheets==empty.sheets)
            check(runCatching {dao.importFinanceRows(rows+rows.last().copy(action="pm-end",document="pm-end",categoryId="absent"))}.isFailure)
            check(db.exportAll().sheets==empty.sheets)
            dao.importFinanceRows(rows)
            val j=regular.journal()
            for(r in rows) check(j.commit(r,source="FinancePM"))
            fun Ledger.normalized()=live.map {it.copy(revision=it.revision.copy(recorded=0))}
            val actual=dao.ledger()
            val reference=j.ledger()
            check(actual.normalized()==reference.normalized())
            check(actual.valuation.costs==reference.valuation.costs && actual.balances==reference.balances)
            check(runCatching {dao.importFinanceRows(rows)}.isFailure)
            check(dao.ledger()==actual)
        } finally {db.close();regular.close()}
    }

    @Test fun longSameDayHistorySurvivesPreviewAndExcel()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val count=16000
            val payments=(1..count).joinToString(",") {n->
                """{"id":"x$n","available":1,"source":0,"type":2,"sum":"0.25","date":"1704067200000","categoryId":2,"accountId":11,"name":"Проезд"}"""
            }
            val data=sample.substringBefore("\"transactions\":")+""""transactions":[$payments],"transfers":[]}"""
            val start=System.nanoTime()
            val trial=db.migrate(context,data,true,opts)
            val staged=System.nanoTime()
            check(db.journal().wallets().isEmpty())
            check(trial.archive.count {it.type=="Операция"}==count)
            check(trial.statements.first().posted==count && trial.statements.first().closing==600000L)
            check(trial.statements.last().total==0)
            check(trial.cells in 400000..MAX_CELLS && trial.workbookBytes in 1..MAX_FILE)
            val next=trial.trial.next
            val restored=Exchange.read(Exchange.write(next))
            check(restored.sheets==next.sheets)
            val docs=restored.table("Document").rows
            check(docs.size==count && docs.first().first()=="pm-t-x1" && docs.last().first()=="pm-t-x16000")
            val journal=restored.table("Movement")
            check(journal.rows.sumOf {requireNotNull(it[journal.columns.indexOf("amount")]).toLong()}== -400000L)
            println("Synthetic FinancePM 16000, cells="+trial.cells+", bytes="+trial.workbookBytes+
                ", preview ms="+(staged-start)/1000000+", XLSX round trip ms="+(System.nanoTime()-staged)/1000000)
        } finally {db.close()}
    }

    @Test fun compareExternalBalancesByAccountWithoutCreatingAdjustments()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val checkDate=opts.copy(day="2024-01-01")
            val prepared=db.migrate(context,sample,true,checkDate)
            check(prepared.cutoff==checkDate.day)
            val rub=prepared.statements.single {it.id=="11"}
            val usd=prepared.statements.single {it.id=="12"}
            check(rub.total==3 && rub.posted==3 && rub.closing==144900L)
            check(rub.flows.getValue("Операция").outgoing.pmMoney()=="251,00")
            check(rub.flows.getValue("Перевод").outgoing.pmMoney()=="8300,00")
            check(usd.total==2 && usd.posted==1 && usd.skipped.single().reason.contains("Долговое"))
            check(usd.flows.getValue("Перевод").incoming.pmMoney()=="100,00")
            check(usd.matches("100") && usd.difference("110.00")?.pmMoney()=="10,00")
            check(usd.difference("−1,25")?.pmMoney()=="-101,25")
            check(usd.difference("100,000")==null && usd.difference("1e2")==null)
            val form=MigrationForm()
            form.result=prepared
            form.approved=true
            form.compareBalance("11","1449,00")
            check(!form.approved && !form.hasDifferences())
            form.compareBalance("12","110")
            form.approved=true
            check(!form.readyToApply())
            form.compareBalance("12","100")
            check(!form.readyToApply())
            form.approved=true
            check(form.readyToApply())
            form.compareBalance("12","10,0x")
            check(form.hasDifferences())
            form.compareBalance("12","")
            check(!form.hasDifferences() && !form.readyToApply())
            form.reset()
            check(form.balances.isEmpty() && !form.approved)
            check(db.journal().wallets().isEmpty())
            db.replace(prepared.trial)
            check(db.journal().ledger().balances==mapOf("pm-11" to 144900L,"pm-12" to 10000L))
            val replay=db.migrate(context,sample,true,opts)
            check(replay.trial.same && replay.cutoff.isEmpty() && replay.statements.isEmpty())
        } finally {db.close()}
    }

    @Test fun matchingNamesKeepIdsAndSignedOpeningsSeparate()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val same=sample.replace("Поездки","дом").replace("10000.0","-12.50")
                .replace("\"categories\":[","\"categories\":[{\"id\":3,\"type\":2,\"name\":\"кафе\",\"parentId\":1},")
                .replaceFirst("\"categoryId\":2","\"categoryId\":3")
            val trial=db.migrate(context,same,true,opts)
            check(trial.statements.map {it.name.lowercase()}.distinct().size==2)
            check(trial.statements.last().original=="дом" && trial.statements.last().name.startsWith("дом · №"))
            check(trial.statements.first().matches("-8563.50"))
            db.replace(trial.trial)
            val ledger=db.journal().ledger()
            val children=ledger.categories.filter {it.parent=="pm-1"}
            check(children.size==2 && children.map {it.name.lowercase()}.distinct().size==2)
            check(ledger.live.mapNotNull {it.revision.categoryId}.toSet()==setOf("pm-2","pm-3"))
            check(ledger.balances["pm-11"]== -856350L && ledger.balances["pm-12"]==10000L)
        } finally {db.close()}
    }

    @Test fun unpostedSourceRowsKeepTheirCutoffAndReasons()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val raw=sample.replaceFirst("\"available\":1","\"available\":0")
            val trial=db.migrate(context,raw,true,opts.copy(day="2023-12-31"))
            val rub=trial.statements.first()
            check(rub.closing==1000000L && rub.posted==0 && rub.total==3)
            check(rub.skipped.count {it.reason=="Неактивно"}==1)
            check(rub.skipped.count {it.reason=="Позже даты среза"}==2)
            check(trial.statements.last().skipped.size==2 && trial.statements.last().closing==0L)
            check(trial.trial.next.table("Movement").rows.isEmpty())
        } finally {db.close()}
    }

    @Test fun amendedHeaderRequiresNewMassReviewOnlyForAffectedLines()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val initial=db.exportAll()
            val form=MigrationForm().apply {
                raw="14.05\n18,5см60мк\n1кг+2кг\n18,5см55мк 4кг\n15.05.2026\n22см40мк 3кг"
                year="2026"
                day="30.12.2026"
            }
            suspend fun runTrial():MigrationTrial {
                form.beginTrial()
                val t=db.migrate(context,form.raw,false,form.options())
                form.retry=false
                form.result=t
                return t
            }
            val first=runTrial()
            check(first.massChoices==setOf(3,4,6))
            for(i in listOf(3,4,6)) {
                form.confirmMass(requireNotNull(form.result),i)
                check(!form.canApprove())
                runTrial()
            }
            form.approved=true
            check(form.readyToApply())
            form.edits=mapOf(2 to "18.50см 65мк")
            val changed=runTrial()
            check(!form.approved && !form.canApprove() && form.staleMass.keys==setOf(3))
            check(form.staleMass.getValue(3).gauge=="60" && changed.massReadings.getValue(3).gauge=="65")
            check(form.confirmedMass.keys==setOf(4,6))
            check(changed.archive.filter {it.type==MASS_ARCHIVE}.map {it.line}==listOf(4,6))
            check(runCatching {form.confirmMass(first,3)}.isFailure)
            form.confirmMass(changed,3)
            val refreshed=runTrial()
            check(form.canApprove() && form.staleMass.isEmpty())
            check(refreshed.archive.count {it.type==MASS_ARCHIVE}==3)
            form.reopenOptions()
            form.year="2025"
            val moved=runTrial()
            check(form.staleMass.keys==setOf(3,4) && form.confirmedMass.keys==setOf(6))
            check(moved.archive.single {it.type==MASS_ARCHIVE}.day=="2026-05-15")
            form.clearMass(4)
            check(!form.canApprove())
            form.confirmMass(moved,3)
            val final=runTrial()
            check(form.canApprove() && !form.approved)
            check(final.archive.single {it.line==4}.type==REVIEW)
            check(db.exportAll().sheets==initial.sheets)
            db.checkMigration(context,final,form.raw,false,form.options())
            db.replace(final.trial)
            check(db.stockDao().items().isEmpty() && db.journal().ledger().live.isEmpty())
            check(archivedMassTotals(db.sourceDao().rows())==listOf(
                "2025-05 · 2 экз. · 3 кг · выпуск неизвестен","2026-05 · 1 экз. · 3 кг · выпуск неизвестен"))
        }
    }

    @Test fun previouslyConfirmedWeightsDoNotReappearAfterCutoffOrExclusion()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val form=MigrationForm().apply {
                raw="14.05.2026\n11см40мк\n4кг+4кг"
                day="15.05.2026"
            }
            suspend fun trial():MigrationTrial {
                val t=db.migrate(context,form.raw,false,form.options())
                form.result=t
                form.retry=false
                return t
            }
            form.confirmMass(trial(),3)
            check(trial().archive.last().type==MASS_ARCHIVE)
            form.day="13.05.2026"
            check(trial().massChoices.isEmpty())
            check(form.staleMass.keys==setOf(3) && !form.canApprove())
            form.day="15.05.2026"
            val back=trial()
            check(back.archive.last().type==REVIEW && form.confirmedMass.isEmpty())
            form.confirmMass(back,3)
            check(trial().archive.last().type==MASS_ARCHIVE)
            form.ignored=setOf(2)
            val skipped=trial()
            check(skipped.archive.last().type==REVIEW && skipped.massChoices.isEmpty())
            check(!form.canApprove() && form.staleMass.keys==setOf(3))
            form.clearMass(3)
            form.ignored=emptySet()
            check(trial().archive.last().type==REVIEW && form.canApprove())
            check(form.staleMass.isEmpty() && form.confirmedMass.isEmpty())
        }
    }

    @Test fun archivedWeightsDoNotInventPiecesStockOrFinance()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val raw="""12.04
22см50мк 5кг+5кг+4,25кг
2кг
4кг (100шт.35см)
1кг+2
3кг ост.1кг
13.04
10кг
14.04.2026
22см50мк 8кг (200шт.35см)"""
            val choices=opts.copy(day="2026-04-13",place="")
            val trial=db.migrate(context,raw,false,choices)
            check(trial.massChoices==setOf(2,3))
            check(trial.archive.single {it.line==10}.type==REVIEW)
            check(trial.archive.single {it.line==10}.note.startsWith("Позже даты среза"))
            check(archivedMassTotals(trial.archive).isEmpty())
            val confirmed=db.migrate(context,raw,false,choices.copy(confirmedMass=(2..10).associateWith {trial.massReadings[it] ?: trial.massReadings.getValue(2)}))
            check(confirmed.archive.filter {it.type==MASS_ARCHIVE}.map {it.line}==listOf(2,3))
            check(archivedMassTotals(confirmed.archive)==listOf("2026-04 · 4 экз. · 16,25 кг · выпуск неизвестен"))
            check(historyTotals(confirmed.archive).single()=="2026-04 · записей 1 · 4 кг · 100 шт · 35 м без припусков")
            db.replace(confirmed.trial)
            val snapshot=db.exportAll()
            check(snapshot.sheets.filter {it.name!="SourceRow"}==before.sheets.filter {it.name!="SourceRow"})
            check(db.migrate(context,raw,false,choices).trial.same)
            val recovered=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {
                recovered.replace(recovered.inspect(Exchange.read(Exchange.write(snapshot))))
                check(archivedMassTotals(recovered.sourceDao().rows())==archivedMassTotals(confirmed.archive))
                check(recovered.stockDao().places().isEmpty())
            } finally {recovered.close()}
        } finally {db.close()}
    }

    @Test fun aMissingYearAndAnInvalidAmountCannotBecomeConfirmedConsumption()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="15.01\n20см 70мк 2кг+3кг\n8кг"
            val first=db.migrate(context,raw,false,opts)
            val missing=opts.copy(year=null,confirmedMass=first.massReadings)
            val trial=db.migrate(context,raw,false,missing)
            check(trial.massChoices.isEmpty() && archivedMassTotals(trial.archive).isEmpty())
            val fixes=missing.copy(edits=mapOf(1 to "15.01.2025",3 to "1,5кг"))
            val pending=db.migrate(context,raw,false,fixes)
            check(pending.massChoices==setOf(2,3) && pending.archive.none {it.type==MASS_ARCHIVE})
            val updated=db.migrate(context,raw,false,fixes.copy(confirmedMass=pending.massReadings))
            check(updated.archive.last().raw=="8кг")
            check(archivedMassTotals(updated.archive).single()=="2025-01 · 3 экз. · 6,5 кг · выпуск неизвестен")
            val ignored=db.migrate(context,raw,false,opts.copy(ignored=setOf(2),confirmedMass=first.massReadings))
            check(ignored.archive.none {it.type==MASS_ARCHIVE})
            for(invalid in listOf("-2кг","2кг+0кг","1кг+5","3кг+","2кг ост.1кг","1кг(30шт.30см)"))
                check(archiveWeights(invalid).isEmpty())
            val form=MigrationForm()
            form.year="77"
            check(runCatching {form.options()}.exceptionOrNull() is ImportIssue)
            form.year="2026"
            form.result=first
            form.confirmMass(first,2)
            check(form.confirmedMass.keys==setOf(2))
            form.approved=true
            form.retry=true
            check(!form.readyToApply())
            form.reset()
            check(form.confirmedMass.isEmpty() && form.staleMass.isEmpty() && !form.retry)
        } finally {db.close()}
    }

    @Test fun financeArchiveChecklistSurvivesExcelWithoutPostingExtraRows()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        val restored=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val raw=sample.replace("Поездки","Дом")
                .replace("\"id\":\"a\"","\"id\":\"a\",\"name\":\""+"Х".repeat(257)+"\",\"customTag\":\"A\"")
                .replace("\"id\":\"d\"","\"id\":\"d\",\"description\":\"Только на входящей стороне\"")
                .dropLast(1)+""","plans":[{"id":91,"title":"Проверить бюджет"}]}"""
            val trial=db.migrate(context,raw,true,opts)
            fun signature(rows:List<SourceRow>)=financeChecks(rows).associate {group->
                group.check to group.items.entries.associate {it.key.line to it.value}
            }
            val first=signature(trial.archive)
            check(first.getValue(PmCheck.LABEL).size==1)
            check(first.getValue(PmCheck.TEXT).size==2)
            check("customTag" in first.getValue(PmCheck.EXTRA).values.single())
            check(first.getValue(PmCheck.ARCHIVE).size==1 && first.getValue(PmCheck.LOAN).size==1)
            check(db.journal().wallets().isEmpty())
            db.replace(trial.trial)
            val original=db.exportAll()
            check(db.journal().ledger().live.size==3)
            restored.replace(restored.inspect(Exchange.read(Exchange.write(original))))
            val archived=restored.sourceDao().rows()
            check(signature(archived)==first)
            check(signature(archived+SourceRow("note-test",1,"",REVIEW,"Плёнка","text"))==first)
            check(restored.migrate(context,raw,true,opts).trial.same)
            check(restored.journal().ledger().live.size==3)
            check(db.exportAll().sheets==original.sheets)
        } finally {db.close();restored.close()}
    }

    @Test fun financeChecksSeparateManualReviewFromInactiveHistory()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            suspend fun types(raw:String)=financeChecks(db.migrate(context,raw,true,opts).archive).map {it.check}
            check(PmCheck.MONEY in types(sample.replaceFirst("125.5","125.501")))
            check(PmCheck.STATUS in types(sample.replaceFirst("\"available\":1,","")))
            check(PmCheck.CATEGORY in types(sample.replaceFirst("\"categoryId\":2","\"categoryId\":9")))
            check(PmCheck.LATER in types(sample.replaceFirst("1704067200000","1893456000000")))
            val inactive=types(sample.replaceFirst("\"available\":1","\"available\":0"))
            check(PmCheck.STATUS !in inactive && PmCheck.ARCHIVE !in inactive)
            val currency=sample.replace("\"balance\":\"0.0\"","\"balance\":\"10.0\"")
            check(PmCheck.BASIS in types(currency))
            check(financeChecks(listOf(SourceRow("pm-sample",1,"",REVIEW,"broken","transactions"))).single().check==PmCheck.UNKNOWN)
            check(db.journal().wallets().isEmpty())
        } finally {db.close()}
    }

    @Test fun pmDayCutoffKeepsBothSidesOfMidnightAndOpposingMovements()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val archive=db.migrate(context,sample,true,opts).archive
            val day=java.time.LocalDate.parse("2024-01-01")
            val moscow=java.time.ZoneId.of(opts.zone)
            val midnight=day.plusDays(1).atStartOfDay(moscow).toInstant().toEpochMilli()
            val shift=sample.replaceFirst("1704067200000",midnight.toString())
            val report=compareFinanceSource(archive,shift)
            check(report.wallets.first().endsWith("движений 0,00 руб."))
            val changed=report.cutoff.onDay(day,moscow).first()
            check(changed.delta?.pmMoney()=="125,50")
            check(changed.old?.closing?.pmMoney()=="1449,00" && changed.new?.closing?.pmMoney()=="1574,50")
            check(changed.new?.later==1 && changed.new?.flow?.count==2)
            check("Операция ID a" in changed.details.single() && "нет в срезе" in changed.details.single())
            val utc=report.cutoff.onDay(day,java.time.ZoneOffset.UTC).first()
            check(utc.delta?.pmMoney()=="0,00" && utc.different && utc.new?.later==0)
            val lastInstant=compareFinanceSource(archive,sample.replaceFirst("1704067200000",(midnight-1).toString()))
                .cutoff.onDay(day,moscow).first()
            check(lastInstant.new?.later==0 && lastInstant.new?.closing==changed.old?.closing)
            val offset=sample.replaceFirst("125.5","130.50").replaceFirst("125.5","120.50")
            val opposite=compareFinanceSource(archive,offset).cutoff.onDay(day,moscow).first()
            check(opposite.delta?.pmMoney()=="0,00" && opposite.different && opposite.details.size==2)
            val same=compareFinanceSource(archive,sample.replace("125.5","125.50")).cutoff.onDay(day,moscow)
            check(same.none {it.different} && same.last().new?.closing?.pmMoney()=="110,00")
            val opening=compareFinanceSource(archive,sample.replace("10000.0","9999.50")).cutoff.onDay(day.minusDays(1),moscow).first()
            check(opening.delta?.pmMoney()=="-0,50" && opening.different && opening.details.isEmpty())
            check(db.journal().wallets().isEmpty())
        } finally {db.close()}
    }

    @Test fun pmDayCutoffSeparatesAccountChangesFromMissingOrDisputedData()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val archive=db.migrate(context,sample,true,opts).archive
            fun review(raw:String)=compareFinanceSource(archive,raw).cutoff.onDay(
                java.time.LocalDate.parse("2024-01-02"),java.time.ZoneId.of(opts.zone))
            val changed=review(sample.replaceFirst("\"accountId\":11","\"accountId\":12"))
            check(changed.map {it.delta?.pmMoney()}==listOf("125,50","-125,50"))
            check(changed.all {"Операция ID a" in it.details.single()})
            val badDate=review(sample.replaceFirst("1704067200000","нет"))
            check(badDate.first().delta==null && "дата" in badDate.first().problem)
            check(!badDate.last().different)
            val broken=sample.substringBefore("\"transfers\"")+"\"transfers\":[]}"
            check(review(broken).all {it.delta==null && "перевода" in it.problem})
            check(review(sample.replaceFirst("125.5","125.501")).first().delta==null)
            check(review(sample.replaceFirst("\"available\":1","\"available\":2")).first().delta==null)
            check(review(sample.replace("USD","EUR")).first().delta==null)
            val inactive=review(sample.replaceFirst("\"available\":1","\"available\":0"))
            check(inactive.first().delta?.pmMoney()=="125,50")
            check(db.journal().wallets().isEmpty())
        } finally {db.close()}
    }

    @Test fun sourceComparisonIsIndependentOfLaterFinStockOperations()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val moved=db.migrate(context,sample,true,opts)
            db.replace(moved.trial)
            val added=Draft(kind=0,wallet="pm-11",amount="10",categoryId="pm-2",day=opts.day)
            db.journal().commit(added)
            val current=db.exportAll()
            val archive=db.sourceDao().rows()
            val identical=compareFinanceSource(archive,sample)
            check(identical.matched==12 && identical.added.isEmpty() && identical.missing.isEmpty())
            check(identical.changed.isEmpty() && identical.orderChanged.isEmpty())
            val updated=sample.replaceFirst("125.5","150.00").replace("\"id\":\"b\"","\"id\":\"bb\"")
                .replace("8300.0","8400.0").replace("100.0\"","110.0\"")
            val diff=compareFinanceSource(archive,updated)
            check(diff.added.single().contains("ID bb ·") && diff.missing.single().contains("ID b ·"))
            check(diff.changed.size==3 && diff.changed.any {"125.5 → 150.00" in it})
            check(diff.wallets.first().endsWith("движений -124,50 руб."))
            check(diff.wallets.last().endsWith("движений 10,00 USD"))
            val inactive=compareFinanceSource(archive,sample.replaceFirst("\"available\":1","\"available\":0"))
            check(inactive.wallets.first().endsWith("движений 125,50 руб."))
            check(inactive.changed.single().contains("available · 1 → 0"))
            val other=compareFinanceSource(archive,sample.replaceFirst("\"accountId\":11","\"accountId\":12"))
            check(other.wallets.first().endsWith("движений 125,50 руб."))
            check(other.wallets.last().endsWith("движений -125,50 USD"))
            check(db.exportAll().sheets==current.sheets)
        } finally {db.close()}
    }

    @Test fun compareOnlyKnownIdentitiesAndKeepAmbiguousAmountsUnknown()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val raw=sample.dropLast(1)+""","tags":[{"name":"повтор"},{"name":"повтор"}]}"""
            val archive=db.migrate(context,raw,true,opts).archive
            val diff=compareFinanceSource(archive,sample.dropLast(1)+""","tags":[{"name":"повтор"}]}""")
            check(diff.matched==13 && "без ID" in diff.missing.single())
            val switched=raw.replace("\"id\":\"a\"","\"id\":\"swap\"")
                .replace("\"id\":\"b\"","\"id\":\"a\"").replace("\"id\":\"swap\"","\"id\":\"b\"")
            val order=compareFinanceSource(archive,switched)
            check(order.matched==14 && order.changed.isEmpty() && order.orderChanged==setOf("transactions"))
            val currency=compareFinanceSource(archive,raw.replace("USD","EUR"))
            check("проверьте валюту" in currency.wallets.last())
            val precise=compareFinanceSource(archive,raw.replaceFirst("125.5","125.501"))
            check(precise.wallets.first().endsWith("движений нужно сверить"))
            check(runCatching {compareFinanceSource(emptyList(),raw)}.exceptionOrNull() is ImportIssue)
            check(runCatching {compareFinanceSource(archive,raw.replace("\"id\":\"a\"","\"id\":\"b\""))}.isFailure)
            check(db.journal().wallets().isEmpty())
        } finally {db.close()}
    }

    @Test fun checkBothTransferLegsAndReusedLinksWithoutChangingTheProfile()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val moved=db.migrate(context,sample,true,opts)
            db.replace(moved.trial)
            val initial=db.exportAll()
            val archive=db.sourceDao().rows()
            fun compare(raw:String)=compareFinanceSource(archive,raw)
            val good=compare(sample)
            check(good.originalTransfers==good.selectedTransfers)
            check(good.originalTransfers.active==1 && good.originalTransfers.problems.isEmpty())
            val detail=good.originalTransfers.entries.single()
            check("8300.0 RUB" in detail && "100.0 USD" in detail && "ID c" in detail && "ID d" in detail)
            val noLinks=sample.substringBefore("\"transfers\"")+"\"transfers\":[]}"
            val unlinked=compare(noLinks)
            check(unlinked.selectedTransfers.problems.size==2 && unlinked.originalTransfers.problems.isEmpty())
            check(unlinked.selectedTransfers.entries.isEmpty())
            check(unlinked.wallets.all {it.endsWith("движений нужно сверить")})
            val row=sample.substringAfter("\"transfers\":[").substringBeforeLast("]")
            val duplicate=compare(sample.dropLast(2)+","+row.replace("\"p\"","\"pp\"")+"]}")
            check(duplicate.selectedTransfers.problems.size==2)
            check(duplicate.selectedTransfers.problems.all {"использована повторно" in it})
            check(duplicate.selectedTransfers.active==0)
            val broken=compare(sample.replace("From\":\"c","From\":\"missing"))
            check(broken.selectedTransfers.problems.any {"Не найдено списание" in it})
            check(broken.selectedTransfers.uncertain==setOf("11","12"))
            val same=compare(sample.replace("\"currencyId\":2","\"currencyId\":1"))
            check("одной валюте" in same.selectedTransfers.problems.single())
            val missing=compare(sample.replace("100.0\"","100.001\""))
            check("точность" in missing.selectedTransfers.problems.single())
            val mismatch=compare(sample.replace("\"d\",\"available\":1","\"d\",\"available\":0"))
            check("Статусы" in mismatch.selectedTransfers.problems.single())
            val inactive=compare(sample.replace("\"available\":1","\"available\":0"))
            check(inactive.selectedTransfers.inactive==1 && inactive.selectedTransfers.active==0)
            check(inactive.selectedTransfers.problems.isEmpty())
            check(db.exportAll().sheets==initial.sheets)
        } finally {db.close()}
    }

    @Test fun distinguishTransferWarningsInEitherSnapshotFromIdenticalAmounts()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val unknown=sample.replace("\"p\",\"available\":1","\"p\"")
                .replace("\"c\",\"available\":1","\"c\"").replace("\"d\",\"available\":1","\"d\"")
            val archive=db.migrate(context,unknown,true,opts).archive
            val updated=compareFinanceSource(archive,sample)
            check("статус" in updated.originalTransfers.problems.single())
            check(updated.selectedTransfers.problems.isEmpty() && updated.selectedTransfers.active==1)
            check(updated.wallets.all {it.endsWith("нужно сверить")})
            val known=db.migrate(context,sample,true,opts).archive
            fun audit(raw:String)=compareFinanceSource(known,raw).selectedTransfers
            val tied=sample.dropLast(1)+""","arrear_transaction_relations":[{"transactionId":"c","arrearId":"loan"}]}"""
            check("займом" in audit(tied).problems.single())
            val wrongDay=sample.replace("1704067200000\",\"accountId\":12","1704153600000\",\"accountId\":12")
            check("время" in audit(wrongDay).problems.single())
            val change=sample.replace("100.0\"","8300.0\"").replace("\"currencyId\":2","\"currencyId\":1")
            check(audit(change).active==1)
            val missing=sample.replaceFirst("\"accountId\":12","\"accountId\":77")
            // Missing accounts unrelated to transfers still block reconciliation.
            check(runCatching {audit(sample.replaceFirst("\"accountId\":11","\"accountId\":77"))}.isFailure)
            check("Не найден счёт" in audit(missing).problems.single())
            check(db.journal().wallets().isEmpty())
        } finally {db.close()}
    }

    @Test fun oneFileTransferReviewUsesOnlyConfirmedPairsAndKeepsCurrenciesSeparate()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val good=reviewFinanceTransfers("\uFEFF"+sample)
            check(good.active==1 && good.inactive==0 && good.problems.isEmpty())
            check(good.accounts.size==2)
            check(good.accounts.first()=="Дом · ID 11 · RUB\nПоступило 0,00 · списано 8300,00 · разница -8300,00 · операций 1")
            check(good.accounts.last()=="Поездки · ID 12 · USD\nПоступило 100,00 · списано 0,00 · разница 100,00 · операций 1")
            val reverse=""",{"id":"x","available":1,"source":1,"type":2,"sum":"2.30","date":"1704067200000","accountId":12},
                {"id":"y","available":1,"source":1,"type":1,"sum":"190.91","date":"1704067200000","accountId":11}"""
            val extra=""",{"id":"q","available":1,"transactionIdFrom":"x","transactionIdTo":"y"}"""
            val body=sample.substringBefore("\"transfers\"").trimEnd().removeSuffix("],")
            val both=body+reverse+"],\"transfers\":"+sample.substringAfter("\"transfers\":").dropLast(2)+extra+"]}"
            val two=reviewFinanceTransfers(both)
            check(two.active==2 && two.problems.isEmpty())
            check("разница -8109,09 · операций 2" in two.accounts.first())
            check("разница 97,70 · операций 2" in two.accounts.last())
            val inactive=reviewFinanceTransfers(both.replace(reverse,reverse.replace("\"available\":1","\"available\":0"))
                .replace(extra,extra.replace("\"available\":1","\"available\":0")))
            check(inactive.active==1 && inactive.inactive==1 && inactive.accounts==good.accounts)
            val broken=reviewFinanceTransfers(both.replace("190.91","190.911"))
            check(broken.active==1 && broken.problems.size==1 && "ID p · активный" in broken.entries.single())
            check(broken.accounts.all {"есть спорные строки" in it && "операций 1" in it})
            check(db.exportAll().sheets==before.sheets)
        } finally {db.close()}
    }

    @Test fun fileAuditRejectsBadFormatAndDoesNotGuessLostTransferIdentities() {
        val noPair=sample.substringBefore("\"transfers\"")+"\"transfers\":[]}"
        val orphan=reviewFinanceTransfers(noPair)
        check(orphan.accounts.isEmpty() && orphan.entries.isEmpty() && orphan.problems.size==2)
        val unknown=reviewFinanceTransfers(sample.replace("USD","???"))
        check("коды валют" in unknown.problems.single() && unknown.accounts.isEmpty())
        val noId=reviewFinanceTransfers(sample.replace("\"id\":\"p\",",""))
        check("Не указан ID" in noId.problems.single())
        val self=reviewFinanceTransfers(sample.replaceFirst("\"accountId\":12","\"accountId\":11"))
        check("Один и тот же счёт" in self.problems.single())
        check(runCatching {reviewFinanceTransfers(sample.replace("\"version\":2","\"version\":3"))}.exceptionOrNull() is ImportIssue)
        check(runCatching {reviewFinanceTransfers(sample.replace("\"id\":\"d\"","\"id\":\"c\""))}.exceptionOrNull() is ImportIssue)
    }

    @Test fun auditLargeTransferFileWithLinksInReverseOrderAndEqualAmounts() {
        val n=9000
        val movements=(1..n).joinToString(",") {i->
            """{"id":"a$i","available":1,"source":1,"type":2,"sum":"0.83","date":"1704067200000","accountId":11},
               {"id":"b$i","available":1,"source":1,"type":1,"sum":"0.01","date":"1704067200000","accountId":12}"""
        }
        val pairs=(n downTo 1).joinToString(",") {i->
            """{"id":"p$i","available":1,"transactionIdFrom":"a$i","transactionIdTo":"b$i"}"""
        }
        val data=sample.substringBefore("\"transactions\":")+""""transactions":[$movements],"transfers":[$pairs]}"""
        val checked=reviewFinanceTransfers(data)
        check(checked.active==n && checked.entries.size==n && checked.problems.isEmpty())
        check("ID p9000 ·" in checked.entries.first() && "ID p1 ·" in checked.entries.last())
        check("разница -7470,00 · операций 9000" in checked.accounts.first())
        check("разница 90,00 · операций 9000" in checked.accounts.last())
    }

    @Test fun compareRollsByMultiplicityNotOnlySamePriceCountAndTotal()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val raw="ПНД Белая\n14см45мк 280р/кг 3,4кг;3,4кг;4,6кг\n14см45мк 280р/кг 6кг"
            val proposal=db.migrate(context,raw,false,opts)
            val first=proposal.counts.getValue(2)
            check(first.summary()=="3 рул. · 11,4 кг")
            check(first.rolls && first.title.contains("ПНД Белая"))
            check(proposal.counts.getValue(3).amounts==listOf("6"))
            check(first.difference("4.60; 3,4000; 3,4;")==null)
            val mismatch=requireNotNull(first.difference("3,4;4;4"))
            check("4 кг × 2" in mismatch && "3,4 кг × 1" in mismatch && "4,6 кг × 1" in mismatch)
            check("3,4 кг × 2" in requireNotNull(first.difference("0")))
            for(bad in listOf("3,4;;3,4;4,6","-3,4;3,4;4,6","3,40001;3,4;4,6","3 кг","3,4;0;4,6"))
                check(first.difference(bad)?.contains("Проверьте веса")==true)
            val form=MigrationForm()
            form.result=proposal
            form.approved=true
            form.countLine(2,first,"3,4;4;4")
            check(!form.approved && form.hasDifferences())
            form.approved=true
            check(!form.readyToApply())
            form.countLine(2,first,"4,6;3,4;3,4")
            check(!form.readyToApply() && !form.hasDifferences())
            form.approved=true
            check(form.readyToApply())
            check(db.exportAll()==before)
            db.replace(proposal.trial)
            check(db.migrate(context,raw,false,opts).counts.isEmpty())
            val items=db.stockDao().items()
            check(items.map {it.initial}.sorted()==listOf("3,4","3,4","4,6","6"))
            check(items.all {it.cost==null} && db.journal().ledger().live.isEmpty())
        } finally {db.close()}
    }

    @Test fun blockOutdatedCountsOnEditedHeadingOrExcludedWrappedBatch()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПВД Белая\n13см45мк 300р/кг 5кг\nПакет\nПВД 16см*37см 70мк-145\nшт.3.74р."
            val before=db.exportAll()
            val trial=db.migrate(context,raw,false,opts)
            val bags=trial.counts.getValue(4)
            check(!bags.rolls && bags.summary()=="145 шт")
            check(bags.difference("145")==null && bags.difference("0")=="Факт минус перенос · -145 шт")
            check(bags.difference("145,5")=="Введите целое число пакетов")
            val form=MigrationForm()
            form.result=trial
            form.countLine(2,trial.counts.getValue(2),"5")
            form.countLine(4,bags,"145")
            check(!form.hasDifferences())
            form.result=db.migrate(context,raw,false,opts.copy(edits=mapOf(1 to "ПНД Белая"),ignored=setOf(5)))
            check(form.countProblems().keys==setOf(2,4))
            form.approved=true
            check(!form.readyToApply())
            form.clearCount(4)
            check(!form.approved && form.countProblems().keys==setOf(2))
            form.reset()
            check(form.counts.isEmpty() && !form.hasDifferences())
            check(db.exportAll()==before)
        } finally {db.close()}
    }

    @Test fun filmPropertiesSurvivePreviewCorrectionAndRepeat()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val raw="""ПНД ПОЛУПРОЗРАЧНАЯ вторичка полурукав
14см45мк 300р/кг 4кг;4кг
ПВД Непрозрачный белый рукав 14см45мк 300р/кг 5кг
ПВД полотно первичное зелёное прозрачное 14см45мк 300р/кг 6кг
ПВД прозрачная / непрозрачная
14см45мк 300р/кг 7кг"""
            val trial=db.migrate(context,raw,false,opts)
            check(trial.counts.keys==setOf(2,3,4))
            val disputed=trial.archive.single {it.line==6}
            check(disputed.type==REVIEW && "Непрозрачная" in disputed.note)
            val edit=opts.copy(edits=mapOf(5 to "ПВД не прозрачная"))
            val accepted=db.migrate(context,raw,false,edit)
            check(accepted.counts.keys==setOf(2,3,4,6))
            check(accepted.archive.single {it.line==5}.raw==raw.lines()[4])
            check(db.exportAll()==before)
            db.replace(accepted.trial)
            val catalog=db.catalogDao().catalog()
            check(catalog.variants.size==4)
            fun fields(prefix:String)=catalog.values.getValue(catalog.variants.single {it.name.startsWith(prefix)}.id)
            val half=fields("ПНД")
            check(half["clarity"]=="Полупрозрачная" && half["shape"]=="Полурукав" && half["grade"]=="Вторичное")
            val white=fields("ПВД Непрозрачный")
            check(white["clarity"]=="Непрозрачная" && white["shape"]=="Рукав" && white["colour"]=="Белая")
            val green=fields("ПВД полотно")
            check(green["colour"]=="Зелёная" && green["grade"]=="Первичное" && green["shape"]=="Полотно")
            check(green["clarity"]=="Прозрачная" && fields("ПВД не ")["clarity"]=="Непрозрачная")
            check(db.stockDao().items().size==5 && db.journal().ledger().live.isEmpty())
            check(db.migrate(context,raw,false,edit).counts.isEmpty())
        } finally {db.close()}
    }

    @Test fun incompatibleFilmLabelsNeverCreateStock() {
        for(label in listOf("первичка вторичка","белая и зеленая","полурукав/рукав","полу-прозрачная непрозрачная")) {
            val line=notebook("ПВД $label 14см45мк 300р/кг 4кг",2026).single()
            check(line.type==REVIEW && line.rolls.isEmpty() && "Уточните характеристику" in line.issue)
        }
        check(filmLabel("ПНД полурукав Полу рукав").fields==mapOf("shape" to "Полурукав"))
        check(filmLabel("ПНД Белгород").fields.isEmpty())
    }

    @Test fun mixedFilmHeadingRequiresExplicitMaterialBeforeCounting()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="Пвд / ПНД\n12см70мк 315р/кг 4кг;4кг"
            val review=db.migrate(context,raw,false,opts)
            check(review.counts.isEmpty() && review.trial.next.table("StockItem").rows.isEmpty())
            check(review.archive.single {it.line==2}.type==REVIEW)
            val chosen=db.migrate(context,raw,false,opts.copy(edits=mapOf(1 to "ПВД")))
            check(chosen.counts.getValue(2).amounts==listOf("4","4"))
            check(chosen.archive.single {it.line==1}.raw=="Пвд / ПНД")
            check(db.stockDao().items().isEmpty())
        } finally {db.close()}
    }

    @Test fun stockNavigationWrapsAndSkipsCheckedAndExcludedRows() {
        val lines=listOf(2,3,5,8)
        val entered=setOf(2,3,8,11)
        check(nextCountLine(lines,3) {it !in entered}==2)
        check(nextCountLine(lines,0) {it==2}==0)
        check(nextCountLine(lines,2) {it==11}==null)
        check(nextCountLine(lines,0) {it in entered}==1)
        check(nextCountLine(listOf(12),0) {it==12}==0)
        check(nextCountLine(listOf(12),0) {false}==null)
    }

    @Test fun fullComparisonIsOptionalAndBindsControlsToTheStatement()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val trial=db.migrate(context,sample,true,opts)
            val form=MigrationForm().apply {result=trial}
            form.compareBalance("11","1449")
            form.approved=true
            check(form.readyToApply())
            form.requireAll(true)
            check(!form.approved && form.coverage()==MigrationForm.Coverage(2,1,1,0))
            form.approved=true
            check(!form.readyToApply())
            form.compareBalance("12","100")
            form.approved=true
            check(form.readyToApply())
            form.result=trial.copy(statements=trial.statements.map {if(it.id=="12") it.copy(currency="EUR") else it})
            check(form.staleAccounts()==setOf("12") && !form.readyToApply())
            form.result=trial.copy(statements=trial.statements.filterNot {it.id=="12"})
            form.requireAll(false)
            check(form.hasDifferences() && !form.canApprove())
            form.compareBalance("12","")
            check(form.canApprove())
            form.result=trial.copy(cutoff="2000-01-01")
            check(form.staleAccounts()==setOf("11"))
            form.reset()
            check(!form.strict && !form.canApprove() && form.staleAccounts().isEmpty())
        } finally {db.close()}
    }

    @Test fun rehearseFinanceThenRollsAndReturnWithoutTouchingLiveTables()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val original=db.exportAll()
            val money=db.migrate(context,sample,true,opts)
            val first=db.checkMigration(context,money,sample,true,opts)
            check(first.before==original.size() && first.after==money.trial.next.size())
            check(first.tables==original.sheets.size && first.archived==money.archive.size)
            check(db.exportAll().sheets==original.sheets)
            db.replace(money.trial)
            val before=db.exportAll()
            val raw="ПНД / ПВД\n11см45мк 305р/кг 4кг;4кг\n18см60мк 300р/кг 3кг"
            val choices=opts.copy(edits=mapOf(1 to "ПНД"),ignored=setOf(3))
            val stock=db.migrate(context,raw,false,choices)
            check(stock.counts.getValue(2).amounts==listOf("4","4"))
            val second=db.checkMigration(context,stock,raw,false,choices)
            check(second.before==first.after && second.after>second.before)
            check("Повтор и возврат проверены" in second.summary())
            check("восстановлена в пустой базе" in second.summary())
            check("ПНД" !in second.summary() && "Поездки" !in second.summary())
            check(db.exportAll().sheets==before.sheets)
            check(db.journal().ledger().balances==mapOf("pm-11" to 144900L,"pm-12" to 10000L))
            check(db.stockDao().items().isEmpty())
            db.replace(stock.trial)
            check(db.stockDao().items().size==2)
            check(db.migrate(context,raw,false,opts).trial.same)
        } finally {db.close()}
    }

    @Test fun rehearseRejectsDifferentSourceAndMismatchingControlTotals()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val before=db.exportAll()
            val migration=db.migrate(context,sample,true,opts)
            val other=sample.replace("125.5","125.6")
            check(runCatching {db.checkMigration(context,migration,other,true,opts)}.exceptionOrNull() is ImportIssue)
            val inconsistent=migration.copy(totals=migration.totals.dropLast(1))
            check(runCatching {db.checkMigration(context,inconsistent,sample,true,opts)}.exceptionOrNull() is ImportIssue)
            check(db.exportAll().sheets==before.sheets)
        } finally {db.close()}
    }

    @Test fun rehearsalNeverRestoresOverNewLiveEntries()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val migration=db.migrate(context,sample,true,opts)
            db.journal().setup(Profile(),legacyWallets[0])
            val changed=db.exportAll()
            val error=runCatching {db.checkMigration(context,migration,sample,true,opts)}.exceptionOrNull()
            check(error is ImportIssue && "Журнал изменился" in error.detail)
            check(db.exportAll().sheets==changed.sheets && db.sourceDao().rows().isEmpty())
        } finally {db.close()}
    }

    @Test fun replayChecksUnpostedValuesAndOriginalFinanceRevisions()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val initial=db.migrate(context,sample,true,opts)
            db.replace(initial.trial)
            val dao=db.journal()
            val a=dao.ledger().live.single {it.revision.document=="pm-t-a"}
            check(dao.commit(a.edit().copy(amount="129",note="Уточнение")))
            val b=dao.ledger().live.single {it.revision.document=="pm-t-b"}
            check(dao.commit(b.edit(),true))
            val original=db.exportAll()
            check(db.migrate(context,sample,true,opts).trial.same)
            check(db.inspect(Exchange.read(Exchange.write(original))).same)
            suspend fun reject(table:String,column:String,old:String,value:String) {
                val altered=original.copy(sheets=original.sheets.map {t->
                    if(t.name!=table) t else t.copy(rows=t.rows.map {row->
                        val i=t.columns.indexOf(column)
                        if(row[i]!=old) row else row.toMutableList().apply {set(i,value)}
                    })
                })
                check(altered!=original)
                val issue=runCatching {db.inspect(altered)}.exceptionOrNull()
                check(issue is ImportIssue && "SourceRow" in issue.detail)
                check(db.exportAll().sheets==original.sheets)
            }
            reject("Movement","amount","-12550","-12549")
            reject("Movement","amount","10000","10001")
            reject("Wallet","opening","1000000","1000001")
            val archive=initial.archive
            val gap=archive.filterNot {it.line==3}
            check(runCatching {verifyReplaySource(sample,true,gap)}.exceptionOrNull() is ImportIssue)
            val edited=archive.map {if(it.line==11) it.copy(raw=it.raw.replace("10.0","10.1")) else it}
            check(edited!=archive)
            check(runCatching {verifyReplaySource(sample,true,edited)}.exceptionOrNull() is ImportIssue)
            check(db.exportAll().sheets==original.sheets)
        } finally {db.close()}
    }

    @Test fun restoreChecksEveryNotebookRollAndReplayKeepsCorrections()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПНД / ПВД\n\n14см45мк 280р/кг 4кг(200м);4кг(200м)\n18см60мк 300р/кг 3кг"
            val trial=db.migrate(context,raw,false,opts.copy(edits=mapOf(1 to "ПНД"),ignored=setOf(4)))
            db.replace(trial.trial)
            val items=db.stockDao().items()
            check(items.size==2)
            db.completeOpeningCost(items.first().id,40000L,"Восстановлена стоимость")
            val before=db.exportAll()
            check(db.migrate(context,raw,false,opts).trial.same)
            check(db.inspect(Exchange.read(Exchange.write(before))).same)
            val source=trial.archive
            check(runCatching {verifyReplaySource(raw,false,source.dropLast(1))}.exceptionOrNull() is ImportIssue)
            check(runCatching {verifyReplaySource(raw.replace("ПНД","ПВД"),false,source)}.exceptionOrNull() is ImportIssue)
            val lost=items.last().id
            suspend fun reject(transform:(TableData)->TableData) {
                val changed=before.copy(sheets=before.sheets.map(transform))
                check(changed!=before)
                val issue=runCatching {db.inspect(changed)}.exceptionOrNull()
                check(issue is ImportIssue && "SourceRow" in issue.detail) {issue.toString()}
                check(db.exportAll().sheets==before.sheets)
            }
            reject {t->when(t.name) {
                "StockItem" -> t.copy(rows=t.rows.filterNot {it[t.columns.indexOf("id")]==lost})
                "StockMove" -> t.copy(rows=t.rows.filterNot {it[t.columns.indexOf("item")]==lost})
                else -> t
            }}
            reject {t->if(t.name!="SourceRow") t else t.copy(rows=t.rows.filterNot {it[t.columns.indexOf("line")]=="3"})}
            reject {t->if(t.name!="StockItem") t else t.copy(rows=t.rows.map {row->
                row.toMutableList().apply {set(t.columns.indexOf("measured"),"201")}
            })}
        } finally {db.close()}
    }

    @Test fun archivedPlansLimitsPatternsAndPhotosAreCountedWithoutCreatingPayments()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        val db=fresh()
        val target=fresh()
        val raw=sample.dropLast(1)+""",
            "plan_operations":[{"id":31,"sum":"125.5","accountId":11,"name":"Связь","available":1},
                               {"id":32,"sum":"125.5","accountId":11,"name":"Связь","available":0}],
            "limits":[{"id":60}],"limit_parameters":[{"id":61},{"id":62}],
            "patterns":[{"id":71,"name":"Доход"}],
            "transaction_photos":[{"id":81,"transactionId":"a"}],
            "other_section":[{"id":91}]}"""
        try {
            val trial=db.migrate(context,raw,true,opts)
            fun verify(rows:List<SourceRow>) {
                val expected=mapOf(PmCheck.PLAN to 2,PmCheck.LIMIT to 3,PmCheck.TEMPLATE to 1,PmCheck.PHOTO to 1)
                check(archivedSettings(rows)==expected)
                val groups=financeChecks(rows).associate {it.check to it.items}
                for((type,n) in expected) check(groups.getValue(type).size==n)
                check(groups.getValue(PmCheck.PLAN).values.toSet()==setOf("План · ID 31 · Связь","План · ID 32 · Связь"))
                check(groups.getValue(PmCheck.LIMIT).values.count {it.startsWith("Параметры лимита")}==2)
                check(groups.getValue(PmCheck.ARCHIVE).size==1)
                check(filterSources(groups.getValue(PmCheck.PLAN).keys.toList(),"Все","Связь").size==2)
            }
            verify(trial.archive)
            check(db.journal().wallets().isEmpty())
            db.replace(trial.trial)
            val snapshot=db.exportAll()
            target.replace(target.inspect(Exchange.read(Exchange.write(snapshot))))
            for(source in listOf(db,target)) {
                verify(source.sourceDao().rows())
                val again=source.migrate(context,raw,true,opts)
                check(again.trial.same)
                verify(again.archive)
                val book=source.journal().ledger()
                check(book.live.size==3 && book.balances==mapOf("pm-11" to 144900L,"pm-12" to 10000L))
                check(book.plans==Plans())
            }
        } finally {target.close();db.close()}
    }

    @Test fun emptyFinanceProfileCannotReplaceAccounts()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        val raw="""{"version":2,"accounts":[],"currencies":[],"categories":[],"transactions":[],"transfers":[]}"""
        try {
            val before=db.exportAll()
            val error=runCatching {db.migrate(context,raw,true,opts)}.exceptionOrNull()
            check(error is ImportIssue && error.message=="Не найден активный кошелёк")
            check(db.exportAll().sheets==before.sheets && db.sourceDao().rows().isEmpty())
            val trial=db.migrate(context,sample,true,opts)
            check(trial.statements.size==2)
        } finally {db.close()}
    }

    @Test fun restoreDetectsChangedCurrencyCategoryAndFirstRevisionText()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val raw=sample.replace("\"id\":\"a\"","\"id\":\"a\",\"name\":\"  Обед  \",\"description\":\"  Заказ  \"")
            db.replace(db.migrate(context,raw,true,opts).trial)
            val original=db.exportAll()
            check(db.inspect(Exchange.read(Exchange.write(original))).same)
            suspend fun reject(table:String,column:String,old:String,value:String) {
                val altered=original.copy(sheets=original.sheets.map {t->
                    if(t.name!=table) t else t.copy(rows=t.rows.map {row->
                        val i=t.columns.indexOf(column)
                        val key=if(table=="Wallet") "id" else "document"
                        val match=if(table=="Wallet") "pm-12" else "pm-t-a"
                        if(row[t.columns.indexOf(key)]!=match) row else row.toMutableList().apply {
                            check(get(i)==old)
                            set(i,value)
                        }
                    })
                })
                check(altered!=original)
                val issue=runCatching {db.inspect(altered)}.exceptionOrNull()
                check(issue is ImportIssue && "SourceRow" in issue.detail) {issue.toString()}
                check(db.exportAll().sheets==original.sheets)
            }
            reject("Wallet","currency","USD","EUR")
            reject("Revision","categoryId","pm-2","pm-1")
            reject("Revision","title","Обед","Иное")
            reject("Revision","note","Заказ","Иное")
            reject("Revision","business","0","1")
        } finally {db.close()}
    }

    @Test fun restorePreservesSelectedCurrencyRenamesAndLaterCategoryChanges()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        val db=fresh()
        val target=fresh()
        try {
            val selected=opts.copy(currencies=mapOf("2" to "EUR"))
            db.replace(db.migrate(context,sample,true,selected).trial)
            val dao=db.journal()
            dao.changeWallet("pm-12","Переименован",false)
            dao.saveCategory(dao.categories().single {it.id=="pm-2"}.copy(name="Новое имя"))
            val a=dao.ledger().live.single {it.revision.document=="pm-t-a"}
            check(dao.commit(a.edit().copy(categoryId="pm-1",title="Позже",note="Исправлено",business=true)))
            val snapshot=db.exportAll()
            target.replace(target.inspect(Exchange.read(Exchange.write(snapshot))))
            val book=target.journal().ledger()
            val w=book.wallets.single {it.id=="pm-12"}
            check(w.name=="Переименован" && w.currency=="EUR")
            check(book.categories.single {it.id=="pm-2"}.name=="Новое имя")
            val now=book.live.single {it.revision.document=="pm-t-a"}.revision
            check(now.categoryId=="pm-1" && now.business && now.title=="Позже" && now.note=="Исправлено")
            check(target.migrate(context,sample,true,selected).trial.same)
        } finally {target.close();db.close()}
    }
    @Test fun fractionalReelsRequireCorrectionAndSurviveReplayWithoutRoundingUp()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПВД белая\n17см 60мк 240р/кг 0,5кг; .5кг\n18.06\n17см 60мк .5кг(24шт.30см)"
            val before=db.exportAll()
            val preview=db.migrate(context,raw,false,opts)
            check(preview.counts.isEmpty())
            check(preview.archive.filter {it.type==REVIEW}.map {it.line}==listOf(2,4))
            check(db.exportAll()==before)
            val corrected=opts.copy(edits=mapOf(
                2 to "17см 60мк 240р/кг 0,5кг; 0.5кг",
                4 to "17см 60мк 0,5кг(24шт.30см)"))
            val accepted=db.migrate(context,raw,false,corrected)
            check(accepted.counts.keys==setOf(2))
            check(historyTotals(accepted.archive).single().contains("0,5 кг · 24 шт"))
            db.replace(accepted.trial)
            val items=db.stockDao().items()
            check(items.size==2 && items.all {number(it.initial).compareTo(number("0,5"))==0})
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            check(db.migrate(context,raw,false,opts).trial.same)
        } finally {db.close()}
    }

    @Test fun referencePairNeverBecomesARollAndOnlyExplicitMeasurementsSurviveRestore()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПНД Белая\n[X] 14см45мк 280р/кг 1м-12,50г 1кг-80м 4кг(315м);4кг(320м);3кг"
            val before=db.exportAll()
            val preview=db.migrate(context,raw,false,opts)
            val row=preview.archive.single {it.line==2}
            check(preview.counts.isEmpty() && row.type==REVIEW)
            val review=requireNotNull(rollReview(row,row.raw))
            check("12,50 г/м" in review.prompt && "80 м/кг" in review.prompt && "2 из 3" in review.prompt)
            check(rollReview(row.copy(day=opts.day),row.raw)==null)
            val option=review.choices.single()
            check("3 рул. · 11 кг" in option.caption)
            val edited=opts.copy(edits=mapOf(2 to option.corrected))
            val proposed=db.migrate(context,raw,false,edited)
            val count=proposed.counts.getValue(2)
            check(count.summary()=="3 рул. · 11 кг" && count.difference("3;4(320);4(315)")==null)
            val saved=proposed.archive.single {it.line==2}
            check(saved.raw==row.raw && saved.type==PRESENT && option.corrected in saved.note)
            check(db.migrate(context,raw,false,opts).counts.isEmpty())
            check(db.exportAll()==before)
            db.replace(proposed.trial)
            val items=db.stockDao().items()
            check(items.size==3 && items.none {it.initial=="1" || it.cost!=null})
            check(items.filter {it.initial=="4"}.map {it.measured}.toSet()==setOf("315","320"))
            check(db.journal().ledger().live.isEmpty())
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            check(db.migrate(context,raw,false,opts).trial.same)
        } finally {db.close()}
    }

    @Test fun rollLabelNeedsMaterialChoiceAndKeepsItsOwnAttributes()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПНД прозрачная\nРукав вторичка белый 19,5см 65мк - 230р/кг - 8кг;8кг"
            val before=db.exportAll()
            val trial=db.migrate(context,raw,false,opts)
            check(trial.counts.isEmpty())
            val source=trial.archive.single {it.line==2}
            val variants=requireNotNull(rollReview(source,source.raw)).choices
            check(variants.map {it.corrected.substringBefore(" ")}==listOf("ПНД","ПВД"))
            val proposed=db.migrate(context,raw,false,opts.copy(edits=mapOf(2 to variants.last().corrected)))
            check(proposed.counts.getValue(2).summary()=="2 рул. · 16 кг" && db.exportAll()==before)
            db.replace(proposed.trial)
            val catalog=db.catalogDao().catalog()
            val fields=catalog.values.getValue(catalog.variants.single().id)
            check(fields["material"]=="ПВД" && fields["grade"]=="Вторичное")
            check(fields["shape"]=="Рукав" && fields["colour"]=="Белая" && fields["clarity"].isNullOrBlank())
            check(db.stockDao().items().size==2)
        }
    }

    @Test fun referenceReadingsCompareEachRollWithoutFillingUnknownLengths() {
        val text="ПВД 14см45мк 280р/кг 1м-12,50г 1кг-80,25м 4кг(320м);4кг(322м);4кг(321м);3,5кг"
        val result=notebook(text,null).single()
        val row=SourceRow("test",1,"",result.type,text,result.issue)
        val review=requireNotNull(rollReview(row,text))
        val lines=review.readings
        check(lines.map {it.index}==listOf(1,2,3,4))
        check(lines.map {it.estimate.stripTrailingZeros().toPlainString()}==listOf("321","321","321","280.875"))
        check(lines.map {it.difference?.signum()}==listOf(-1,1,0,null))
        check("меньше на 1 м" in lines[0].caption() && "больше на 1 м" in lines[1].caption())
        check("совпадает" in lines[2].caption() && "нет измерения" in lines[3].caption())
        val ready=notebook(review.choices.single().corrected,null).single()
        check(ready.type==PRESENT && ready.rolls==lines.map {it.roll})
        check(ready.rolls.map {it.metres}==listOf("320","322","321",""))
    }

    @Test fun partialReferenceAndConflictingRollLabelsStayManual() {
        val prefix="ПВД 14см45мк 280р/кг "
        fun review(line:String):RollReview? {
            val result=notebook(line,null).single()
            check(result.type==REVIEW && result.rolls.isEmpty())
            return rollReview(SourceRow("test",1,"",REVIEW,line,result.issue),line)
        }
        for(tail in listOf("1м-12г 4кг","1м-0г 1кг-80м 4кг","1м-12г 1кг-80м","1м-12г 1кг-80м 4 5кг",
            "1м-12г 1кг-80м 4кг ещё есть")) check(review(prefix+tail)==null)
        check(review(prefix+"1 м = 12.5 г; 1 кг = 80 м; 4кг")!=null)
        for(label in listOf("рукав ПВХ","полотно белое зелёное","рукав ПВД ПНД"))
            check(review(label+" 14см45мк 280р/кг 4кг")==null)
    }

    @Test fun spacedWeightIsAnExplicitReversibleChoiceWithIndependentRolls()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПНД Белая\n[X] 13см45мк 280р/кг 4кг(190м);12 5кг;4кг(185м)"
            val before=db.exportAll()
            val preview=db.migrate(context,raw,false,opts)
            val row=preview.archive.single {it.line==2}
            check(preview.counts.isEmpty() && row.type==REVIEW)
            val choices=rollWeightChoices(row,row.raw)
            check(choices.size==2 && rollWeightChoices(row.copy(day=opts.day),row.raw).isEmpty())
            val one=db.migrate(context,raw,false,opts.copy(edits=mapOf(2 to choices.first().corrected)))
            check(one.counts.getValue(2).summary()=="3 рул. · 20,5 кг")
            check(db.migrate(context,raw,false,opts).counts.isEmpty())
            val two=db.migrate(context,raw,false,opts.copy(edits=mapOf(2 to choices.last().corrected)))
            check(two.counts.getValue(2).summary()=="4 рул. · 25 кг")
            check(two.counts.getValue(2).difference("4;12;4;5")==null)
            val corrected=two.archive.single {it.line==2}
            check(corrected.type==PRESENT && corrected.raw==row.raw && choices.last().corrected in corrected.note)
            check(db.exportAll()==before)
            db.replace(two.trial)
            val items=db.stockDao().items()
            check(items.size==4 && items.all {it.cost==null})
            check(items.filter {it.initial=="4"}.map {it.measured}.toSet()==setOf("185","190"))
            check(db.journal().ledger().live.isEmpty())
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            check(db.migrate(context,raw,false,opts).trial.same)
        } finally {db.close()}
    }

    @Test fun rollLengthsStayPairedWithTheirWeightsEvenWhenTotalsMatch()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПНД Белая\n13см45мк 280р/кг 4кг(190м);5кг(210м);4кг(185,5м);3,2кг"
            val before=db.exportAll()
            val trial=db.migrate(context,raw,false,opts)
            val proposed=trial.counts.getValue(2)
            check(proposed.hasLengths && proposed.summary()=="4 рул. · 16,2 кг")
            check(proposed.difference("4;4;3.2;5")==null)
            val observed="4(185.50);3,2;4,00 (190);5(210,0);"
            check(proposed.difference(observed)==null)
            val swap=requireNotNull(proposed.difference("4(210);4(185,5);5(190);3,2"))
            check("4 кг (210 м)" in swap && "5 кг (210 м)" in swap)
            val repeat=requireNotNull(proposed.difference("4(190);4(190);5(210);3,2"))
            check("4 кг (190 м) × 1" in repeat && "4 кг (185,5 м) × 1" in repeat)
            check("без метража" in requireNotNull(proposed.difference("4(190);4;5(210);3,2")))
            for(value in listOf("4(0)","4(-2)","4()","4(1м)","4(.5)","4(1)2","4(2);;5(3)","4(2)(3)"))
                check(proposed.difference(value)?.contains("Проверьте веса")==true)
            val form=MigrationForm().apply {result=trial;requireAll(true)}
            form.countLine(2,proposed,observed)
            form.approved=true
            check(form.readyToApply())
            val edit=raw.lines().last().replace("190м","189м")
            form.result=db.migrate(context,raw,false,opts.copy(edits=mapOf(2 to edit)))
            check(!form.approved && form.hasDifferences() && !form.canApprove())
            form.result=trial.copy(cutoff="2026-12-31")
            check(form.coverage()==MigrationForm.Coverage(1,0,0,1))
            form.requireAll(false)
            check(!form.canApprove())
            form.countLine(2,proposed,observed)
            check(form.canApprove() && !form.approved)
            check(db.exportAll()==before)
        } finally {db.close()}
    }

    @Test fun closedAndOpenLoanChecksRequireTheSameCutoffAndDirection()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val review=db.migrate(context,financeLoanSample,true,opts)
            val loans=review.archive.filter {it.type==LOAN_REVIEW}.map {it.line}.toSet()
            val trial=db.migrate(context,financeLoanSample,true,opts.copy(loans=loans))
            val form=MigrationForm().apply {result=trial;requireAll(true)}
            form.compareBalance("11","9700")
            form.checkLoan("loan-out","300")
            form.checkLoan("loan-in","0")
            form.approved=true
            check(form.readyToApply() && form.coverage()==MigrationForm.Coverage(3,3,0,0))
            form.result=trial.copy(loans=trial.loans.map {
                if(it.id=="loan-out") LoanControl(it.id,"Другой договор",-30000L) else it
            })
            check(!form.approved && form.staleLoans()==setOf("loan-out") && !form.canApprove())
            form.result=trial.copy(cutoff="2026-12-31")
            check(form.staleLoans()==setOf("loan-out","loan-in"))
            check(form.coverage()==MigrationForm.Coverage(3,0,0,3))
            form.compareBalance("11","9700")
            form.staleLoans().forEach {form.checkLoan(it,"")}
            check(form.coverage()==MigrationForm.Coverage(3,1,2,0) && !form.canApprove())
            form.checkLoan("loan-in","0")
            form.checkLoan("loan-out","300")
            check(form.canApprove() && !form.readyToApply())
            form.reset()
            check(form.staleLoans().isEmpty() && form.loanAmounts.isEmpty())
            check(db.journal().wallets().isEmpty())
        } finally {db.close()}
    }


    @Test fun oneNotebookReceiptCostsEveryRollOnceAndPreservesOtherLines()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПНД\n14см45мк 280р/кг 4кг;4кг;2кг\n14см45мк 280р/кг 4кг;4кг"
            db.replace(db.migrate(context,raw,false,opts).trial)
            val dao=db.stockDao()
            suspend fun book()=dao.snapshot(db.catalogDao().catalog())
            val first=book()
            val ids=first.items.map {it.id}
            val available=checkNotNull(first.openingGroup(ids[1]))
            check(ids.size==5 && available.rows.map {it.item.id}==ids.take(3))
            check(available.portions(10001L)==listOf(4001L,4000L,2000L))
            check(runCatching {available.portions(1L)}.isFailure)
            val place=first.items.first().place
            dao.issue("consume",place,opts.day,USE,mapOf(ids[0] to "1",ids[1] to "4"))
            val changed=db.exportAll()
            check(runCatching {db.completeOpeningGroup(available,10001L,"Документ")}.isFailure)
            check(changed.sheets==db.exportAll().sheets)
            val current=checkNotNull(book().openingGroup(ids[1]))
            check(current.rows[1].quantity.signum()==0)
            val cash=db.journal().ledger().balances
            db.completeOpeningGroup(current,10001L,"Ведомость")
            val after=book()
            check(after.items.map {it.cost}==listOf(4001L,4000L,2000L,null,null))
            check(after.items.take(3).all {"Ведомость" in it.note})
            check(after.moves.filter {it.action=="consume"}.sumOf {requireNotNull(it.amount)}==5000L)
            check(after.active().sumOf {it.remainingCost ?: 0L}==5001L)
            check(after.openingGroup(ids.first())==null && after.openingGroup(ids.last())!=null)
            check(db.journal().ledger().balances==cash)
            check(runCatching {db.completeOpeningGroup(current,10001L,"Повтор")}.isFailure)
            check(db.migrate(context,raw,false,opts).trial.same)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun openingGroupDoesNotReplaceAnIndividualValueOrPriceOtherIntakes()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val c=db.catalogDao()
            c.seed()
            c.createVariant(Variant("v","tape",1,"Лента","20","шт"),emptyMap())
            val dao=db.stockDao()
            dao.savePlace(Place("s","Склад"))
            val lines=listOf(Intake("6"),Intake("3"))
            val ids=dao.receive("one","v","s",opts.day,"А",START_STOCK,lines)
            val other=dao.receive("two","v","s",opts.day,"А",RECEIPT,lines)
            val first=dao.snapshot(c.catalog())
            check(first.openingGroup(other[0])==null)
            val group=checkNotNull(first.openingGroup(ids.first()))
            check(group.portions(900L)==listOf(600L,300L))
            check(runCatching {db.completeOpeningGroup(group,900L," ")}.isFailure)
            db.completeOpeningCost(ids[1],300L,"Индивидуальная сумма")
            val before=dao.snapshot(c.catalog())
            check(before.openingGroup(ids.first())==null)
            check(runCatching {db.completeOpeningGroup(group,900L,"Не менять")}.isFailure)
            check(before==dao.snapshot(c.catalog()))
        }
    }

    @Test fun twoNotebookYearsRequireExplicitChoicesAndSurviveReplayWithoutPosting()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val form=MigrationForm().apply {
                raw="\uFEFF30.12\r\n12см70мк 5кг (40шт.25см)\r\n31.12\r\n12см70мк 4кг (30шт.25см)\r\n1.1\r\n12см70мк 2кг (20шт.25см)\r\n"
                day="02.01.2025"
                year=""
            }
            suspend fun trial():MigrationTrial {
                val x=db.migrate(context,form.raw,false,form.options())
                form.result=x
                form.retry=false
                return x
            }
            val untouched=db.exportAll()
            val first=trial()
            check(historyTotals(first.archive).isEmpty())
            val groups=notebookDates(first.archive,form.edits,form.ignored)
            check(groups.size==2)
            form.approved=true
            check(runCatching {form.assignArchiveYear(groups[0],2025)}.isFailure)
            check(form.edits.isEmpty() && form.approved)
            val source=form.raw
            form.raw+="другое"
            check(runCatching {form.assignArchiveYear(groups[0],2024)}.isFailure)
            form.raw=source
            form.assignArchiveYear(groups[0],2024)
            check(form.retry && !form.approved && !form.readyToApply())
            check(form.edits==mapOf(1 to "30.12.2024",3 to "31.12.2024"))
            val second=trial()
            check(runCatching {form.assignArchiveYear(groups[0],2023)}.isFailure)
            check(second.archive.last().type==REVIEW)
            check(historyTotals(second.archive).single().startsWith("2024-12 · записей 2 · 9 кг · 70 шт"))
            form.assignArchiveYear(notebookDates(second.archive,form.edits,form.ignored).single(),2025)
            val final=trial()
            val totals=historyTotals(final.archive)
            check(totals.size==2 && totals.last().startsWith("2025-01 · записей 1 · 2 кг · 20 шт"))
            check(final.archive.first().raw=="30.12" && final.archive.first().day=="2024-12-30")
            check(db.exportAll().sheets==untouched.sheets)
            db.replace(final.trial)
            check(db.journal().ledger().live.isEmpty() && db.stockDao().items().isEmpty())
            check(db.migrate(context,source,false,opts).trial.same)
            check(historyTotals(db.sourceDao().rows())==totals)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }
    @Test fun trialWorkbookSplitsYearsAndCountsOneInputForTwoSizes()=runBlocking {
        val book=trialSheets(context).getValue("trial-rolls.xlsx")
        val months=book.table("Выпуск по месяцам")
        check(months.rows.map {it.first()}==listOf("2025-12","2026-01"))
        fun numbers(row:List<String?>)=row.drop(2).map {requireNotNull(it).toBigDecimal().stripTrailingZeros().toPlainString()}
        val totals=listOf(listOf("2.75","20","5.4"),listOf("1","10","2.5"))
        check(months.rows.map(::numbers)==totals)
        val runs=book.table("Выпуск по строкам")
        check(runs.rows.map {it[1]}==listOf("4","6"))
        check(runs.rows.map {numbers(it.take(5))}==totals)
        check(runs.rows.all {it.takeLast(2)==listOf("13","45")})
        val products=book.table("Изделия по размерам")
        check("Расход, кг" !in products.columns)
        check(products.rows.all {it.takeLast(2)==listOf("13","45")})
        check(products.rows.map {numbers(it.take(5))}==listOf(listOf("25","12","3"),listOf("30","8","2.4"),listOf("25","10","2.5")))
        val unknown=book.table("Выпуск неизвестен")
        check(unknown.rows.map {it[1]}==listOf("7","7"))
        check(unknown.rows.all {it.takeLast(2)==listOf("13","45")})
        check(unknown.rows.map {numbers(it.take(4))}==listOf(listOf("1","0.25"),listOf("2","0.25")))
        check(Exchange.reportNumber(runs,1,"4")==null)
        check(Exchange.reportNumber(months,0,"2025-12")==null)
        check(Exchange.reportNumber(runs,2,"2.75")=="2.75")
        check(Exchange.reportNumber(months,3,"9999999999999999")==null)
        check(Exchange.checkReport(Exchange.write(book,true),book).contains("Отчёт совпадает"))
    }

    @Test fun correctedNotebookRunsUseOnlyApprovedAmountsAndNoFreeText() {
        val raw="Примечание, которое не должно попасть в ведомость"
        val item=SourceRow("note-test",14,"2026-03-02",ARCHIVE,raw,"Сверено · Исправлено на 0,5кг(2шт.32,5см)")
        val other=item.copy(line=9,day="2026-03-01",raw="1кг(5шт.20см)",note="")
        val result=notebookOutputSheets(listOf(item,other,item.copy(line=15,type=REVIEW),item.copy(line=16,type=GUIDE)))
        check(result.size==4 && result.last().name==FILM_USAGE)
        check(result.last().rows.single().slice(1..2)==listOf(null,null))
        check(result.none {raw in it.rows.toString()})
        val sum=result.first().rows.single()
        check(sum.take(2)==listOf("2026-03","2"))
        check(sum.drop(2).map {requireNotNull(it).toBigDecimal().stripTrailingZeros().toPlainString()}==listOf("1.5","7","1.65"))
        check(result[1].rows.map {it[1]}==listOf("9","14"))
        val partial=item.copy(type=MASS_ARCHIVE,note="Сверено · Исправлено на 2кг+2кг")
        val missing=notebookOutputSheets(listOf(partial))
        check(missing.single {it.name=="Выпуск неизвестен"}.rows.size==2)
        check(missing.single {it.name==FILM_USAGE}.rows.single().takeLast(2)==listOf(null,null))
        check(notebookOutputSheets(listOf(item.copy(type=REVIEW))).isEmpty())
        check(runCatching {notebookOutputSheets(listOf(item.copy(note="")))}.exceptionOrNull() is ImportIssue)
    }

    @Test fun changedFilmGaugeInvalidatesTrialEvenWithSameWeightsAndProductLengths()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val raw="14.05\n18,5см60мк\n3кг(6шт.20см;5шт.30см)\n0,25кг+0,25кг\n15.05\n18,5см50мк 1кг"
            val readings=db.migrate(context,raw,false,opts).massReadings
            check(readings.keys==setOf(4,6))
            val options=opts.copy(confirmedMass=readings)
            val stage=db.migrate(context,raw,false,options)
            val form=MigrationForm().apply {result=stage}
            val book=form.trialReport()
            val file=Exchange.write(book,true)
            db.compareTrialReport(form,stage,file)
            val summary=book.table(FILM_USAGE)
            check(summary.rows.size==2 && summary.rows.first().takeLast(2)==listOf(null,null))
            val mixed=summary.rows.last()
            check(mixed.take(3)==listOf("2026-05","18.5","60"))
            check(mixed.drop(3).map {requireNotNull(it).toBigDecimal().stripTrailingZeros().toPlainString()}==
                listOf("3.5","3","0.5","2","11","2.7"))
            check(book.table("Изделия по размерам").rows.all {it.takeLast(2)==listOf("18.5","60")})
            check(Exchange.reportNumber(summary,1,"18.5")=="18.5")
            check(Exchange.reportNumber(summary,0,"2026")==null)
            val fix=options.copy(edits=mapOf(2 to "18,5см70мк"))
            val pending=db.migrate(context,raw,false,fix)
            check(pending.archive.filter {it.type==MASS_ARCHIVE}.map {it.line}==listOf(6))
            val changed=db.migrate(context,raw,false,fix.copy(confirmedMass=pending.massReadings))
            form.result=changed
            val current=form.trialReport()
            check(current.table("Выпуск по месяцам")==book.table("Выпуск по месяцам"))
            check(current.table("Выпуск по строкам").rows.single().last()=="70")
            val issue=runCatching {db.compareTrialReport(form,changed,file)}.exceptionOrNull()
            check(issue is ImportIssue && "Выпуск по строкам · G2" in issue.detail) {issue.toString()}
            db.compareTrialReport(form,changed,Exchange.write(current,true))
            check(!form.approved && db.exportAll().sheets==before.sheets)
            db.replace(changed.trial)
            check(db.journal().ledger().live.isEmpty() && db.stockDao().items().isEmpty())
            check(filmUsageTable(db.sourceDao().rows())==current.table(FILM_USAGE))
            val recovered=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {
                recovered.replace(recovered.inspect(Exchange.read(Exchange.write(db.exportAll()))))
                check(filmUsageTable(recovered.sourceDao().rows())==current.table(FILM_USAGE))
            } finally {recovered.close()}
        }
    }

    @Test fun trialWorkbookRejectsEditedCombinedMassAndInventedPieceCount()=runBlocking {
        val original=trialSheets(context).getValue("trial-rolls.xlsx")
        val table=original.table(FILM_USAGE)
        val changed=table.copy(rows=table.rows.mapIndexed {i,row->
            if(i==0) row else row.mapIndexed {j,value->if(j==3) "1.00" else value}
        })
        val revised=original.copy(sheets=original.sheets.map {if(it.name==FILM_USAGE) changed else it})
        val wrong=runCatching {Exchange.checkReport(Exchange.write(revised,true),original)}.exceptionOrNull()
        check(wrong is ImportIssue && "Расход по размерам · D3" in wrong.detail)
        val only=SourceRow("note-a",2,"2026-01-01",MASS_ARCHIVE,"4кг","Не указан фактический выпуск · 12см30мк · 4кг")
        val unknown=filmUsageTable(listOf(only))
        val expected=original.copy(sheets=listOf(unknown))
        Exchange.checkReport(Exchange.write(expected,true),expected)
        val zero=unknown.copy(rows=listOf(unknown.rows.single().mapIndexed {i,v->if(i==7) "0" else v}))
        val swapped=Exchange.write(expected.copy(sheets=listOf(zero)),true)
        val error=runCatching {Exchange.checkReport(swapped,expected)}.exceptionOrNull()
        check(error is ImportIssue && "Расход по размерам · H2" in error.detail)
    }

    @Test fun trialComparisonDistinguishesAnUnmatchedBalanceFromAnEditedWorkbook()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val before=db.exportAll()
            val stage=db.migrate(context,financeLoanSample,true,opts)
            val form=MigrationForm().apply {
                pm=true
                result=stage
                compareBalance("11","9000,01")
            }
            check(form.hasDifferences())
            val book=form.trialReport()
            val bytes=Exchange.write(book,true)
            val message=db.compareTrialReport(form,stage,bytes)
            check("Ведомость совпадает с пробой" in message && "расхождений 1" in message)
            check(!form.readyToApply() && !form.approved)
            val edited=book.copy(sheets=book.sheets.map {t->
                if(t.name!="Счета") t else t.copy(rows=t.rows.map {row->
                    row.mapIndexed {i,value->if(i==4) "9000,02" else value}
                })
            })
            val failure=runCatching {db.compareTrialReport(form,stage,Exchange.write(edited,true))}.exceptionOrNull()
            check(failure is ImportIssue && "Счета · E2" in failure.detail && "другое число" in failure.detail)
            check(runCatching {db.compareTrialReport(form,stage,Exchange.write(stage.trial.next))}.exceptionOrNull() is ImportIssue)
            form.compareBalance("11","9000,02")
            check(runCatching {db.compareTrialReport(form,stage,bytes)}.exceptionOrNull() is ImportIssue)
            check(db.exportAll().sheets==before.sheets && !form.approved)
        }
    }

    @Test fun changingOnlySalePriceInvalidatesTheOldReportWithoutInventingCost()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val line="14см45мк 280р/кг 4кг(190м)"
            val source="ПНД Белая\n"+line+"\n"+line.replace("280р","285,50р")
            val first=db.migrate(context,source,false,opts)
            val form=MigrationForm().apply {result=first}
            val stock=first.counts.getValue(2)
            val other=first.counts.getValue(3)
            check(stock.title==other.title && stock.summary()==other.summary())
            check(stock.priceLabel=="Цена продажи · 280,00 ₽/кг" && other.salePrice=="285.50")
            form.countLine(2,stock,"4(190)")
            form.countLine(3,other,"4(190)")
            form.requireAll(true)
            form.requireLengths(true)
            form.approved=true
            check(form.readyToApply())
            val file=Exchange.write(form.trialReport(),true)
            db.compareTrialReport(form,first,file)
            val repeat=db.migrate(context,source,false,opts)
            form.result=repeat
            check(repeat.counts.getValue(2).receiptIds!=stock.receiptIds)
            check(form.trialReport().table("После переноса").rows.any {it.single()?.endsWith("строка № 2 · экземпляр 1")==true})
            db.compareTrialReport(form,repeat,file)
            form.approved=true
            check(form.readyToApply())
            val edit=mapOf(2 to line.replace("280р","280,01р"))
            val next=db.migrate(context,source,false,opts.copy(edits=edit))
            form.result=next
            check(!form.readyToApply() && form.coverage().matched==2 && form.lengthCoverage().verified==2)
            val mismatch=runCatching {db.compareTrialReport(form,next,file)}.exceptionOrNull()
            check(mismatch is ImportIssue && "Наличие · E2" in mismatch.detail) {mismatch.toString()}
            val revised=form.trialReport()
            check(revised.table("Наличие").rows.map {it[4]}==listOf("280.01","285.50"))
            db.compareTrialReport(form,next,Exchange.write(revised,true))
            check(db.exportAll()==before)
            db.replace(next.trial)
            check(db.stockDao().items().size==2 && db.stockDao().items().all {it.cost==null})
            check(db.journal().ledger().live.isEmpty())
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun bagsShowTheirUnitPriceAndRejectEditedUnitsInTheTrialWorkbook()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val source="ПВД 18см*43см 65мк 70шт 3,74р."
            val stage=db.migrate(context,source,false,opts)
            val form=MigrationForm().apply {result=stage}
            val price=stage.counts.getValue(1)
            check(price.priceLabel=="Цена продажи · 3,74 ₽/шт")
            val book=form.trialReport()
            val t=book.table("Наличие")
            val line=t.rows.single()
            check(line.subList(4,6)==listOf("3.74","шт") && line[3]=="—")
            check(Exchange.reportNumber(t,4,"3.74")=="3.74" && Exchange.reportNumber(t,3,"3.74")==null)
            check(Exchange.reportNumber(t,4,"99999999999999.99")==null)
            db.compareTrialReport(form,stage,Exchange.write(book,true))
            val changed=book.copy(sheets=book.sheets.map {sheet->
                if(sheet.name!="Наличие") sheet else sheet.copy(rows=listOf(line.mapIndexed {i,v->if(i==5) "кг" else v}))
            })
            val issue=runCatching {db.compareTrialReport(form,stage,Exchange.write(changed,true))}.exceptionOrNull()
            check(issue is ImportIssue && "Наличие · F2" in issue.detail)
            check(db.stockDao().items().isEmpty())
        }
    }

    @Test fun trialComparisonRejectsSwappedRollLengthsAndChangedSourceProfile()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val source="ПНД Белая\n13см45мк 300р/кг 4кг(190м);3кг(185м)"
            val stage=db.migrate(context,source,false,opts)
            val form=MigrationForm().apply {result=stage}
            val book=form.trialReport()
            val original=Exchange.write(book,true)
            val match=db.compareTrialReport(form,stage,original)
            check("без ввода 1" in match && !form.approved)
            val edited=book.copy(sheets=book.sheets.map {t->
                if(t.name!="Рулоны") t else t.copy(rows=t.rows.mapIndexed {i,row->row.dropLast(1)+t.rows[1-i].last()})
            })
            val issue=runCatching {db.compareTrialReport(form,stage,Exchange.write(edited,true))}.exceptionOrNull()
            check(issue is ImportIssue && "Рулоны · D2" in issue.detail)
            form.beginTrial()
            check(runCatching {db.compareTrialReport(form,stage,original)}.exceptionOrNull() is ImportIssue)
            form.retry=false
            val entry=Draft(kind=0,wallet="card",amount="3",label="Проверка",day="2026-12-12")
            check(db.journal().commit(entry))
            val changed=db.exportAll()
            val stale=runCatching {db.compareTrialReport(form,stage,original)}.exceptionOrNull()
            check(stale is ImportIssue && "Журнал изменился" in stale.detail)
            check(db.exportAll().sheets==changed.sheets && db.stockDao().items().isEmpty())
        }
    }

    @Test fun knownLengthsCanBeRequiredIndependentlyOfAllWeights()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПНД Белая\n13см45мк 300р/кг 4кг(190м);4кг(185м);3,25кг\n15см45мк 300р/кг 6кг"
            val stage=db.migrate(context,raw,false,opts)
            val form=MigrationForm().apply {result=stage}
            val item=stage.counts.getValue(2)
            form.countLine(2,item,"4;4;3,25")
            form.countLine(3,stage.counts.getValue(3),"6")
            form.requireAll(true)
            form.approved=true
            check(form.readyToApply() && form.lengthCoverage()==MigrationForm.LengthCoverage(2,0,setOf(2)))
            form.requireLengths(true)
            check(!form.approved && !form.canApprove())
            form.countLine(2,item,"4(190);4;3,25")
            check(form.hasDifferences() && form.lengthCoverage().verified==0)
            form.countLine(2,item,"4(185);3.25;4(190)")
            check(form.lengthCoverage()==MigrationForm.LengthCoverage(2,2,emptySet()) && form.canApprove())
            form.clearCount(3)
            check(!form.canApprove())
            form.requireAll(false)
            check(form.canApprove())
            form.result=stage.copy(cutoff="2026-12-31")
            check(!form.canApprove() && form.lengthCoverage().verified==0)
            form.reset()
            check(!form.requireMetres && form.lengthCoverage().total==0)
        }
    }

    @Test fun workbookRecordsIndependentLengthChecksAndDetectsRuleChanges()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПНД Белая\n13см45мк 300р/кг 4кг(190м)\n15см45мк 300р/кг 6кг(230м)"
            val stage=db.migrate(context,raw,false,opts)
            val form=MigrationForm().apply {result=stage}
            form.countLine(2,stage.counts.getValue(2),"4(190)")
            form.countLine(3,stage.counts.getValue(3),"6")
            check(form.lengthCoverage()==MigrationForm.LengthCoverage(2,1,setOf(3)))
            val bytes=Exchange.write(form.trialReport(),true)
            check("Сверено по метражу · 1 из 2" in db.compareTrialReport(form,stage,bytes))
            form.requireLengths(true)
            check(runCatching {db.compareTrialReport(form,stage,bytes)}.exceptionOrNull() is ImportIssue)
            form.countLine(3,stage.counts.getValue(3),"6(230)")
            val summary=form.trialReport().table("Итоги").rows.associate {it.first() to it.last()}
            check(summary["Сверено по метражу"]=="2" && summary["Обязательная сверка метража"]=="Да")
            check(form.canApprove() && !form.approved && db.stockDao().items().isEmpty())
        }
    }

    @Test fun priorStockIsComparedOnceAtCutoffWithoutCombiningNewReceipts()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val c=db.catalogDao()
            c.seed()
            c.createVariant(Variant("v","film",1,"Свой рулон","215","кг"),
                mapOf("material" to "ПНД","width" to "14","gauge" to "45"))
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            stock.savePlace(Place("b","Дом"))
            stock.receive("one","v","s",opts.day,"А",START_STOCK,listOf(Intake("5"),Intake("7")))
            stock.receive("other","v","b",opts.day,"Б",START_STOCK,listOf(Intake("8")))
            stock.receive("future","v","s","2026-12-31","В",START_STOCK,listOf(Intake("9")))
            val before=db.exportAll()
            val raw="ПНД Белая\n14см45мк 280р/кг 4кг(190м)\n14см45мк 290р/кг 5кг\n17см45мк 220р/кг 2кг"
            val stage=db.migrate(context,raw,false,opts)
            val form=MigrationForm().apply {result=stage}
            val item=stage.counts.getValue(2)
            check(item.priorStock=="2 рул. · 12 кг" && item.summary()=="1 рул. · 4 кг")
            check(item.difference("4(190)")==null && item.difference("4;5;7")!=null)
            check(stage.counts.getValue(3).priorStock==item.priorStock)
            check(stage.counts.getValue(4).priorStock.isEmpty())
            val book=form.trialReport()
            val rows=book.table("На складе до пробы").rows
            check(rows.map {it[0]}==listOf("2","3") && rows.all {it[2]==item.priorStock})
            db.compareTrialReport(form,stage,Exchange.write(book,true))
            val kept=db.migrate(context,raw,false,opts.copy(ignored=setOf(2,3)))
            form.result=kept
            check(form.trialReport().sheets.none {it.name=="На складе до пробы"})
            check(db.exportAll()==before)
            db.replace(kept.trial)
            check(stock.items().size==5 && stock.snapshot(c.catalog()).on(opts.day).size==4)
        }
    }

    @Test fun priorBagsRequireMatchingLengthMaterialAndWarehouse()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val c=db.catalogDao()
            c.seed()
            c.createVariant(Variant("v","bag",1,"Свой пакет","5","шт"),
                mapOf("material" to "ПВД","width" to "18","length" to "43","gauge" to "65"))
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            stock.receive("one","v","s",opts.day,"А",START_STOCK,listOf(Intake("25"),Intake("10")))
            val line="ПВД 18см*43см 65мк 70шт 3,74р."
            val raw=listOf("Пакет",line,line.replace("43см","44см"),line.replace("ПВД","ПНД")).joinToString("\n")
            val stage=db.migrate(context,raw,false,opts)
            check(stage.counts.toSortedMap().values.map {it.priorStock}==listOf("35 шт","",""))
            check(stage.counts.getValue(2).difference("70")==null)
            val elsewhere=db.migrate(context,raw,false,opts.copy(place="Дом"))
            check(elsewhere.counts.size==3 && elsewhere.counts.values.all {it.priorStock.isEmpty()})
            check(stock.items().size==2 && stock.places().size==1)
        }
    }

    @Test fun repeatWarningUsesEveryRollAndKeepsMeasuredLengthPairedWithWeight() {
        val item=NotebookCount("Склад · Плёнка",true,listOf("2","2","5"),listOf("43","42","100"))
        val counts=mapOf(
            3 to item.copy(amounts=listOf("5","2,0","2"),metres=listOf("100","42","43"),salePrice="9.00"),
            2 to item,
            4 to item.copy(metres=listOf("100","42","43")),
            5 to item.copy(metres=listOf("43","","100")),
            6 to item.copy(amounts=listOf("2","5"),metres=listOf("42","100")),
            7 to item.copy(amounts=listOf("2","3","4")),
            8 to item.copy(title="Дом · Плёнка"),
            9 to item.copy(metres=listOf("42","43","100")))
        val result=matchingReceiptLines(counts)
        check(result.keys==setOf(2,3,9) && result.values.all {it==listOf(2,3,9)})
        check(result[2]===result[9])
        check(matchingReceiptLines(mapOf(2 to item)).isEmpty())
    }

    @Test fun notebookRepeatWarningNeverRemovesRollsWithoutAnExplicitExclusion()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val raw=listOf("ПНД Белая",
                "[X] 14см45мк 280р/кг 4кг(190м);5кг(210м);4кг(190м)",
                "14см45мк 290р/кг 5кг(210м);4кг(190м);4кг(190м)",
                "14см45мк 280р/кг 4кг(210м);5кг(190м);4кг(190м)").joinToString("\n")
            val stage=db.migrate(context,raw,false,opts)
            val form=MigrationForm().apply {result=stage}
            check(stage.matchingLines.keys==setOf(2,3))
            check(stage.counts.values.flatMap {it.receiptIds}.toSet().size==9)
            check(stage.counts.values.all {it.priorStock.isEmpty()})
            val book=form.trialReport()
            val rows=book.table("Совпадения в блокноте").rows
            check(rows.map {it[1]}==listOf("2","3") && rows.all {it[0]=="2" && it[3]=="3 рул. · 13 кг"})
            check(rows.map {it[4]}==listOf("280.00","290.00"))
            val bytes=Exchange.write(book,true)
            db.compareTrialReport(form,stage,bytes)
            val kept=db.migrate(context,raw,false,opts.copy(ignored=setOf(3)))
            form.result=kept
            check(kept.matchingLines.isEmpty() && form.trialReport().sheets.none {it.name=="Совпадения в блокноте"})
            check(runCatching {db.compareTrialReport(form,kept,bytes)}.isFailure)
            check(db.exportAll()==before)
            db.replace(kept.trial)
            check(db.stockDao().items().size==6)
        }
    }

    @Test fun matchingBagLotsKeepBothPricesAndSeparatePhysicalQuantities()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val line="ПВД 18см*43см 65мк 70шт 3,74р."
            val raw=listOf("Пакет",line,line.replace("70шт","71шт"),line.replace("3,74","4,10"),
                line.replace("ПВД","ПНД")).joinToString("\n")
            val stage=db.migrate(context,raw,false,opts)
            check(stage.matchingLines.keys==setOf(2,4))
            val form=MigrationForm().apply {result=stage}
            val rows=form.trialReport().table("Совпадения в блокноте").rows
            check(rows.map {it[4]}==listOf("3.74","4.10") && rows.all {it[3]=="70 шт"})
            db.replace(stage.trial)
            check(db.stockDao().items().map {number(it.initial).intValueExact()}.sorted()==listOf(70,70,70,71))
        }
    }

    @Test fun repairedUnitListExportsEveryRollOnlyAfterSeparateConfirmation()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val raw="06.07\n16см55мк\n3кг+1,75+3"
            val original=db.migrate(context,raw,false,opts)
            val row=original.archive.single {it.line==3}
            val edit=requireNotNull(rollReview(row,row.raw)).choices.single().corrected
            check(original.massReadings.isEmpty() && notebookOutputSheets(original.archive).isEmpty())
            val options=opts.copy(edits=mapOf(3 to edit))
            val preview=db.migrate(context,raw,false,options)
            val weights=preview.massReadings.getValue(3)
            check(weights.weights==listOf("3","1,75","3"))
            check(preview.archive.last().type==REVIEW && notebookOutputSheets(preview.archive).isEmpty())
            val approved=options.copy(confirmedMass=preview.massReadings)
            val trial=db.migrate(context,raw,false,approved)
            val archived=trial.archive.last()
            check(archived.type==MASS_ARCHIVE && archived.raw==row.raw && archived.note.endsWith(edit))
            val output=notebookOutputSheets(trial.archive)
            val rolls=output.single {it.name=="Выпуск неизвестен"}.rows
            check(rolls.map {it[2]}==listOf("1","2","3"))
            check(rolls.map {requireNotNull(it[3]).toBigDecimal().label()}==weights.weights)
            val usage=filmUsage(trial.archive).single()
            check(usage.missingRolls==3 && usage.total.label()=="7,75" && usage.pieces==null)
            check(usage.size==MaterialSize("16","55"))
            db.checkMigration(context,trial,raw,false,approved)
            check(db.exportAll().sheets==before.sheets)
            db.replace(trial.trial)
            val round=Exchange.read(Exchange.write(db.exportAll()))
            check(round.sheets.filter {it.name!="SourceRow"}==before.sheets.filter {it.name!="SourceRow"})
            check(db.migrate(context,raw,false,opts).trial.same)
        } finally {db.close()}
    }

    @Test fun brokenHeadingCannotCarryOldApprovalIntoAnotherRollGroup()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="06.07\n16см55мк\n17см\n3кг+2кг\n2кг(30шт.22см)"
            val original=db.migrate(context,raw,false,opts)
            check(original.massReadings.isEmpty() && notebookOutputSheets(original.archive).isEmpty())
            val patched=opts.copy(edits=mapOf(3 to "17см60мк"))
            val first=db.migrate(context,raw,false,patched)
            val agreed=patched.copy(confirmedMass=first.massReadings)
            val usage=filmUsage(db.migrate(context,raw,false,agreed).archive).single()
            check(usage.size==MaterialSize("17","60") && usage.total.label()=="7" && usage.pieces==30L)
            for(edits in listOf(emptyMap(),mapOf(3 to "18см60мк"))) {
                val next=db.migrate(context,raw,false,agreed.copy(edits=edits))
                check(next.archive.single {it.line==4}.type==REVIEW)
                check(archivedMassTotals(next.archive).isEmpty())
            }
            check(db.stockDao().places().isEmpty())
        } finally {db.close()}
    }

    @Test fun correctedShiftSeparatesMonthlyUsageAndRequiresNewMassConfirmation()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val before=db.exportAll()
            val raw="30.06\n16см55мк 1кг(10шт.20см)\n01.07 08:30\n16см55мк 3кг+2кг\n2кг(40шт.20см)"
            val trial=db.migrate(context,raw,false,opts)
            check(trial.archive.filter {it.line>=3}.all {it.type==REVIEW && it.day.isBlank()})
            check(trial.massReadings.isEmpty() && historyTotals(trial.archive).single().startsWith("2026-06"))
            val fix=opts.copy(edits=mapOf(3 to "01.07.2026"))
            val pending=db.migrate(context,raw,false,fix)
            val agree=fix.copy(confirmedMass=pending.massReadings)
            val checked=db.migrate(context,raw,false,agree)
            check(checked.archive.single {it.line==3}.raw=="01.07 08:30")
            check(historyTotals(checked.archive).map {it.take(7)}==listOf("2026-06","2026-07"))
            check(archivedMassTotals(checked.archive).single().startsWith("2026-07 · 2 экз. · 5 кг"))
            val moved=db.migrate(context,raw,false,agree.copy(edits=mapOf(3 to "30.06.2026")))
            check(moved.massReadings.getValue(4).date=="2026-06-30")
            check(moved.archive.single {it.line==4}.type==REVIEW && archivedMassTotals(moved.archive).isEmpty())
            check(db.exportAll().sheets==before.sheets)
            db.replace(checked.trial)
            val restored=db.exportAll()
            check(restored.sheets.filter {it.name!="SourceRow"}==before.sheets.filter {it.name!="SourceRow"})
            check(db.inspect(Exchange.read(Exchange.write(restored))).same)
            check(db.migrate(context,raw,false,agree).trial.same)
        }
    }

    @Test fun replacingADateWithTextCannotReuseEarlierProductionOrApproval()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="03.08\n14см60мк\n04.08\n14см60мк 1кг+2кг\n3кг(45шт.30см)\n05.08\n14см60мк 2кг(25шт.30см)"
            val first=db.migrate(context,raw,false,opts)
            check(first.massChoices==setOf(4))
            for(marker in listOf("уточнить дату"," ","04.08 смена 2")) {
                val attempt=opts.copy(edits=mapOf(3 to marker),confirmedMass=first.massReadings)
                val trial=db.migrate(context,raw,false,attempt)
                check(trial.archive.single {it.line==3}.raw=="04.08")
                check(trial.archive.filter {it.line in 3..5}.all {it.type==REVIEW && it.day.isEmpty()})
                check(trial.massChoices.isEmpty() && trial.archive.single {it.type==ARCHIVE}.day=="2026-08-05")
            }
            check(db.stockDao().places().isEmpty() && db.sourceDao().rows().isEmpty())
        }
    }

    @Test fun erasedMaterialDoesNotBookRollsInThePreviousGroup()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="ПВД Белая\n14см45мк 280р/кг 4кг\nПНД\n14см45мк 280р/кг 5кг;6кг\nПВД Зелёная\n16см60мк 290р/кг 7кг"
            val before=db.exportAll()
            val first=db.migrate(context,raw,false,opts)
            check(first.counts.keys==setOf(2,4,6))
            val form=MigrationForm()
            form.result=first
            form.countLine(4,first.counts.getValue(4),"5;6")
            for(text in listOf("уточнить материал"," ")) {
                val trial=db.migrate(context,raw,false,opts.copy(edits=mapOf(3 to text)))
                check(trial.counts.keys==setOf(2,6))
                check(trial.archive.single {it.line==3}.raw=="ПНД")
                check(trial.archive.single {it.line==4}.type==REVIEW)
                form.result=trial
                check(4 in form.countProblems() && !form.readyToApply())
            }
            val fixed=opts.copy(edits=mapOf(3 to "ПНД прозрачная"))
            val result=db.migrate(context,raw,false,fixed)
            check(result.counts.keys==first.counts.keys && "ПНД" in result.counts.getValue(4).productName)
            check(db.exportAll().sheets==before.sheets)
            db.replace(result.trial)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            check(db.migrate(context,raw,false,fixed).trial.same)
        }
    }

    @Test fun erasedSizeBlocksUsageEvenWhenTheOldSizeMatchesThePreviousOne()=runBlocking {
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val raw="03.08\n14см60мк\n14см60мк\n1кг+2кг\n3кг(45шт.30см)\n16см55мк\n2кг(20шт.30см)"
            val first=db.migrate(context,raw,false,opts)
            check(first.massChoices==setOf(4))
            for(text in listOf("проверить размер"," ")) {
                val change=opts.copy(edits=mapOf(3 to text),confirmedMass=first.massReadings)
                val result=db.migrate(context,raw,false,change)
                check(result.archive.single {it.line==3}.raw=="14см60мк")
                check(result.archive.filter {it.line in 3..5}.all {it.type==REVIEW && it.day=="2026-08-03"})
                check(result.massReadings.isEmpty() && archivedMassTotals(result.archive).isEmpty())
                check(result.archive.single {it.type==ARCHIVE}.line==7)
            }
            check(db.stockDao().places().isEmpty() && db.sourceDao().rows().isEmpty())
        }
    }
}
