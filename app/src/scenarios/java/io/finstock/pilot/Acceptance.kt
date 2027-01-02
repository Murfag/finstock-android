package io.finstock.pilot

import android.content.Context
import androidx.room.Room

/** Full reference scenario with synthetic values only. Compiled into test targets. */
suspend fun acceptance(context:Context,device:Boolean,prepaid:Boolean=false) {
    val first="2026-03-01"
    val last="2026-03-31"
    val database="qa-"+uid()+".db"
    fun open()=Room.databaseBuilder(context,PilotDb::class.java,database).build()
    suspend fun verify(db:PilotDb) {
        val a=db.analytics()
        check(a.book.balances==mapOf("business" to 4950000L,"personal" to 1150000L))
        check(a.book.balances.values.sum()-6000000L==100000L)
        check(a.sales.stock.active().single().remainingCost==200000L)
        val movementRows=statementRows(a,first,last,methods.first()).table("Движения").rows
        check(movementRows.sumOf {requireNotNull(it[2]).toBigDecimal().movePointRight(2).longValueExact()}==100000L)
        val dao=db.stockDao()
        val rolls=dao.items().filter {it.variant=="v"}
        val bags=dao.items().filter {it.variant!="v"}
        val used=dao.documents(rolls.first().id)
        check(used.map {it.bill ?: it.production}==listOf("b","batch"))
        check(dao.documents(rolls.last().id).single().bill=="b")
        for(item in bags) {
            val docs=dao.documents(item.id)
            check(docs.map {it.production ?: it.sale}==listOf("batch","d"))
        }
        check(a.sales.data.credits.size==(if(prepaid) 1 else 2) && a.results.values.single().due==0L)
        for(method in methods) {
            if(prepaid) {
                check(a.report(first,first,method).earned.isEmpty())
                check(a.report("2026-03-02",last,method).earned.single().value==400000L)
            }
            val r=a.report(first,last,method)
            check(r.earned.size==1 && r.gross==400000L && r.hourly==100000L)
            check(r.net==300000L && r.personal==300000L && r.before==320000L)
            check(r.breakdown(false).sumKnown()==r.before)
            check(r.breakdown(true).map {it.value}==listOf(400000L,-80000L,-20000L))
            check(r.breakdown(true,true).sumKnown()==r.personal)
            check(r.breakdown(true).all {it.document.isNotBlank()})
            check(r.inventory.sumKnown()==200000L)
            val workTime=a.periodWork(first,last,r)
            check(workTime.minutes==240L && workTime.before==80000L && workTime.net==75000L && workTime.goal==null)
            val work=a.compareWork(r,"Деятельность").single()
            check(work.name=="Собственное производство" && work.hourly==100000L && work.noTime==0)
            check(a.compareWork(r,"Товар или услуга").single().name=="Несколько товаров")
            check(a.compareWork(r,"Заказ").single().name=="Вне заказов")
        }
    }
    val db=open()
    try {
        val j=db.journal()
        j.setup(Profile(),Wallet("business","ИП","RUB",5000000L,first,true),Wallet("personal","Карта","RUB",1000000L,first))
        val stock=db.stockDao()
        val catalog=db.catalogDao()
        catalog.seed()
        stock.savePlace(Place("s","Склад"))
        check(stock.items().isEmpty() && j.ledger().live.isEmpty())
        val props=mapOf("material" to "ПВД","width" to "25","gauge" to "80")
        catalog.createVariant(Variant("v","film",1,"Рукав","295","кг"),props)
        for(n in listOf("50","40")) catalog.createVariant(Variant(n,"bag",1,"Пакет "+n,"","шт"),props+("length" to n))
        db.tradeDao().saveParty(Party("supplier","Поставка"))
        db.tradeDao().saveParty(Party("carrier","Доставка"))
        db.tradeDao().saveParty(Party("buyer","Покупатель",supplier=false,customer=true))
        fun pay(n:Long,role:String="")=SettlementInput(role,first,n,"business")
        suspend fun balance()=j.ledger().balances.getValue("business")
        val bill=Purchase("b",1,"supplier","carrier","s",first,40000L)
        Purchases(db).receive(bill,listOf(PurchasePart("v",listOf("10","10"),360000L)),listOf(pay(360000,"Товар"),pay(40000,"Доставка")))
        check(balance()==4600000L && stock.items().map {it.cost}==listOf(200000L,200000L))
        val raw=stock.items().first()
        val rules=listOf(Rule(role=STAGE,name="Раскрой"),Rule(role=INPUT,name="Плёнка",variant="v",unit="кг",formula="10"),
            Rule(role=OUTPUT,name="Большие",variant="50",unit="шт",formula="200"),
            Rule(role=OUTPUT,name="Малые",variant="40",unit="шт",formula="250"))
        db.recipeDao().save(ProcessPlan(Recipe("p",0,"Пакеты"),rules),stock.snapshot(catalog.catalog()),"s","1",false)
        val work=Workshop(db)
        val batch=Production("batch","p",1,"1","s","s")
        work.start(batch)
        work.finish(batch,Completion("cut",batch.id,1,first,span="200"),listOf(Usage("cut",raw.id,"10")),
            listOf(OutputPart("50","200","0.50"),OutputPart("40","250","0.40")))
        db.workshopDao().record(WorkLog("time",batch.ref(),first,"Производство",240))
        val bags=stock.snapshot(catalog.catalog()).active().filter {it.item.variant!="v"}
        check(bags.size==2 && bags.all {it.item.cost==100000L})
        check(bags.associate {it.item.variant to (it.item.cost!!/it.quantity.longValueExact())}==mapOf("50" to 500L,"40" to 400L))
        val sales=Sales(db)
        val d=Deal("d","buyer",first)
        sales.create(d,listOf(Sold("d","50","200","15","шт"),Sold("d","40","250","12","шт")))
        if(prepaid) {
            sales.receipt("buyer",pay(600000),mapOf("d" to 600000L))
            val before=db.analytics()
            check(balance()==5200000L && before.results.getValue("d").earned==null)
            check(before.sales.stock.active().count {it.item.variant!="v"}==2)
            check(methods.all {before.report(first,last,it).gross==0L})
        }
        val shipped=if(prepaid) "2026-03-02" else first
        sales.deliver(Handover("ship","d",shipped,"s"),bags.associate {it.item.id to it.quantity.label()})
        if(!prepaid) {
            sales.receipt("buyer",pay(200000),mapOf("d" to 200000L))
            val r=db.salesState().result(d)
            check(balance()==4800000L && r.due==400000L && r.expected==400000L && r.earned==null)
            check(db.analytics().report(first,last,methods[0]).gross==0L)
            sales.receipt("buyer",pay(400000),mapOf("d" to 400000L))
        }
        val paid=db.salesState().result(d)
        check(balance()==5200000L && paid.due==0L && paid.earned==400000L && paid.hourly==100000L)
        j.commit(Draft(kind=0,wallet="business",label="Аренда",business=true,amount="800",day=first))
        val tax=TaxBook(db)
        tax.record(TaxBill("tax",1,true,regimes[0],"Пример",first,last,last,"",20000,source="Пример",confirmed=true),emptyList())
        tax.pay(pay(20000),mapOf("tax" to 20000L))
        check(balance()==5100000L)
        j.commit(Draft(kind=2,wallet="business",target="personal",amount="1500",business=true,day=first))
        verify(db)
        val report=statementRows(db.analytics(),first,last,methods.first())
        val exportedReport=Exchange.write(report,true)
        check(Exchange.checkReport(exportedReport,report).contains("строк "+report.size()))
        check(runCatching {Exchange.read(exportedReport)}.exceptionOrNull() is ImportIssue)
        check(report.table("Итоги").rows.single {it[1]=="Чистая прибыль"}[2]=="3000.00")
        check(report.table("Итоги").rows.single {it[1]?.startsWith("После налогов за час")==true}[2]=="750.00")
        check(report.table("Состав чистой прибыли").rows.map {it[2]}==listOf("4000.00","-800.00","-200.00"))
        check(report.table("Прибыль по месяцам").rows.map {it[2]}==listOf("4000.00","3200.00","3000.00"))
        if(device) {
            verifyIndependentReturn(context)
            verifyFinanceCutoff(context)
            verifyCardDates(context)
            verifyDepositReturn(context)
            val stockOnly=stockStatement(db.analytics(),StockExport(first,last,methods.first(),"s","Склад","По сумме"))
            check(stockOnly.table("Итоги").rows[1][2]=="2000.00")
            check(stockOnly.table("Сводка по единицам").rows.any {it[2]=="10" && it[3]=="кг"})
            val piece=stockOnly.table(STOCK_PIECES).rows.single {it[3]=="кг"}
            check(piece[2]=="10" && piece[7]=="295" && piece[8]=="кг")
            Exchange.checkReport(Exchange.write(stockOnly,true),stockOnly)
            val cashOnly=cashStatement(j.ledger(),CashExport(first,last,methods.first(),
                CashSelection("business"),"ИП · RUB","День","По сумме"))
            check(cashOnly.table("Остатки по счетам").rows.last()[2]=="49500.00")
            Exchange.checkReport(Exchange.write(cashOnly,true),cashOnly)
            verifyPrintedReport(context,cashOnly,expectedText=listOf("Остаткипосчетам","Движенияпосчетам",
                "Погруппам","49500.00","Группировка·День"))
            verifyPrintedReport(context,stockOnly,expectedText=listOf("Местохранения·Склад","Сводкапоединицам",
                "Количествопопозициям","2000.00","Поступлениязапасов","Выбытиязапасов",
                "Экземплярыипартии","ценасейчас295"))
            println("PASS API "+android.os.Build.VERSION.SDK_INT+" stock pieces XLSX and PDF · 10 kg, catalog price 295")
            verifyPrintedReport(context,report)
            Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {test->
                val detail=stockPiecesExample(test)
                Exchange.checkReport(Exchange.write(detail,true),detail)
                verifyPrintedReport(context,detail,expectedText=listOf("Экземплярыипартии","ценасейчас0.000295",
                    "позамеру","расчётно","650.00"),sampleName="stock")
            }
            Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {test->
                val payments=customerPaymentsExample(test)
                Exchange.checkReport(Exchange.write(payments,true),payments)
                verifyPrintedReport(context,payments,expectedText=listOf(
                    "Сверкавыручки","Платежипериода","Вневыручки","Изпрежнихоплат","Признанныесделки",
                    "Долипосделкам","750.00","50.00","200.00","900.00","700.00","sale-one"),
                    sampleName="revenue")
                val limited=test.salesState().buyerStatement("2024-02-01","2024-02-29","one","Первый клиент")
                Exchange.checkReport(Exchange.write(limited,true),limited)
                verifyPrintedReport(context,limited,expectedText=listOf("Расчётыспокупателем","Платежипериода",
                    "Распределениеплатежей","750.00","700.00","256.78","306.78"),
                    excludedText=listOf("Первыйклиент","Второйклиент","Служебнаязаметка","sale-one","307.25",
                        "456.78","прибыль","себестоимость"))
            }
            val audit=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {
                val closing=closingExample(audit)
                Exchange.checkReport(Exchange.write(closing,true),closing)
                verifyPrintedReport(context,closing,balances=true)
                if(android.os.Build.VERSION.SDK_INT==34)
                    java.io.File(context.cacheDir,"balances.xlsx").writeBytes(Exchange.write(closing,true))
            } finally {audit.close()}
            Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {loss->
                splitLossExample(loss)
                val a=loss.analytics()
                val gap=statementRows(a,"2026-03-01","2026-03-31",methods.first())
                val settled=statementRows(a,"2026-04-01","2026-04-30",methods.first())
                verifyPrintedReport(context,gap,expectedText=listOf("Сырьёдозакрытияэтапа","50.00","Сверкасырьябезвыпуска","Поступлениязапасов","Выбытиязапасов","-50.00"),
                    sampleName="materials-march")
                verifyPrintedReport(context,settled,expectedText=listOf("Этапыпроизводства","потеря","57.00","Влияниепотерьнаприбыль","-57.00"),
                    sampleName="materials-april")
                check(loss.inspect(Exchange.read(Exchange.write(loss.exportAll()))).same)
                val profit=profitExample(loss)
                Exchange.checkReport(Exchange.write(profit,true),profit)
                verifyPrintedReport(context,profit,expectedText=listOf("Прибыльпостатьям","Статьи","Подокументам",
                    "2700.00","2200.00","1843.00","1693.00","1743.00","-57.00","-150.00"),sampleName="profit")
            }
            val stages=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {
                stageExports(stages) {index,example->
                    verifyPrintedReport(context,example,index)
                    if(android.os.Build.VERSION.SDK_INT==34)
                        java.io.File(context.cacheDir,"stage-"+index+".xlsx").writeBytes(Exchange.write(example,true))
                }
            } finally {stages.close()}
        }
        else if(!prepaid) System.getenv("FINSTOCK_TEST_XLSX")?.let {java.io.File(it+".report.xlsx").writeBytes(Exchange.write(report,true))}
        val snapshot=db.exportAll()
        val local=db.checkProfile(context,first,last,"FIFO")
        check(local.operations>0 && local.detailRows>0 && local.rows==snapshot.size())
        check(local.bytes in 1..MAX_FILE && local.cells in 1..MAX_CELLS)
        check(db.exportAll().sheets==snapshot.sheets)
        val code=JournalBackup.recoveryCode()
        val copy=FullBackup.seal(snapshot,code)
        if(device) {
            val file=java.io.File(context.filesDir,"control.fsb")
            val recovery=java.io.File(context.filesDir,"qa-recovery.txt")
            val excel=java.io.File(context.filesDir,"control.xlsx")
            val checksum=java.io.File(context.filesDir,"control.sha256")
            if(android.os.Build.VERSION.SDK_INT==34) {
                val payload=emailPayload("qa@example.invalid","2026-03-02",copy)
                java.io.File(context.cacheDir,"control-mail.json").writeBytes(payload)
                checksum.writeText(backupDigest(copy))
                file.writeBytes(copy)
                recovery.writeText(code)
                excel.writeBytes(Exchange.write(snapshot))
            } else {
                check(android.os.Build.VERSION.SDK_INT==36)
                // Separate AVD with no weekly history. Verify the bytes that
                // the offline MIME receiver extracted, before preparing restore.
                val app=context.applicationContext as PilotApplication
                val schedule=app.getSharedPreferences("schedule",Context.MODE_PRIVATE)
                val prior=schedule.all.toMap()
                val original=app.db.exportAll()
                val expected=checksum.readText()
                val key=recovery.readText()
                val review=MailPlan(app).reviewAttachment(file.readBytes(),key,expected)
                check(review.digest==expected && "нет контрольных сумм" in review.message)
                check(schedule.all==prior && app.db.exportAll().sheets==original.sheets)
                val incoming=openBackupFile(file.readBytes(),key,review.digest).snapshot
                val second=FullBackup.seal(incoming,key)
                val refused=runCatching {openBackupFile(second,key,review.digest)}.exceptionOrNull()
                check(refused is ImportIssue && "Выбран другой файл" in refused.detail)
                check(incoming==Exchange.read(excel.readBytes()))
                val testName="restore-"+uid()+".db"
                try {
                    Room.databaseBuilder(context,PilotDb::class.java,testName).build().withDatabase {target->
                        target.replace(target.inspect(incoming))
                        verify(target)
                    }
                    Room.databaseBuilder(context,PilotDb::class.java,testName).build().withDatabase {target->
                        verify(target)
                        check(target.exportAll().sheets==incoming.sheets)
                    }
                } finally {context.deleteDatabase(testName)}
                check(file.delete() && recovery.delete() && excel.delete() && checksum.delete())
            }
        }
        db.close()
        open().withDatabase {reopened->verify(reopened);check(reopened.exportAll()==snapshot)}
        for(s in listOf(Exchange.read(Exchange.write(snapshot)),FullBackup.open(copy,code))) {
            val fresh=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {fresh.replace(fresh.inspect(s));verify(fresh);check(fresh.exportAll()==snapshot)} finally {fresh.close()}
        }
    } finally {db.close();context.deleteDatabase(database)}
}

suspend fun <T> PilotDb.withDatabase(block:suspend (PilotDb)->T):T {
    try {return block(this)} finally {close()}
}

// Stage and service both have the same ID as a manually entered reference.
// Exercise a full round trip while the two-row issue is active and after undo.
internal suspend fun verifyIndependentReturn(context:Context) {
    fun fresh()=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
    val day="2026-04-02"
    val end="2026-04-04"
    suspend fun checkState(db:PilotDb,returned:Boolean) {
        val a=db.analytics()
        check(a.dealMoves("visit",end).isEmpty())
        check(a.sales.stock.active().filter {it.item.variant=="item"}.sumOf {it.quantity.intValueExact()}==
            (if(returned) 7 else 5))
        for(method in methods) {
            check(a.report(day,end,method).net==4300L)
            check(a.materialPeriod(day,end,method).impact.sumKnown()==-5700L)
            val rows=a.stockTurnover(day,end,method).outgoing
            if(returned) check(rows.isEmpty())
            else {
                check(rows.size==2 && rows.all {it.document=="standalone" && it.title.contains("Основание · zero")})
                check(rows.sumKnown()==-200L)
            }
        }
    }
    fresh().withDatabase {source->
        splitLossExample(source)
        source.journal().setup(Profile(),legacyWallets[0])
        source.tradeDao().saveParty(Party("client","Клиент",customer=true))
        val sales=Sales(source)
        sales.create(Deal("visit","client",day,service="Уход"),listOf(Sold("visit","work","1","100","услуга")))
        sales.deliver(Handover("zero","visit",day),emptyMap())
        sales.receipt("client",SettlementInput("",day,10000L,"card"),mapOf("visit" to 10000L))
        val stock=source.stockDao()
        val ids=stock.receive("independent","item","s",day,"",RECEIPT,listOf(Intake("3",300L),Intake("4",400L)))
        stock.issue("standalone","s",day,USE,ids.associateWith {"1"},"zero")
        checkState(source,false)
        val active=source.exportAll()
        val full=Exchange.read(Exchange.write(active))
        fresh().withDatabase {target->
            val initial=target.exportAll()
            val trial=target.inspectFile(context,full)
            check(target.exportAll().sheets==initial.sheets)
            target.replace(trial)
            checkState(target,false)
            val dao=target.stockDao()
            check(ids.all {dao.documents(it).isEmpty()})
            val book=dao.snapshot(target.catalogDao().catalog())
            val review=book.reviewReversal(book.moves.first {it.action=="standalone"})
            check(review.blocked==0 && review.cost==200L)
            dao.reverseIssue("standalone",2,review.movements)
            checkState(target,true)
            val code=JournalBackup.recoveryCode()
            val restored=FullBackup.open(FullBackup.seal(target.exportAll(),code),code)
            fresh().withDatabase {copy->
                copy.replace(copy.inspectFile(context,restored))
                checkState(copy,true)
                check(copy.inspect(restored).same && copy.stockDao().actionRows("reverse/standalone").size==2)
            }
        }
        check(source.exportAll().sheets==active.sheets)
    }
}

internal suspend fun addProfitEntries(db:PilotDb) {
    val journal=db.journal()
    journal.setup(Profile(),legacyWallets[0])
    db.tradeDao().saveParty(Party("client","Покупатель",customer=true))
    val sales=Sales(db)
    val first="2026-03-31"
    val last="2026-04-30"
    val d=Deal("service","client",first,service="Описание визита",direct=10000,freight=40000,compensation=20000)
    sales.create(d,listOf(Sold(d.id,"work","1","2500","услуга")))
    sales.deliver(Handover("served",d.id,first),emptyMap())
    sales.receipt("client",SettlementInput("",first,70000L,"card"),mapOf(d.id to 70000L))
    sales.receipt("client",SettlementInput("",last,200000L,"card"),mapOf(d.id to 200000L))
    journal.commit(Draft(kind=0,wallet="card",amount="300",business=true,day=last,label="Аренда"))
    journal.commit(Draft(kind=1,wallet="card",amount="50",business=false,day=last,label="Подарок"))
    val tax=TaxBook(db)
    val bill=TaxBill("service",1,true,regimes.first(),"Сбор",first,last,last,"",15000L,source="Пример")
    tax.record(bill,emptyList())
    tax.pay(SettlementInput("",last,9000L,"card"),mapOf(bill.id to 9000L))
}

// Add a partially paid service and a tax payment after the two-month loss example.
internal suspend fun profitExample(db:PilotDb):Snapshot {
    addProfitEntries(db)
    val a=db.analytics()
    val report=ProfitExport("2026-04-01","2026-04-30",methods.first(),"","").snapshot(a)
    check(report.table("Итоги").rows.drop(1).map {it[2]}==listOf("2700.00","2200.00","1843.00","1693.00","1743.00"))
    return report
}

// Same three historical valuations on Room under Robolectric and on both Android emulators.
internal suspend fun splitLossExample(db:PilotDb) {
    val day="2026-03-29"
    val issue="2026-03-31"
    val confirmed="2026-04-04"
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
    val dao=db.workshopDao()
    val c=Completion("zero","b",1,confirmed,700,"Причина из будущего",totalLoss=true)
    val inputs=listOf(Usage("zero",raw,"1"))
    suspend fun snapshot()=stock.snapshot(cat.catalog())
    val before=db.exportAll()
    for(bad in listOf("2026-03-28","2026-04-05","2026-02-29")) {
        check(runCatching {work.finish(batch,c,inputs,emptyList(),bad)}.exceptionOrNull() is ProductionIssue)
    }
    check(runCatching {work.finish(batch,c.copy(totalLoss=false),inputs,listOf(OutputPart("item","1")),issue)}
        .exceptionOrNull() is ProductionIssue)
    check(db.exportAll().sheets==before.sheets)
    val review=reviewProduction(batch,c,inputs,emptyList(),dao.plan(batch.id),snapshot(),issue)
    work.confirm(review)
    check(snapshot().on(day).single().quantity.label()=="2")
    check(snapshot().on(issue).single().quantity.label()=="1")
    val unknown=db.analytics()
    check(unknown.pendingMaterials(methods.first(),issue).single().value==null)
    val noPrice=unknown.materialPeriod(issue,confirmed,methods.first())
    check(noPrice.issued.sumKnown()==null && noPrice.confirmed.sumKnown()==null)
    check(noPrice.direct.sumKnown()==700L && noPrice.impact.sumKnown()==null && noPrice.closing.isEmpty())
    check(unknown.report(confirmed,confirmed,methods.first()).net==null)
    db.completeOpeningCost(raw,10000,"Сверено")
    val stats=db.analytics()
    for(method in methods) {
        check(stats.pendingMaterials(method,day).isEmpty())
        val march=stats.report(day,issue,method)
        check(march.inventory.single().value==5000L && march.common.isEmpty() && march.net==0L)
        val info=statementRows(stats,day,issue,method)
        val row=info.table("Сырьё до закрытия этапа").rows.single()
        check(row[0]==issue && row[2]=="50.00" && !row[1].orEmpty().contains(c.note))
        check(info.sheets.none {it.name=="Этапы производства"})
        check(info.table("Сверка сырья без выпуска").rows.map {it[2]}==listOf("0.00","50.00","0.00","50.00"))
        val source=stats.materialPeriod(day,issue,method).closing.single()
        val trace=stats.issueTrace(source,method,issue)
        check(trace.history.size==2 && trace.move.day==issue && trace.selected==5000L)
        check(trace.move.before=="2" && trace.move.after=="1" && trace.move.reference==c.id)
        val after=statementRows(stats,"2026-04-01",confirmed,method)
        check(after.table("Сверка сырья без выпуска").rows.map {it[2]}==
            listOf("50.00","0.00","50.00","0.00","7.00","-57.00"))
        check(stats.pendingMaterials(method,"2026-04-03").single().value==5000L)
        check(stats.pendingMaterials(method,confirmed).isEmpty())
        val april=stats.report("2026-04-01",confirmed,method)
        check(april.common.single().day==confirmed && april.net== -5700L)
        check(stats.report(day,confirmed,method).net== -5700L)
        check(stats.report("2026-04-05","2026-04-30",method).net==0L)
        val audit=stats.stageAudit(c,method,confirmed)
        check(audit.consumptionDay==issue && audit.inputs.single().cost==5000L && audit.total==5700L)
        val summary=statementRows(stats,confirmed,confirmed,method).table("Этапы производства").rows.single()
        check(summary[0]==confirmed && summary[1].orEmpty().contains(lossDates(issue,confirmed)) && summary[2]=="57.00")
    }
}

// The month-end statement is built after April settlement. Both sides have
// debt AND advances in March. Keep this isolated from the transfer profile.
internal suspend fun closingExample(db:PilotDb):Snapshot {
    val feb="2026-02-10"
    val mar="2026-03-03"
    val end="2026-03-31"
    val apr="2026-04-06"
    db.journal().setup(Profile(),Wallet("card","Карта","RUB",1000000L,feb,true))
    db.tradeDao().saveParty(Party("p","Поставщик"))
    db.tradeDao().saveParty(Party("c","Перевозчик"))
    db.tradeDao().saveParty(Party("u","Клиент",supplier=false,customer=true))
    db.catalogDao().seed()
    db.catalogDao().createVariant(Variant("t","tape",1,"Лента","100","шт"),emptyMap())
    db.stockDao().savePlace(Place("s","Склад"))
    val deposit=db.supplierAdvance("p",SettlementInput(SUPPLIER_CASH,feb,70540L,"card"))
    val stock=Purchases(db)
    val line=PurchasePart("t",listOf("5"),50000L,weightKg="1")
    stock.receive(Purchase("stock",1,"p","c","s",mar,8475L),listOf(line))
    stock.receive(Purchase("next",1,"p",null,"s",apr,0L),listOf(line.copy(total=20540L)))
    db.distributeSupplierPayment(deposit,emptyList(),listOf(SupplierShare(deposit,"stock","Товар",50000L),
        SupplierShare(deposit,"next","Товар",20540L)))
    stock.pay("stock",SettlementInput("Доставка",apr,8475L,"card"))
    val sales=Sales(db)
    val advance=sales.receipt("u",SettlementInput("",feb,31350L,"card"),emptyMap())
    val deal=Deal("visit","u",mar,service="Выезд",carrier="Курьер",freight=41575L,compensation=9520L)
    sales.create(deal,listOf(Sold("visit","work","1","806.05","услуга")))
    sales.deliver(Handover("service","visit",mar),emptyMap())
    sales.create(Deal("later","u",apr,service="Монтаж",carrier="Курьер",freight=12340L),listOf(Sold("later","work","1","113.50","услуга")))
    sales.payFreight("visit",SettlementInput(OUTBOUND_FREIGHT,"2026-03-06",10530L,"card"))
    sales.payFreight("visit",SettlementInput(OUTBOUND_FREIGHT,apr,31045L,"card"))
    sales.payFreight("later",SettlementInput(OUTBOUND_FREIGHT,feb,12340L,"card"))
    sales.assign(advance,mapOf("visit" to 20000L,"later" to 11350L))
    sales.receipt("u",SettlementInput("",apr,70125L,"card"),mapOf("visit" to 70125L))
    val tax=TaxBook(db)
    val prior=TaxBill("tax-a",1,true,regimes[0],"Первое",feb,"2026-02-28","2026-03-15",
        "Тест",30000L,source="Пример",confirmed=true)
    val second=prior.copy(id="tax-b",regime=regimes[1],name="Второе",amount=20000L)
    val personal=prior.copy(id="tax-l",business=false,regime=regimes[3],name="Личное",amount=9000L,due=end)
    val later=prior.copy(id="tax-c",name="Следующее",start="2026-04-01",end="2026-04-30",due="2026-05-05",amount=10000L)
    for(b in listOf(prior,second,personal,later)) tax.record(b,emptyList())
    tax.pay(SettlementInput("",mar,33000L,"card"),mapOf(prior.id to 10000L,second.id to 23000L))
    tax.pay(SettlementInput("",mar,1250L,"card"),mapOf(personal.id to 1250L))
    tax.pay(SettlementInput("",mar,4570L,"card"),mapOf(later.id to 4570L))
    tax.pay(SettlementInput("",apr,20000L,"card"),mapOf(prior.id to 20000L))
    val a=db.analytics()
    val report=statementRows(a,end,end,methods.first())
    check(report.table("Налоги на дату").rows.map {it[2]}==listOf(
        "200.00","200.00","0.00","0.00","30.00","45.70",
        "77.50","0.00","77.50","0.00","0.00","0.00"))
    check(report.table("Остатки по налогам").rows.map {it[3]}==listOf("tax-a","tax-b","tax-c","tax-l"))
    check(report.table("Налоги").rows.isEmpty())
    check(statementRows(a,end,end,methods.first(),"u").sheets.none {it.name=="Налоги на дату" || it.name=="Остатки по налогам"})
    check(report.table("Покупатели на дату").rows.map {it[2]}==listOf("701.25","113.50"))
    check(report.table("Закупки на дату").rows.map {it[2]}==listOf("84.75","205.40"))
    check(report.table("Доставка до склада на дату").rows.map {it[2]}==listOf("84.75","0.00","84.75","0.00"))
    check(report.table("Доставка по накладным").rows.single()[3]=="stock")
    val shipping=report.table("Доставка по строкам").rows.single()
    check(shipping[2]=="84.75" && shipping[3]=="stock" && "584,75 ₽/кг" in shipping[1].orEmpty())
    check(report.sheets.none {it.name=="Зачтено до склада"})
    val customer=statementRows(a,end,end,methods.first(),"u")
    check(customer.sheets.none {it.name.startsWith("Доставка ") || it.name=="Зачтено до склада"})
    check(customer.table("Затраты ИП на отправки").rows.single()[2]=="320.55")
    check(report.table("Долги покупателей на дату").rows.single()[3]=="visit")
    check(report.table("Авансы покупателей на дату").rows.single()[3]==advance)
    check(report.table("Долги по закупкам на дату").rows.single()[3]=="stock")
    check(report.table("Предоплаты по закупкам на дату").rows.single()[3]==deposit)
    check(report.table("Отправки на дату").rows.map {it[2]}==listOf("415.75","105.30","310.45","123.40","95.20","320.55"))
    for(by in listOf("Клиент","Город","Канал")) {
        val rows=report.table("Сводка · "+by).rows
        check(rows.all {it[0]==end} && rows.map {it[2]}==listOf("0.00","0.00","0.00","701.25","113.50"))
    }
    val settled=statementRows(a,apr,apr,methods.first())
    check(settled.table("Доставка до склада на дату").rows.map {it[2]}==listOf("84.75","84.75","0.00","0.00"))
    check(settled.table("Зачтено до склада").rows.single()[0]==apr)
    check(settled.table("Налоги на дату").rows.first()[2]=="0.00")
    check(settled.table("Сводка · Клиент").rows.takeLast(2).all {it[2]=="0.00"})
    check(settled.table("Отправки на дату").rows.map {it[2]}==listOf("539.15","539.15","0.00","0.00","95.20","443.95"))
    for(name in listOf("Покупатели на дату","Закупки на дату"))
        check(settled.table(name).rows.map {it[2]}==listOf("0.00","0.00"))
    return report
}

// Only this generated test report may leave the hosted CI sandbox for visual review.
private fun verifyPrintedReport(context:Context,report:Snapshot,stage:Int?=null,balances:Boolean=false,
                                expectedText:List<String> = emptyList(),cards:Boolean=false,sampleName:String="",
                                excludedText:List<String> = emptyList()) {
    val layout=stage==null && !balances && !cards && expectedText.isEmpty()
    val extra=TableData("Проверка переноса",report.table("Итоги").columns,
        listOf(listOf(report.day,"Проверка суммы","-92233720368547758.08","Пример"),
            listOf(report.day,"Без оценки","Нет полной оценки","Пример"),
            listOf(report.day,"Расход 5,73 кг · ".repeat(310)+"КОНЕЦ","125.50","Пример")))
    val file=java.io.File.createTempFile("statement-",".pdf",context.cacheDir)
    try {
        if(layout && android.os.Build.VERSION.SDK_INT>=35) {
            // With a single header line, row 41 would start at 795 pt. Its
            // second line cannot fit, but the whole row fits on page two.
            val rows=listOf(listOf(report.day,"Период","",""))+
                List(40) {listOf(report.day,"Строка","1.00","")}+
                listOf(listOf(report.day,"Начало "+"длинная строка ".repeat(8)+"Конец","765.43",""))
            val table=TableData("Итоги",extra.columns,rows)
            file.writeBytes(printReport(Snapshot(listOf(table),report.day)))
            val input=android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            android.graphics.pdf.PdfRenderer(input).use {pdf->
                check(pdf.pageCount==2)
                for(i in 0..1) pdf.openPage(i).use {page->
                    val text=page.textContents.joinToString("") {it.text}.filterNot {it.isWhitespace()}
                    for(token in listOf("Начало","Конец","765.43")) check((token in text)==(i==1))
                }
            }
        }
        // Keep the stress rows with the monetary tables. Work logs use their own
        // units and start on a new page. Each synthetic journal fits on one page.
        val journal=report.sheets.filter {it.name=="Журнал работ"}
        val money=report.sheets.filterNot {it.name=="Журнал работ"}+if(layout) listOf(extra) else emptyList()
        check(journal.size==if(layout || stage!=null) 1 else 0)
        file.writeBytes(printReport(report.copy(sheets=money+journal)))
        val fd=android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        android.graphics.pdf.PdfRenderer(fd).use {pdf->
            val financialPages=pdf.pageCount-journal.size
            check(financialPages in (if(layout) 2..6 else 1..6)) {"PDF monetary pages "+financialPages+" journal "+journal.size}
            if(layout) println("PASS API "+android.os.Build.VERSION.SDK_INT+
                " PDF pagination: monetary="+financialPages+", journal="+journal.size+", stress repeats=310")
            val bitmap=android.graphics.Bitmap.createBitmap(595,842,android.graphics.Bitmap.Config.ARGB_8888)
            val row=IntArray(bitmap.width)
            val text=StringBuilder()
            try {
                for(i in 0 until pdf.pageCount) pdf.openPage(i).use {page->
                    check(page.width==595 && page.height==842)
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    page.render(bitmap,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    fun ink(first:Int,last:Int,left:Int=0,right:Int=row.lastIndex):Boolean {
                        for(y in first..last) {
                            bitmap.getPixels(row,0,row.size,0,y,row.size,1)
                            if((left..right).any {android.graphics.Color.red(row[it])<160}) return true
                        }
                        return false
                    }
                    check(ink(25,41) && ink(45,82) && !ink(818,840)) {"PDF margins or headings on page "+i}
                    check(!ink(20,817,0,20) && !ink(20,817,575,594)) {"PDF side margins on page "+i}
                    check(!ink(86,815,93,105) && !ink(86,815,435,442)) {"PDF columns overlap on page "+i}
                    if(i==0) check(ink(103,175,450,560))
                    check(ink(86,815))
                    if(android.os.Build.VERSION.SDK_INT>=35) {
                        val pageText=page.textContents.joinToString("") {it.text}
                        text.append(pageText)
                        val body=pageText.filterNot {it.isWhitespace()}
                        if(cards && ("Переводыбезвыписки" in body || "Переводывнеграфика" in body)) {
                            check("Переводыбезвыписки" in body && "Переводывнеграфика" in body)
                            check("Переводыбезпривязки" in body && "Вкладыинакопительныесчета" !in body)
                        }
                        if(i>=financialPages) {
                            check("Журналработ" in body && "Минуты" in body && "Сумма,₽" !in body) {"PDF work units on page "+i}
                        } else check("Журналработ" !in body) {"PDF work rows in money table on page "+i}
                    }
                }
            } finally {bitmap.recycle()}
            if(android.os.Build.VERSION.SDK_INT>=35) {
                val compact=text.filterNot {it.isWhitespace()}.toString()
                val expected=if(cards) listOf("Кредитныекартынадату","Зачисленияповыпискам","сначалавыписки900.00",
                    "позжесрокана19дн.","вденьсрока","RUB","USD","250.00","12.25","Нетданных",
                    "суммынескладывать","срокнеуказан","Графиккредитов","Платежипокредитам",
                    "Переводыбезвыписки","Вневыписок","комиссия1.75RUB","46.25",
                    "Переводывнеграфика","Безпривязки","комиссия2.75RUB","125.25",
                    "пландолга1500.00","планпроцентов50.00","нехваталовсрок900.00",
                    "процентыикомиссии30.00","Процентыпопериодам","планвыплаты180.00",
                    "отклонение-0.20","зачислено2024-02-01","Безподтверждения","Будущийпериод") else if(expectedText.isNotEmpty()) expectedText else if(balances)
                    listOf("Налогинадату","Остаткипоналогам","200.00","77.50","45.70","tax-a","tax-l",
                        "Сводка·Клиент","Сводка·Город","Сводка·Канал","Покупателинадату","Долгипокупателейнадату","Авансыпокупателейнадату",
                        "Закупкинадату","Долгипозакупкамнадату","Предоплатыпозакупкамнадату",
                        "701.25","113.50","84.75","205.40","visit","stock",
                        "Отправкинадату","Осталосьперевозчикам","Предоплатабудущихотправок",
                        "415.75","105.30","310.45","123.40","95.20","320.55",
                        "Доставкадоскладанадату","Доставкапонакладным","Доставкапострокам","584,75","ЗатратыИПнаотправки")
                else if(stage==null)
                    listOf("Чистаяприбыль","750.00","3000.00","6000.00","5,73","КОНЕЦ","нетзаписей","продолжение")
                else listOf("Журналработ","Минуты","Времяуточнить","Нетданных","Этапыпроизводства","Составзатратэтапа","30мин","Выпуск","mix",
                    listOf("63.50","43.50","23.50")[stage],listOf("31.00","21.00","11.00")[stage],
                    listOf("32.50","22.50","12.50")[stage],
                    "Втомчислепотерисырья","1миз3м","ужевключено",
                    listOf("20.00","13.33","6.67")[stage])
                for(hidden in excludedText) check(!compact.contains(hidden,true)) {"Private field in buyer PDF"}
                if(sampleName=="profit") check("Описаниевизита" !in compact)
                if(sampleName=="revenue") {
                    for(hidden in listOf("Второйклиент","Служебнаязаметка","456.78","456,78","307.25","307,25"))
                        check(hidden !in compact) {"Unrelated information in revenue PDF"}
                }
                for(value in expected)
                    check(compact.contains(value)) {"PDF missing "+value}
            }
        }
        if(android.os.Build.VERSION.SDK_INT==34 && sampleName.isNotEmpty()) {
            require(sampleName in listOf("materials-march","materials-april","revenue","profit","stock"))
            file.copyTo(java.io.File(context.cacheDir,sampleName+".pdf"),overwrite=true)
            java.io.File(context.cacheDir,sampleName+".xlsx").writeBytes(Exchange.write(report,true))
        }
        if(android.os.Build.VERSION.SDK_INT==34 && expectedText.isEmpty()) {
            val name=if(cards) "cards.pdf" else if(balances) "balances.pdf" else if(stage==null) "qa-layout.pdf" else "stage-"+stage+".pdf"
            file.copyTo(java.io.File(context.cacheDir,name),overwrite=true)
        }
    } finally {file.delete()}
}

private suspend fun verifyDepositReturn(context:Context) {
    for(capitalise in listOf(false,true)) {
        val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val dao=db.journal()
            val c=Contract("s",1,DEPOSIT,"b","2026-01-30","2026-01-31",
                "30.01.2026 31.01.2026 10",calendar=365,capitalise=capitalise)
            val day="2026-02-01"
            dao.setup(Profile(),Wallet("s","Вклад","RUB",3650000,c.start),Wallet("b","Карта","RUB",0,c.start))
            dao.saveContract(c)
            check(c.closure(dao.ledger(),c.end).unsettled.single().expected==2000L)
            dao.settle("s",1,c.end,day,1980,0,"Сверка")
            val before=dao.ledger()
            check(c.closure(before,c.end).later==day)
            check(runCatching {dao.closeDeposit("s",1,c.end)}.isFailure && dao.ledger()==before)
            val quote=c.closure(before,day)
            check(quote.ready && quote.amount==(if(capitalise) 3651980L else 3650000L))
            dao.closeDeposit("s",1,day,quote)
            val closed=dao.ledger()
            check(closed.balances["s"]==0L && closed.balances["b"]==3651980L)
            check(closed.wallets.single {it.id=="s"}.archived)
            check(dao.commit(requireNotNull(closed.payment("s","CLOSE")).edit(),true))
            check(dao.ledger().balances==before.balances && c.closure(dao.ledger(),day)==quote)
        } finally {db.close()}
    }
}

private suspend fun verifyCardDates(context:Context) {
    val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
    try {
        val dao=db.journal()
        val c=Contract("c",1,CREDIT,"source","2024-01-01","2024-01-31",minimumDue=35000,
            due="2024-02-01",graceAmount=90000,graceDate="2024-02-20")
        dao.setup(Profile(),Wallet("c","Карта","RUB",-90000,c.start,type=CREDIT),
            Wallet("source","Счёт","RUB",120000,c.start))
        dao.saveContract(c)
        dao.settle(c.wallet,1,c.end,c.due,10000,150,"Часть")
        dao.settle(c.wallet,1,c.end+"/2",c.graceDate,80000,0,"Остаток выписки")
        val ledger=dao.ledger()
        val then=ledger.cardCalendar(c.due).single()
        check(then.payments.single().fee==150L && then.payments.single().revision.day==c.due)
        check(then.credited==10000L && then.mandatory.gap==25000L && then.grace.gap==null)
        val now=ledger.cardCalendar(c.graceDate).single()
        check(now.payments.size==2 && now.payments.sumOf {requireNotNull(it.received)}==now.credited)
        check(now.mandatory.remaining==0L && now.mandatory.gap==25000L && now.grace.gap==0L)
        check(!now.needsReview && ledger.balances["source"]==29850L)
        db.catalogDao().seed()
        dao.addWallet(Wallet("usd","Долларовая","USD",0,c.start,type=CREDIT))
        dao.addWallet(Wallet("cash","Наличные","USD",0,c.start))
        dao.saveContract(c.copy(wallet="usd",other="cash",minimumDue=1225,due="",
            graceAmount=null,graceDate=""))
        val cardCredit=Draft(kind=2,wallet="source",target=c.wallet,day="2024-02-18",amount="46,25",fee="1,75")
        check(dao.commit(cardCredit))
        check(dao.commit(Draft(kind=2,wallet="source",target=c.wallet,day="2024-02-21",amount="3")))
        val loan=Contract("loan",1,LOAN,"bank",c.start,"2024-03-31",
            "10.02.2024 1500 50\n31.03.2024 500 10")
        dao.addWallet(Wallet("loan","Учебный кредит","RUB",-200000,c.start,type=LOAN))
        dao.addWallet(Wallet("bank","Погашения","RUB",220000,c.start))
        dao.saveContract(loan)
        suspend fun pay(day:String,principal:Long,fee:Long) {
            val review=loan.loanSchedule(dao.ledger()).first()
            dao.settle(loan.wallet,1,review.key(principal),day,principal,fee,"Часть",reviewedLoan=review)
        }
        pay("2024-02-10",60000,2000)
        pay("2024-02-15",40000,1000)
        pay("2024-02-21",50000,2000)
        val unmatched=Draft(kind=2,wallet="bank",target="loan",amount="125,25",fee="2,75",day="2024-02-19")
        check(dao.commit(unmatched))
        check(dao.commit(Draft(kind=2,wallet="bank",target="loan",amount="7",day="2024-02-21")))
        val savings=Contract("savings",1,SAVINGS,"source","2024-01-30","2024-02-22",
            payoutTerms("30.01.2024 22.02.2024 10",listOf(java.time.LocalDate.parse("2024-01-31"),
                java.time.LocalDate.parse("2024-02-18"))),calendar=365,monthly=false)
        dao.addWallet(Wallet("savings","Накопления","RUB",3650000,savings.start))
        dao.saveContract(savings)
        dao.settle(savings.wallet,1,"2024-01-31","2024-02-01",1980,0,"Сверка")
        dao.settle(savings.wallet,1,"2024-02-18","2024-02-21",18000,0,"")
        val stats=db.analytics()
        val earlier=statementRows(stats,c.due,c.due,methods.first()).table("Кредитные карты на дату")
        val obligations=earlier.rows.filter {it[7]=="c"}
        check(obligations.size==6 && obligations.first()[2]=="100.00")
        check(obligations.none {it[1]=="Для льготы · недоставало в срок"})
        val full=statementRows(stats,c.graceDate,c.graceDate,methods.first())
        val earned=full.table(INTEREST_SHEET).rows
        check(earned.size==3 && earned.map {it[7]}==listOf("20.00","180.00","40.00"))
        check(earned.map {it[2]}==listOf("19.80",null,null) && earned.first()[8]=="-0.20")
        check(earned.drop(1).all {it[9]==null && it[11]==null && it[12]==null})
        val pending=full.table(CARD_UNLINKED).rows.single()
        check(pending.take(8)==listOf("2024-02-18","Вне выписок","46.25","RUB","Карта","Счёт","1.75","RUB"))
        check(pending.drop(8)==listOf(cardCredit.document,"1",c.start,c.wallet,"source",c.graceDate))
        val separate=full.table(BANK_UNLINKED).rows.single()
        check(separate.take(8)==listOf("2024-02-19","Без привязки","125.25","RUB","Учебный кредит","Погашения","2.75","RUB"))
        check(separate[8]==unmatched.document && separate[13]==c.graceDate)
        val plan=full.table(BANK_SCHEDULE).rows
        check(plan.size==2 && plan.first()[2]=="500.00" && plan.first()[10]=="900.00")
        check(plan.last()[10]==null && plan.all {it[11]==null})
        val installments=full.table(BANK_PAYMENTS).rows
        check(installments.map {it[0]}==listOf("2024-02-10","2024-02-15"))
        val days=full.table(CARD_DAYS).rows
        check(days.map {it[0]}==listOf(c.due,c.graceDate))
        check(days.map {it[2]}==listOf("100.00","800.00") && days.map {it[6]}==listOf("100.00","900.00"))
        check(days.first().drop(8)==listOf(null,null))
        check(days.last().drop(8)==listOf("Сумма набрана 20.02.2024 · позже срока на 19 дн.",
            "Сумма набрана 20.02.2024 · в день срока"))
        Exchange.checkReport(Exchange.write(full,true),full)
        verifyPrintedReport(context,full,cards=true)
        if(android.os.Build.VERSION.SDK_INT==34)
            java.io.File(context.cacheDir,"cards.xlsx").writeBytes(Exchange.write(full,true))
    } finally {db.close()}
}

// Same two equal expenses and exchange legs as the public paired.json example.
private suspend fun verifyFinanceCutoff(context:Context) {
    val source="""{"version":2,"accounts":[{"id":11,"name":"Дом","active":1,"currencyId":1,"balance":"10000.0"},
        {"id":12,"name":"Поездки","active":1,"currencyId":2,"balance":"0.0"}],
        "currencies":[{"id":1,"shortName":"руб.","point":0},
        {"id":2,"shortName":"USD","point":2}],
        "categories":[{"id":2,"type":2,"name":"Кафе","parentId":1},
        {"id":1,"type":2,"name":"Еда","parentId":0}],
        "transactions":[{"id":"a","available":1,"source":0,"type":2,"sum":"125.5","date":"1704067200000","categoryId":2,"accountId":11},
        {"id":"b","available":1,"source":0,"type":2,"sum":"125.5","date":"1704067200000","categoryId":2,"accountId":11},
        {"id":"c","available":1,"source":1,"type":2,"sum":"8300.0","date":"1704067200000","accountId":11},
        {"id":"d","available":1,"source":1,"type":1,"sum":"100.0","date":"1704067200000","accountId":12},
        {"id":"x","available":1,"source":1,"type":2,"sum":"2.30","date":"1704153600000","accountId":12},
        {"id":"y","available":1,"source":1,"type":1,"sum":"190.91","date":"1704153600000","accountId":11}],
        "transfers":[{"id":"p","available":1,"transactionIdFrom":"c","transactionIdTo":"d"},
        {"id":"q","available":1,"transactionIdFrom":"x","transactionIdTo":"y"}]}"""
    val selected=org.json.JSONObject(source).apply {
        getJSONArray("transactions").getJSONObject(1).put("date","1704153600000")
    }.toString()
    val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
    try {
        val options=Cutover("2024-01-02",2024,"Склад","Europe/Moscow",emptyMap())
        val first=db.migrate(context,source,true,options)
        db.replace(first.trial)
        val before=db.exportAll()
        val archive=db.sourceDao().rows()
        check(financeChecks(archive).isEmpty())
        val hidden=org.json.JSONObject(source).apply {
            getJSONArray("transactions").getJSONObject(0).put("customTag","sale").put("description","X".repeat(257))
        }
        val hiddenTrial=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
        try {
            val preview=hiddenTrial.migrate(context,hidden.toString(),true,options)
            val checks=financeChecks(preview.archive).associateBy {it.check}
            val extra=checks.getValue(PmCheck.EXTRA).items.keys.single()
            check(extra==checks.getValue(PmCheck.TEXT).items.keys.single())
            check(hiddenTrial.journal().wallets().isEmpty())
        } finally {hiddenTrial.close()}
        val report=compareFinanceSource(archive,selected)
        val zone=java.time.ZoneId.of(options.zone)
        val end=java.time.LocalDate.parse(options.day)
        val early=report.cutoff.onDay(end.minusDays(1),zone)
        check(early.first().delta?.pmMoney()=="125,50" && !early.last().different)
        val late=report.cutoff.onDay(end,zone)
        check(late.first().new?.closing?.pmMoney()=="1639,91" && late.last().new?.closing?.pmMoney()=="97,70")
        check(late.first().delta?.signum()==0 && "Операция ID b" in late.first().details.single())
        check(db.migrate(context,source,true,options).trial.same)
        val missing=before.copy(sheets=before.sheets.map {table->
            if(table.name=="SourceRow") table.copy(rows=table.rows.drop(1)) else table
        })
        val rejected=runCatching {db.inspect(missing)}.exceptionOrNull()
        check(rejected is ImportIssue && "SourceRow" in rejected.detail)
        val note="ПНД белая\n14см45мк 280р/кг 4кг(200м);4кг(200м)"
        val trial=db.migrate(context,note,false,options.copy(place="Тест"))
        val proof=db.checkMigration(context,trial,note,false,options.copy(place="Тест"))
        check(proof.archived==2 && trial.counts.getValue(2).amounts==listOf("4","4"))
        check(db.exportAll().sheets==before.sheets)
    } finally {db.close()}
}

// A single recognized service, an older receipt used in part and a second
// customer deliberately omitted by the report filter.
internal suspend fun customerPaymentsExample(db:PilotDb):Snapshot {
    db.journal().setup(Profile(),legacyWallets[0])
    db.tradeDao().saveParty(Party("one","Первый клиент",customer=true))
    db.tradeDao().saveParty(Party("two","Второй клиент",customer=true))
    val sales=Sales(db)
    val deal=Deal("sale-one","one","2024-01-10",service="Служебная заметка")
    sales.create(deal,listOf(Sold(deal.id,"service","1","900","услуга")))
    sales.deliver(Handover("handed",deal.id,deal.day),emptyMap())
    sales.receipt("one",SettlementInput("",deal.day,45678L,"card"),mapOf(deal.id to 20000L))
    sales.receipt("two",SettlementInput("","2024-02-03",30725L,"card"),emptyMap())
    sales.receipt("one",SettlementInput("","2024-02-04",75000L,"card"),mapOf(deal.id to 70000L))
    val report=RevenueExport("2024-02-01","2024-02-29",methods.first(),"one","Первый клиент").snapshot(db.analytics())
    check(report.table("Итоги").rows.drop(1).map {it[2]}==listOf("750.00","50.00","200.00","900.00","900.00"))
    check(report.table("Доли по сделкам").rows.map {it[2]}==listOf("200.00","700.00"))
    return report
}

internal suspend fun stockPiecesExample(db:PilotDb):Snapshot {
    db.journal().setup(Profile(),legacyWallets[0])
    val cat=db.catalogDao()
    cat.seed()
    cat.addUnit(Measure("мг","Масса","0.000001",0))
    val card=Variant("film","film",1,"Плёнка","0,000295","мг")
    cat.createVariant(card,mapOf("material" to "ПВД","width" to "18","gauge" to "75"))
    val stock=db.stockDao()
    stock.savePlace(Place("s","Цех"))
    stock.savePlace(Place("h","Другой склад"))
    val from="2026-03-01"
    val end="2026-03-31"
    val length=LengthResult(number("4"),number("80"),null,"Замер")
    val pair=stock.receive("in","film","s","2026-02-28","",START_STOCK,
        listOf(Intake("4",40000,length),Intake("4",40000,length)))
    stock.receive("other","film","h",from,"",START_STOCK,listOf(Intake("3")))
    stock.issue("cut","s",end,USE,mapOf(pair.first() to "1.5"))
    val model=db.analytics()
    val report=stockStatement(model,StockExport(from,end,methods.first(),"s","Цех","По сумме"))
    val pieces=report.table(STOCK_PIECES).rows
    check(pieces.size==2 && pieces.map {it[4]}.toSet()==pair.toSet() && pieces.all {it[7]=="0.000295" && it[8]=="мг"})
    check(report.table("Итоги").rows[1][2]=="650.00")
    val units=requireNotNull(cat.catalog().priceUnits(card))
    check(units.total(number("6.5"),card.price)==191750L)
    return report
}
