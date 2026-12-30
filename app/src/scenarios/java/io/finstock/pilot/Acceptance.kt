package io.finstock.pilot

import android.content.Context
import androidx.room.Room

/** Full reference scenario with synthetic values only. Compiled into test targets. */
suspend fun acceptance(context:Context,device:Boolean) {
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
        check(a.sales.data.credits.size==2 && a.results.values.single().due==0L)
        for(method in methods) {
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
        sales.deliver(Handover("ship","d",first,"s"),bags.associate {it.item.id to it.quantity.label()})
        sales.receipt("buyer",pay(200000),mapOf("d" to 200000L))
        val r=db.salesState().result(d)
        check(balance()==4800000L && r.due==400000L && r.expected==400000L && r.earned==null)
        check(db.analytics().report(first,last,methods[0]).gross==0L)
        sales.receipt("buyer",pay(400000),mapOf("d" to 400000L))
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
        check(report.table("Итоги").rows.single {it[1]=="Чистая прибыль"}[2]=="3000.00")
        check(report.table("Итоги").rows.single {it[1]?.startsWith("После налогов за час")==true}[2]=="750.00")
        check(report.table("Состав чистой прибыли").rows.map {it[2]}==listOf("4000.00","-800.00","-200.00"))
        check(report.table("Прибыль по месяцам").rows.map {it[2]}==listOf("4000.00","3200.00","3000.00"))
        if(device) {
            verifyPrintedReport(context,report)
            val stages=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {
                stageExports(stages) {index,example->
                    verifyPrintedReport(context,example,index)
                    if(android.os.Build.VERSION.SDK_INT==34)
                        java.io.File(context.cacheDir,"stage-"+index+".xlsx").writeBytes(Exchange.write(example,true))
                }
            } finally {stages.close()}
        }
        else System.getenv("FINSTOCK_TEST_XLSX")?.let {java.io.File(it+".report.xlsx").writeBytes(Exchange.write(report,true))}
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
            if(android.os.Build.VERSION.SDK_INT==34) {
                file.writeBytes(copy)
                recovery.writeText(code)
                excel.writeBytes(Exchange.write(snapshot))
            } else {
                check(android.os.Build.VERSION.SDK_INT==36)
                val incoming=FullBackup.open(file.readBytes(),recovery.readText())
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
                check(file.delete() && recovery.delete() && excel.delete())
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

// Only this generated test report may leave the hosted CI sandbox for visual review.
private fun verifyPrintedReport(context:Context,report:Snapshot,stage:Int?=null) {
    val extra=TableData("Проверка переноса",report.table("Итоги").columns,
        listOf(listOf(report.day,"Проверка суммы","-92233720368547758.08","Пример"),
            listOf(report.day,"Без оценки","Нет полной оценки","Пример"),
            listOf(report.day,"Расход 5,73 кг · ".repeat(310)+"КОНЕЦ","125.50","Пример")))
    val file=java.io.File.createTempFile("statement-",".pdf",context.cacheDir)
    try {
        file.writeBytes(printReport(if(stage==null) report.copy(sheets=report.sheets+extra) else report))
        val fd=android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        android.graphics.pdf.PdfRenderer(fd).use {pdf->
            check(pdf.pageCount in (if(stage==null) 2..6 else 1..6))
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
                    if(android.os.Build.VERSION.SDK_INT>=35) page.textContents.forEach {text.append(it.text)}
                }
            } finally {bitmap.recycle()}
            if(android.os.Build.VERSION.SDK_INT>=35) {
                val compact=text.filterNot {it.isWhitespace()}.toString()
                val expected=if(stage==null)
                    listOf("Чистаяприбыль","750.00","3000.00","6000.00","5,73","КОНЕЦ","нетзаписей","продолжение")
                else listOf("Этапыпроизводства","Составзатратэтапа","30мин","Выпуск","mix",
                    listOf("63.50","43.50","23.50")[stage],listOf("31.00","21.00","11.00")[stage],
                    listOf("32.50","22.50","12.50")[stage],
                    "Втомчислепотерисырья","1миз3м","ужевключено",
                    listOf("20.00","13.33","6.67")[stage])
                for(value in expected)
                    check(compact.contains(value)) {"PDF missing "+value}
            }
        }
        if(android.os.Build.VERSION.SDK_INT==34) {
            val name=if(stage==null) "qa-layout.pdf" else "stage-"+stage+".pdf"
            file.copyTo(java.io.File(context.cacheDir,name),overwrite=true)
        }
    } finally {file.delete()}
}
