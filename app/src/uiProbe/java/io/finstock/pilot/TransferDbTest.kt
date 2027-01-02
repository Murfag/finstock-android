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
class TransferDbTest {
    @Test fun readableReportKeepsFormulasAsTextAndRawWorkbookUnstyled() {
        val row=listOf("2026-03-01","=4+5","-15.32","011")
        val data=Snapshot(listOf(TableData("Проверка",listOf("Дата","Статья","Сумма, ₽","Документ"),listOf(row))))
        fun parts(report:Boolean)=java.util.zip.ZipInputStream(Exchange.write(data,report).inputStream()).use {zip->
            buildMap<String,String> {
                while(true) {
                    val current=zip.nextEntry ?: break
                    put(current.name,zip.readBytes().decodeToString())
                }
            }
        }
        val export=parts(true)
        val xml=export.getValue("xl/worksheets/sheet2.xml")
        check("xl/styles.xml" in export && "rStyle" in export.getValue("xl/_rels/workbook.xml.rels"))
        check("state=\"frozen\"" in xml && "autoFilter ref=\"A1:D2\"" in xml)
        check(">=4+5</t>" in xml && "<f>" !in xml && "<v>-15.32</v>" in xml)
        val full=parts(false)
        check("xl/styles.xml" !in full && "<autoFilter" !in full.getValue("xl/worksheets/sheet2.xml"))
        check(Exchange.read(Exchange.write(data))==data)
    }
    @Test fun compareReportChecksNumericTypeTextIdAndBlankWithoutImport() {
        val values=listOf("2026-03-01","=2+3","-15.30","0011","")
        val table=TableData("Долги",listOf("Дата","Статья","Сумма, ₽","Документ","Примечание"),listOf(values))
        val snap=Snapshot(listOf(table),"2026-04-01")
        val source=Exchange.write(snap,true)
        fun edit(before:String,after:String):ByteArray {
            val out=java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(out).use {dest->
                java.util.zip.ZipInputStream(source.inputStream()).use {src->
                    while(true) {
                        val entry=src.nextEntry ?: break
                        dest.putNextEntry(java.util.zip.ZipEntry(entry.name))
                        val xml=src.readBytes().decodeToString()
                        if(entry.name=="xl/worksheets/sheet2.xml") {
                            check(before in xml)
                            dest.write(xml.replace(before,after).encodeToByteArray())
                        } else dest.write(xml.encodeToByteArray())
                        dest.closeEntry()
                    }
                }
            }
            return out.toByteArray()
        }
        fun reject(bytes:ByteArray,where:String) {
            val error=runCatching {Exchange.checkReport(bytes,snap)}.exceptionOrNull()
            check(error is ImportIssue && where in error.detail) {error.toString()}
        }
        check(Exchange.checkReport(source,snap.copy(day="2026-04-03")).contains("2026-04-01"))
        Exchange.checkReport(edit("<v>-15.30</v>","<v>-15.3</v>"),snap)
        Exchange.checkReport(edit("<v>-15.30</v>","<v>-1.53E+01</v>"),snap)
        reject(edit("<v>-15.30</v>","<v>-1.531e1</v>"),"Долги · C2")
        reject(edit("<v>-15.30</v>","<v>-1.53E999</v>"),"Долги · C2")
        Exchange.checkReport(edit("""<c r="E2" s="2" t="inlineStr"><is><t xml:space="preserve"></t></is></c>""",""),snap)
        reject(edit("<v>-15.30</v>","<v>-15.31</v>"),"Долги · C2")
        reject(edit("""t="n"><v>-15.30</v>""","""t="inlineStr"><is><t>-15.30</t></is>"""),"ожидается число")
        reject(edit(">0011</t>",">11</t>"),"Долги · D2")
        reject(edit("<v>-15.30</v>","<f>3-18.30</f><v>-15.30</v>"),"формулы")
        reject(Exchange.write(snap),"нужен отчёт")
        check(runCatching {Exchange.read(source)}.exceptionOrNull() is ImportIssue)
        check(Exchange.read(Exchange.write(snap))==snap)
    }

    @Test fun compareReportChecksMinutesFilterAndColumnOrder() {
        val sheet=TableData("Журнал работ",listOf("Дата","Минуты","Код записи"),
            listOf(listOf("2026-03-05","30","0001"),listOf("2026-03-06",null,"0002")))
        val snap=Snapshot(listOf(sheet))
        val bytes=Exchange.write(snap,true)
        check(Exchange.checkReport(bytes,snap).contains("строк 2"))
        fun mismatch(other:TableData,detail:String) {
            val error=runCatching {Exchange.checkReport(bytes,Snapshot(listOf(other)))}.exceptionOrNull()
            check(error is ImportIssue && detail in error.detail)
        }
        mismatch(sheet.copy(rows=sheet.rows.take(1)),"в журнале строк 1")
        mismatch(sheet.copy(rows=sheet.rows.reversed()),"A2")
        mismatch(sheet.copy(columns=sheet.columns.reversed()),"A1")
        mismatch(sheet.copy(rows=sheet.rows.map {listOf(it[0],"30",it[2])}),"B3")
        mismatch(sheet.copy(name="Итоги"),"ожидается Итоги")
    }

    @Test fun plannedTransfersValidateCurrencyDateAndOriginalRevision()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val j=db.journal()
            val day="2026-04-04"
            j.setup(Profile(),Wallet("card","Карта","RUB",1000000,day),Wallet("usd","Наличные","USD",0,day))
            j.saveCategory(Category("food",0,"Питание"))
            j.saveCategory(Category("salary",1,"Оклад"))
            j.saveLimit(SpendingLimit("l","Обеды",day,"2026-04-30","RUB",5000,"food",false))
            j.saveGoal(Goal("g","Отпуск","2026-04","USD",20000))
            check(j.commit(Draft(action="fx",day=day,kind=2,wallet="card",target="usd",amount="8300",rate="83")))
            j.contribute("linked","g","",0,"fx")
            j.contribute("cash","g",day,2500,null)
            val transfer=j.history("fx").first()
            check(j.commit(transfer.edit().copy(day="2026-05-01")))
            val ledger=j.ledger()
            check(ledger.plans.progress(ledger.plans.goals.single(),ledger).sumOf {it.second}==2500L)
            val snapshot=db.exportAll()
            check(db.inspect(snapshot).same)
            suspend fun reject(sheet:String,field:String,value:String,n:Int=0) {
                val damaged=snapshot.copy(sheets=snapshot.sheets.map { t->
                    if(t.name!=sheet) t else t.copy(rows=t.rows.mapIndexed { i,r ->
                        if(i!=n) r else r.toMutableList().apply { set(t.columns.indexOf(field),value) }
                    })
                })
                val fail=runCatching {db.inspect(damaged)}.exceptionOrNull()
                check(fail is ImportIssue && "$sheet · строка ${n+2} · $field" in fail.detail) {"$sheet $field $fail"}
                check(snapshot==db.exportAll())
            }
            reject("Wallet","name","карта",1)
            reject("Wallet","openingRub","190")
            reject("Wallet","business","2")
            reject("Revision","categoryId","salary")
            reject("Revision","rate","85")
            reject("Revision","incomeRub","5",1)
            reject("SpendingLimit","end","2026-04-03")
            reject("SpendingLimit","amount","-1")
            reject("SpendingLimit","categoryId","salary")
            reject("Goal","currency","EUR")
            reject("Goal","month","2026-13")
            reject("Contribution","amount","12")
            reject("Contribution","day","2026-05-01",1)
            reject("Contribution","amount","0",1)
            reject("Contribution","day","2026-04-05")
        }
    }
    @Test fun noSpaceBeforeAndDuringWritePreservesLastGoodCopy() {
        val dir=java.io.File(RuntimeEnvironment.getApplication().cacheDir,uid())
        check(dir.mkdirs())
        try {
            val file=java.io.File(dir,"weekly.fsb")
            val original=byteArrayOf(1,2,3)
            val next=ByteArray(2048){it.toByte()}
            saveWeekly(file,original)
            val failures=listOf(
                runCatching {saveWeekly(file,next,2047)}.exceptionOrNull(),
                runCatching {saveWeekly(file,next,4096) {out,data->
                    out.write(data,0,50)
                    throw java.io.IOException("write",java.io.IOException("ENOSPC"))
                }}.exceptionOrNull())
            for(error in failures) {
                check(error is java.io.IOException && error.storageMessage("").contains("Недостаточно места"))
            }
            check(file.readBytes().contentEquals(original) && dir.listFiles()!!.size==1)
            check(runCatching {saveWeekly(file,next,4096) {out,_->out.write(5)}}.isFailure)
            check(file.readBytes().contentEquals(original))
            check(runCatching {saveWeekly(file,next,4096) {out,data->out.write(ByteArray(data.size))}}.isFailure)
            check(file.readBytes().contentEquals(original) && dir.listFiles()!!.size==1)
            check(!java.io.IOException("file missing").storageMessage("Ошибка").contains("места"))
            java.io.File(dir,"weekly.fsb.new").writeBytes(byteArrayOf(5))
            saveWeekly(file,next)
            check(file.readBytes().contentEquals(next) && dir.listFiles()!!.size==1)
        } finally {dir.deleteRecursively()}
    }

    @Test fun oldAlarmsAreRetiredOnlyAfterSuccessfulReplacement()=runBlocking {
        fun open()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val src=open()
        val dst=open()
        try {
            val now=java.time.LocalDateTime.now()
            suspend fun fill(db:PilotDb,items:List<Pair<String,Int>>) {
                db.journal().setup(Profile(),legacyWallets[0],legacyWallets[1])
                db.catalogDao().seed()
                db.tradeDao().saveParty(Party("client","Проверка",customer=true))
                val sales=Sales(db)
                for((id,days) in items) {
                    val d=Deal(id,"client","2026-03-01",service="Работа")
                    sales.create(d,listOf(Sold(id,"service","1","2500","услуга")))
                    sales.setNotice(DueNotice(id,now.plusDays(days.toLong()).toString(),"Тест",id=="closed"))
                }
            }
            fill(dst,listOf("old" to 3,"move" to 2))
            fill(src,listOf("past" to -1,"closed" to 4,"move" to 5,"next" to 6))
            val trial=dst.inspect(src.exportAll())
            val calls=mutableListOf<DueNotice>()
            dst.tradeDao().saveParty(Party("other","Новый"))
            check(runCatching {dst.restoreWithNotices(trial) {calls.add(it)}}.isFailure)
            check(calls.isEmpty())
            val fresh=dst.inspect(trial.next)
            val errors=dst.restoreWithNotices(fresh) {
                calls.add(it)
                if(it.deal=="move") error("Synthetic alarm failure")
            }
            check(errors==1 && calls.size==5)
            check(calls.filter {it.closed}.map {it.deal}.toSet()==setOf("old","past","closed"))
            check(calls.single {it.deal=="move"}.due==now.plusDays(5).toString())
            check(dst.exportAll().sheets==trial.next.sheets)
            val same=dst.inspect(trial.next)
            check(dst.restoreWithNotices(same) {calls.add(it)}==0 && calls.size==5)
        } finally {src.close();dst.close()}
    }

    @Test fun transferAllAndRollback()=runBlocking {
        fun open()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=open()
        val target=open()
        try {
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            db.catalogDao().seed()
            db.tradeDao().saveParty(Party("client","=1+2",note="Тест & <кириллица>\n00045",customer=true))
            val d=Deal("d","client","2026-03-01",service="Работа")
            val sales=Sales(db)
            sales.create(d,listOf(Sold("d","service","1","2500","услуга")))
            sales.deliver(Handover("done","d",d.day),emptyMap())
            sales.receipt("client",SettlementInput("",d.day,250000,"card"),mapOf("d" to 250000L))
            val snapshot=db.exportAll()
            val bytes=Exchange.write(snapshot)
            System.getenv("FINSTOCK_TEST_XLSX")?.let {java.io.File(it).writeBytes(bytes)}
            check(Exchange.read(bytes)==snapshot)
            val code=JournalBackup.recoveryCode()
            val cipher=FullBackup.seal(snapshot,code)
            check(runCatching {FullBackup.open(cipher,JournalBackup.recoveryCode())}.isFailure)
            val restored=FullBackup.open(cipher,code)
            cipher[cipher.lastIndex]=(cipher.last()+1).toByte()
            check(runCatching {FullBackup.open(cipher,code)}.isFailure)
            val empty=target.exportAll()
            val trial=target.inspect(restored)
            check(!trial.same && target.exportAll()==empty)
            target.replace(trial)
            check(target.exportAll()==snapshot)
            check(target.analytics().report(d.day,d.day,methods.first()).net==250000L)
            val twice=target.inspect(restored)
            check(twice.same)
            target.replace(twice)
            check(target.exportAll()==snapshot)
            val broken=snapshot.copy(sheets=snapshot.sheets.map {if(it.name=="Wallet") it.copy(rows=emptyList()) else it})
            check(runCatching {target.inspect(broken)}.isFailure)
            check(target.exportAll()==snapshot)
            target.tradeDao().saveParty(Party("other","Новый"))
            check(runCatching {target.replace(twice)}.isFailure)
        } finally {db.close();target.close()}
    }
    @Test fun bankAndTaxHistoryReferencesSurviveCorrectionsButRejectForgedLinks()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val j=db.journal()
            val first="2026-01-30"
            val day="2026-01-31"
            j.setup(Profile(),Wallet("card","Карта","RUB",100000L,first),Wallet("s","Вклад","RUB",3650000L,first))
            j.saveContract(Contract("s",1,DEPOSIT,"card",first,day,"30.01.2026 31.01.2026 10",calendar=365))
            j.settle("s",1,day,day,2000,0,"")
            val original=j.ledger().payment("s",day)!!
            val taxes=TaxBook(db)
            val h=TaxBill("tax",1,false,regimes[3],"Выписка",first,day,day,"",100L,source="Пример")
            val item=TaxBasis(h.id,1,original.revision.document,1,2000L,true,"Выписка")
            taxes.record(h,listOf(item))
            taxes.record(h.copy(version=2,reason="Исправление",adjustment=110),listOf(item.copy(version=2)))
            taxes.pay(SettlementInput("Налог",day,110,"card"),mapOf("tax" to 110L))
            check(j.commit(original.edit().copy(amount="19",note="Уточнение")))
            check(db.taxes().stale(h))
            j.closeDeposit("s",1,day)
            j.saveCategory(Category("a",0,"Дом"))
            j.saveCategory(Category("b",0,"Свет","a"))
            val snapshot=db.exportAll()
            check(db.inspect(snapshot).same)
            suspend fun reject(name:String,column:String,value:String,number:Int=0) {
                val damaged=snapshot.copy(sheets=snapshot.sheets.map {t ->
                    if(t.name!=name) t else t.copy(rows=t.rows.mapIndexed {n,row->
                        if(n!=number) row else row.toMutableList().apply {set(t.columns.indexOf(column),value)}
                    })
                })
                val error=runCatching {db.inspect(damaged)}.exceptionOrNull()
                check(error is ImportIssue && name in error.detail) {"$name $column · $error"}
                check(snapshot==db.exportAll())
            }
            reject("Contract","version","3")
            reject("Contract","terms","30.01.2026 30.01.2026 10")
            reject("Settlement","version","3")
            reject("Settlement","actual","88")
            reject("Settlement","day","2026-02-01")
            reject("TaxBill","source","")
            reject("TaxBill","due","2026-02-30")
            reject("TaxBill","rule","Другой расчёт")
            reject("TaxBasis","revision","7")
            reject("TaxBasis","amount","2001")
            reject("TaxPayment","amount","111")
            reject("Category","kind","1",1)
            reject("Revision","day","2026-02-30")
        }
    }

    @Test fun isolatedPreviewNeverRewritesTheActiveProfile()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build().withDatabase { db->
            val journal=db.journal()
            journal.setup(Profile(),Wallet("one","Один","RUB",100000L,"2026-01-01"),Wallet("two","Два","RUB",0,"2026-01-01"))
            val incoming=db.exportAll()
            journal.changeWallet("two","Второй",false)
            val snapshot=db.exportAll()
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER rejectDelete BEFORE DELETE ON Wallet BEGIN SELECT RAISE(ABORT,'Active wallet'); END")
            val view=db.inspectFile(ctx,incoming)
            check(view.changes==1 && view.additions==0 && view.deletions==0 && view.needsBackup)
            check(view.matched==snapshot.size()-1)
            val damaged=incoming.copy(sheets=incoming.sheets.map { t->
                if(t.name!="Wallet") t else t.copy(rows=t.rows.map { row->
                    row.toMutableList().apply { set(t.columns.indexOf("profile"),"97") }
                })
            })
            val error=runCatching {db.inspectFile(ctx,damaged)}.exceptionOrNull()
            check(error is ImportIssue && "Wallet · строка" in error.detail && "profile" in error.detail)
            check(snapshot==db.exportAll())
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER rejectDelete")
            journal.changeWallet("two","Уточнено",false)
            check(runCatching {db.replace(view)}.exceptionOrNull() is ImportIssue)
        }
    }

    @Test fun previewReportsAllChangesAndDistinguishesLiteralTextFromNull() {
        val headers=listOf("key","version","value")
        val prefix="Заметка ".repeat(18)
        val old=TableData("Sample",headers,(1..14).map { listOf("a",it.toString(),prefix+"раньше") })
        val new=old.copy(rows=old.rows.take(13).reversed().mapIndexed {i,r->
            if(i==0) r else r.take(2)+listOf(prefix+"теперь")
        } + listOf(listOf("b","1","")))
        val table=TableReview(old,new,listOf(0,1))
        val preview=TransferPreview(Snapshot(listOf(old)),Snapshot(listOf(new)),listOf(table))
        check(preview.changes==12 && preview.additions==1 && preview.deletions==1 && preview.matched==1)
        check(table.orderChanged && table.previousRow(12)==0 && table.removed.single()==13)
        check(table.fields(table.changed.last(),false).single().endsWith("теперь»"))
        check(table.fields(table.added.single(),false).last().endsWith("Пустая строка"))
        check(listOf(null,"","∅","Нет значения","Пустая строка").map(::reviewText).distinct().size==5)
        val reordered=TableReview(old,old.copy(rows=old.rows.reversed()),listOf(0,1))
        check(reordered.matched==14 && reordered.different && reordered.changed.isEmpty())
    }

    @Test fun brokenTransferAndCrossSheetConflicts()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val journal=db.journal()
            journal.setup(Profile(),Wallet("one","Один","RUB",100000L,"2026-01-01"),Wallet("two","Два","RUB",0,"2026-01-01"))
            journal.commit(Draft(wallet="one",target="two",amount="100",day="2026-03-01",kind=2))
            val original=db.exportAll()
            val invalid=original.copy(sheets=original.sheets.map {sheet->
                if(sheet.name!="Movement") sheet else sheet.copy(rows=sheet.rows.map {row->
                    if(row[sheet.columns.indexOf("leg")]!="1") row else row.toMutableList().apply {set(sheet.columns.indexOf("amount"),"9900")}
                })
            })
            check(runCatching {db.inspect(invalid)}.exceptionOrNull() is ImportIssue)
            check(original==db.exportAll())
            for((field,value) in listOf("version" to "2","day" to "2025-12-31","voided" to "1")) {
                val damaged=original.copy(sheets=original.sheets.map {t->
                    if(t.name!="Revision") t else t.copy(rows=t.rows.map {row->
                        row.toMutableList().apply {set(t.columns.indexOf(field),value)}
                    })
                })
                val error=runCatching {db.inspect(damaged)}.exceptionOrNull()
                check(error is ImportIssue && field in error.detail)
                check(original==db.exportAll())
            }
            journal.changeWallet("two","Второй",false)
            val change=db.inspect(original).reviews.single {it.name=="Wallet"}
            check(change.fields(change.changed.single(),false).any {"«Второй» → «Два»" in it})
        }
    }
    @Test fun streamedWorksheetsRejectBrokenUtf8AndDeclarationsAcrossBufferBoundaries() {
        fun read(bytes:ByteArray) {
            val stream=object:java.io.ByteArrayInputStream(bytes) {
                override fun read(dst:ByteArray,off:Int,len:Int)=super.read(dst,off,minOf(len,1))
            }
            val parser=Exchange.sheetParser(stream)
            while(parser.next()!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT) Unit
        }
        read("<data>Кириллица &amp; 123</data>".toByteArray())
        check(runCatching {read("<data><!-- x --></data>".toByteArray())}.isFailure)
        check(runCatching {read("<data>".toByteArray()+byteArrayOf(-1)+"</data>".toByteArray())}.isFailure)
    }

    @Test fun exchangePreservesEmptyStringsAndLiteralMarkers() {
        val fields=listOf(null, "", "∅", "∅∅", "∅1", "⌀", " ", "∅∅∅", "0", "=1+2", null)
        val table=TableData("Sample",fields.indices.map {"x"+it},listOf(fields))
        val data=Snapshot(listOf(table),"2026-03-01")
        check(Exchange.read(Exchange.write(data))==data)
    }

    @Test fun independentEditors() {
        fun fixture(name:String):Snapshot {
            val file=java.io.File("src/test/resources/editor/"+name+".xlsx")
            val local=if(file.exists()) file else java.io.File("app",file.path)
            return Exchange.read(local.readBytes())
        }
        val table=TableData("Sample",listOf("id","value","third","last"),
            listOf(listOf("001",null,"Пример & <A>",null),listOf("002","А\nБ","12550","")))
        check(fixture("inline").table("Sample")==table)
        check(fixture("shared").table("Sample")==table)
        check(fixture("calc").table("Sample")==table)
        check(runCatching {fixture("formula")}.exceptionOrNull() is ImportIssue)
        val base=System.getenv("FINSTOCK_TEST_XLSX")?.removeSuffix(".xlsx") ?: return
        val source=java.io.File(base+".source.xlsx")
        if(!source.exists()) return
        val expected=Exchange.read(source.readBytes())
        val formats = mutableListOf("openpyxl","shared")
        if(java.io.File(base+".calc.xlsx").exists()) formats.add("calc")
        for(format in formats) {
            val actual=Exchange.read(java.io.File(base+"."+format+".xlsx").readBytes())
            check(actual==expected) {actual.sheets.zip(expected.sheets).filter {it.first!=it.second}.map {it.first.name}.toString()}
        }
    }

    @Test fun migrateEncryptedVersions12To16()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val snapshot=fresh().withDatabase { db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            j.commit(Draft(kind=0,wallet="card",amount="15.99",label="Кофе"))
            db.tradeDao().saveParty(Party("client","Проверка",note="Длинная запись ".repeat(120)))
            db.exportAll()
        }
        for(format in listOf("12.1","13.1","14.1","15.1","16.1","16.2")) {
        val version=format.substringBefore('.').toInt()
        val prior=snapshot.sheets.filterNot {
            it.name=="TaxAllocationChange" || (version<15 && it.name in listOf("TaxScope","TaxBinding")) ||
                (version<=13 && it.name=="SupplierShare") || (version==12 && it.name=="SourceRow")
        }.map {t->if(version<16 && t.name=="TradeLink") t.copy(columns=t.columns.dropLast(1),rows=t.rows.map {it.dropLast(1)}) else t}
        val workbook=Exchange.write(snapshot.copy(sheets=prior))
        val old=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(old).use {zip->
            java.util.zip.ZipInputStream(workbook.inputStream()).use {source->
                while(true) {
                    val entry=source.nextEntry ?: break
                    zip.putNextEntry(java.util.zip.ZipEntry(entry.name))
                    if(entry.name.startsWith("xl/worksheets/"))
                        zip.write(source.readBytes().decodeToString().replace("FinStock-17.1","FinStock-$format")
                            .let {if(format=="16.2") it else it.replace(">∅</t>","></t>")}.toByteArray())
                    else source.copyTo(zip)
                    zip.closeEntry()
                }
            }
        }
        val code=JournalBackup.recoveryCode()
        val header="FinStock:full:1\n".toByteArray()
        val aes=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(javax.crypto.Cipher.ENCRYPT_MODE,javax.crypto.spec.SecretKeySpec(java.util.Base64.getUrlDecoder().decode(code),"AES"))
        aes.updateAAD(header)
        val file=header+aes.iv+aes.doFinal(old.toByteArray())
        val migrated=FullBackup.open(file,code)
        check(migrated==snapshot && migrated.table("SourceRow").rows.isEmpty())
        fresh().withDatabase { target->
            target.replace(target.inspect(migrated))
            check(target.exportAll().sheets==snapshot.sheets)
            check(target.journal().ledger().balances["card"]==998401L)
        }
        }
    }
    @Test fun requireTheOriginalInvoiceForLinkedReceiptsAndAcceptIndependentIntake()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val day="2026-03-09"
            val c=db.catalogDao()
            c.seed()
            c.createVariant(Variant("v","tape",1,"Лента","20","шт"),emptyMap())
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            db.tradeDao().saveParty(Party("p","Поставщик"))
            stock.receive("manual","v","s",day,"",RECEIPT,listOf(Intake("1",100L)))
            check(db.inspect(db.exportAll()).same)
            Purchases(db).receive(Purchase("b",1,"p",null,"s",day,0L),listOf(PurchasePart("v",listOf("2"),200L)))
            val snapshot=db.exportAll()
            check(db.inspect(Exchange.read(Exchange.write(snapshot))).same)
            val orphan=snapshot.copy(sheets=snapshot.sheets.map {
                if(it.name=="Purchase" || it.name=="PurchaseLine") it.copy(rows=emptyList()) else it
            })
            val cause=runCatching {db.inspect(Exchange.read(Exchange.write(orphan)))}.exceptionOrNull()
            check(cause is ImportIssue && "StockMove · строка 3 · reference" in cause.detail) {cause.toString()}
            check(db.exportAll().sheets==snapshot.sheets)
        }
    }

    @Test fun standaloneReferencesSurviveEncryptedRestoreAndDoNotLinkToStagesOrServices()=runBlocking {
        verifyIndependentReturn(RuntimeEnvironment.getApplication())
    }

    @Test fun rejectChangedReceiptAndFreightAcrossVersions()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            db.journal().setup(Profile(),legacyWallets[0])
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            db.stockDao().savePlace(Place("s","Ангар"))
            db.tradeDao().saveParty(Party("p","Поставщик"))
            val purchases=Purchases(db)
            val h=Purchase("b",1,"p","p","s","2026-03-08",10001L)
            val lines=listOf(PurchasePart("v",listOf("1","2"),30000),PurchasePart("v",listOf("7"),70000))
            purchases.receive(h,lines)
            purchases.revise("b",1,listOf(33000L,77000L),listOf("3","7"),20001L,"p","Изменена стоимость")
            val snapshot=db.exportAll()
            val valid=Exchange.read(Exchange.write(snapshot))
            check(db.inspect(valid).same)
            suspend fun change(n:Int,field:String,value:String) {
                val broken=valid.copy(sheets=valid.sheets.map {t->if(t.name!="PurchaseLine") t else
                    t.copy(rows=t.rows.mapIndexed {index,row->if(index!=n) row else
                        row.toMutableList().apply {set(t.columns.indexOf(field),value)} })})
                val issue=runCatching {db.inspect(broken)}.exceptionOrNull()
                check(issue is ImportIssue && issue.detail.contains("PurchaseLine · строка "+(n+2))) {issue.toString()}
                check(db.exportAll().sheets==snapshot.sheets)
            }
            change(0,"shipping","0")
            change(1,"kg","3")
            change(2,"total","33001")
            change(2,"quantities","2;1")
            change(3,"batch","Другая партия")
        }
    }

    @Test fun linkedStageAndServiceCannotBeReversedIndependentlyOnRestore()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            splitLossExample(db)
            suspend fun rejectLatest() {
                val original=db.exportAll()
                val table=original.table("StockMove")
                val latest=table.rows.last()
                fun get(field:String)=requireNotNull(latest[table.columns.indexOf(field)])
                val action=get("action")
                check(runCatching {db.stockDao().reverseIssue(action,1)}.exceptionOrNull() is ReversalConflict)
                val extra=latest.toMutableList()
                fun put(field:String,value:String) {extra[table.columns.indexOf(field)]=value}
                put("id","extra")
                put("action","reverse/"+action)
                put("reason","Отмена выбытия")
                put("before",get("after"))
                put("after",get("before"))
                put("amount",(-get("amount").toLong()).toString())
                put("reference",action)
                val damaged=original.copy(sheets=original.sheets.map {sheet->
                    if(sheet.name==table.name) table.copy(rows=table.rows+listOf(extra)) else sheet
                })
                val failure=runCatching {db.inspect(Exchange.read(Exchange.write(damaged)))}.exceptionOrNull()
                val expected="StockMove · строка "+(table.rows.size+2)+" · reference"
                check(failure is ImportIssue && expected in failure.detail) {failure.toString()}
                check(db.exportAll().sheets==original.sheets && db.inspect(original).same)
            }
            rejectLatest()
            val day="2026-04-05"
            db.tradeDao().saveParty(Party("client","Клиент",supplier=false,customer=true))
            val sales=Sales(db)
            sales.create(Deal("visit","client",day,service="Уход"),listOf(Sold("visit","work","1","100","услуга")))
            val item=db.stockDao().items().single()
            sales.deliver(Handover("used","visit",day,"s"),mapOf(item.id to "1"))
            rejectLatest()
        }
    }

    @Test fun rejectChangedStockCostAndOrphanReversals()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val date="2026-03-08"
            db.journal().setup(Profile(),legacyWallets[0])
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Ангар"))
            val ids=dao.receive("start","v","s",date,"",START_STOCK,listOf(Intake("3",100),Intake("2")))
            dao.issue("use","s",date,USE,mapOf(ids.first() to "1",ids.last() to "1"))
            dao.reverseIssue("use",2)
            val snapshot=db.exportAll()
            val valid=Exchange.read(Exchange.write(snapshot))
            check(db.inspect(valid).same)
            suspend fun reject(line:Int,col:String,new:String?) {
                val changed=valid.copy(sheets=valid.sheets.map {table->
                    if(table.name!="StockMove") table else table.copy(rows=table.rows.mapIndexed {i,r->
                        if(i!=line) r else r.toMutableList().apply {set(table.columns.indexOf(col),new)}
                    })
                })
                val error=runCatching {db.inspect(changed)}.exceptionOrNull()
                check(error is ImportIssue && error.detail.contains("StockMove · строка "+(line+2))) {error.toString()}
                check(db.exportAll()==snapshot)
            }
            reject(2,"amount","34")
            reject(3,"amount","0")
            reject(2,"reason",SHIP)
            reject(2,"after","4")
            reject(3,"reference","Другое основание")
            reject(4,"reference","missing")
            reject(5,"after","3")
            // A second issue disguised as a return must not complete a partial reversal.
            val mixed=valid.copy(sheets=valid.sheets.map {t->if(t.name!="StockMove") t else
                t.copy(rows=t.rows.mapIndexed {i,row->if(i!=5) row else row.toMutableList().apply {
                    set(t.columns.indexOf("reason"),USE)
                    set(t.columns.indexOf("after"),"0")
                    set(t.columns.indexOf("reference"),"")
                }})})
            val mismatch=runCatching {db.inspect(mixed)}.exceptionOrNull()
            check(mismatch is ImportIssue && "StockMove · строка 6" in mismatch.detail)
            check(db.exportAll()==snapshot)
            val missing=valid.copy(sheets=valid.sheets.map {t->if(t.name=="StockMove") t.copy(rows=t.rows.dropLast(1)) else t})
            check(runCatching {db.inspect(missing)}.exceptionOrNull() is ImportIssue)
            check(db.exportAll()==snapshot)
        }
    }

    @Test fun warehouseQuantitiesRemainNumericUnlessExcelWouldRoundThem() {
        val q=TableData("Остаток по единицам",listOf("Дата","Статья","Количество","Единица"),
            listOf("6.500","0.001","1234567890123456").map {listOf("2026-03-31","Тест",it,"кг")})
        val snap=Snapshot(listOf(q))
        val bytes=Exchange.write(snap,true)
        check(Exchange.checkReport(bytes,snap).contains("строк 3"))
        java.util.zip.ZipInputStream(bytes.inputStream()).use {zip->
            while(true) {
                val entry=requireNotNull(zip.nextEntry)
                if(entry.name!="xl/worksheets/sheet2.xml") continue
                val xml=zip.readBytes().decodeToString()
                check("""t="n"><v>6.500</v>""" in xml && """t="n"><v>0.001</v>""" in xml)
                check(">1234567890123456</t>" in xml)
                break
            }
        }
    }

    @Test fun reportExponentsStayExactAndNeverConvertBackupIdentifiers() {
        val cell="Экземпляры и партии · H2"
        fun parse(text:String)=Exchange.cellNumber(text,true,cell)
        check(parse("2.95E-04")=="0.000295")
        check(parse("1e-12")=="0.000000000001")
        check(parse("9.99999999999999E+14")=="999999999999999")
        check(parse("0.00E+00")=="0")
        for(text in listOf("1e-13","1e15","1.234567890123456E0","1e+99999","NaN","Infinity","=1E0","1e-")) {
            val error=runCatching {parse(text)}.exceptionOrNull()
            check(error is ImportIssue && cell in error.detail)
        }
        check(runCatching {Exchange.cellNumber("2.95E-04",false,cell)}.exceptionOrNull() is ImportIssue)
    }

    @Test fun replacementRequiresTheSameReadableSafetyCopyAndRechecksTheSchedule()=runBlocking {
        fun open()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val src=open()
        val dst=open()
        try {
            src.journal().setup(Profile(),legacyWallets[0])
            val next=src.exportAll()
            val clean=dst.inspect(next)
            check(!clean.needsBackup)
            check(dst.restoreAfterCheck(clean,null,{error("Empty installation")},{false}) {error("No notices")}==0)
            check(dst.journal().commit(Draft(kind=0,wallet="card",amount="17",label="Бумага")))
            val original=dst.exportAll()
            val trial=dst.inspect(next)
            check(trial.needsBackup && !trial.same)
            val code=JournalBackup.recoveryCode()
            val bytes=FullBackup.seal(original,code)
            val other=FullBackup.seal(original,code)
            val uri=android.net.Uri.parse("content://example.invalid/safety")
            val receipt=SafetyCopy(uri,original,backupDigest(bytes))
            var scheduled=false
            var reads=0
            var alarms=0
            suspend fun attempt(copy:SafetyCopy?,read:()->ByteArray)=runCatching {
                dst.restoreAfterCheck(trial,copy,{check(it==uri);reads++;read()},{scheduled}) {alarms++}
            }
            check(attempt(null) {bytes}.exceptionOrNull() is SafetyCopyUnavailable)
            check(attempt(SafetyCopy(uri,next,receipt.digest)) {bytes}.exceptionOrNull() is SafetyCopyUnavailable)
            check(reads==0)
            for(invalid in listOf(other,bytes.copyOf(8),byteArrayOf())) {
                check(attempt(receipt) {invalid}.exceptionOrNull() is SafetyCopyUnavailable)
            }
            check(attempt(receipt) {throw SecurityException()}.exceptionOrNull() is SafetyCopyUnavailable)
            check(attempt(receipt) {throw java.io.FileNotFoundException()}.exceptionOrNull() is SafetyCopyUnavailable)
            check(attempt(receipt) {throw CancellationException()}.exceptionOrNull() is CancellationException)
            check(attempt(receipt) {scheduled=true;bytes}.exceptionOrNull() is ImportIssue)
            check(attempt(receipt) {error("Schedule enabled")}.exceptionOrNull() is ImportIssue)
            check(reads==7 && alarms==0 && dst.exportAll().sheets==original.sheets)
            scheduled=false
            check(attempt(receipt) {bytes}.getOrThrow()==0)
            check(reads==8 && alarms==0 && dst.exportAll().sheets==next.sheets)
            check(FullBackup.open(bytes,code)==original)
        } finally {src.close();dst.close()}
    }

    @Test fun verifiedSafetyCopyDoesNotAllowReplacingALaterJournalRevision()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val journal=db.journal()
            journal.setup(Profile(),legacyWallets[0])
            val next=db.exportAll()
            check(journal.commit(Draft(kind=1,wallet="card",amount="123",label="Поступление")))
            val trial=db.inspect(next)
            val bytes=FullBackup.seal(trial.original,JournalBackup.recoveryCode())
            val receipt=SafetyCopy(android.net.Uri.parse("content://example.invalid/checked"),trial.original,backupDigest(bytes))
            check(journal.commit(Draft(kind=0,wallet="card",amount="20",label="Тара")))
            val changed=db.exportAll()
            var read=false
            val issue=runCatching {
                db.restoreAfterCheck(trial,receipt,{read=true;bytes},{false}) {error("No alarm changes")}
            }.exceptionOrNull()
            check(read && issue is ImportIssue && "После сверки" in issue.detail)
            check(db.exportAll().sheets==changed.sheets)
        }
    }

    private fun sampleBook()=Snapshot(listOf(TableData("Проверка",listOf("Дата","Вес"),
        listOf(listOf("2026-05-01","4,75 кг")))),"2026-05-02")
    private fun centralOffset(bytes:ByteArray):Int=
        java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(bytes.size-6)

    @Test fun interruptedWorkbookCannotPassImportOrReportComparison() {
        val sample=sampleBook()
        for(report in listOf(false,true)) {
            val bytes=Exchange.write(sample,report)
            for(cut in listOf(0,10,centralOffset(bytes),bytes.size-22,bytes.size-1)) {
                val truncated=bytes.copyOf(cut)
                val issue=runCatching {
                    if(report) Exchange.checkReport(truncated,sample) else Exchange.read(truncated)
                }.exceptionOrNull()
                check(issue is ImportIssue && "XLSX" in issue.detail) {issue.toString()}
            }
        }
    }

    @Test fun directoryMustAgreeWithEachStreamedWorksheet() {
        val original=Exchange.write(sampleBook())
        val start=centralOffset(original)
        // Change only the index. Every local XML stream remains readable.
        val last=original.size-22
        for(index in listOf(start+10,start+16,start+20,start+24,start+42,start+46,
            last+4,last+8,last+10,last+12,last+16,last+20)) {
            val edited=original.copyOf()
            edited[index]=(edited[index].toInt() xor 1).toByte()
            val issue=runCatching {Exchange.read(edited)}.exceptionOrNull()
            check(issue is ImportIssue && "XLSX" in issue.detail) {"offset "+index+" "+issue}
        }
        check(Exchange.read(original)==sampleBook())
    }

    @Test fun commentedAndStoredWorkbooksKeepTheirContents() {
        val sample=sampleBook()
        val out=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use {dest->
            dest.setComment("Тестовый файл")
            java.util.zip.ZipInputStream(Exchange.write(sample).inputStream()).use {source->
                while(true) {
                    val input=source.nextEntry ?: break
                    val content=source.readBytes()
                    val e=java.util.zip.ZipEntry(input.name)
                    e.method=java.util.zip.ZipEntry.STORED
                    e.size=content.size.toLong()
                    e.compressedSize=e.size
                    e.crc=java.util.zip.CRC32().apply {update(content)}.value
                    e.comment="данные"
                    dest.putNextEntry(e)
                    dest.write(content)
                    dest.closeEntry()
                }
            }
        }
        val bytes=out.toByteArray()
        check(Exchange.read(bytes)==sample)
        check(runCatching {Exchange.read(bytes.copyOf(bytes.size-1))}.exceptionOrNull() is ImportIssue)
    }

    @Test fun incompleteDownloadsLeaveExistingJournalIntact()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val incoming=db.exportAll()
            val code=JournalBackup.recoveryCode()
            val file=FullBackup.seal(incoming,code)
            val book=Exchange.write(incoming)
            check(j.commit(Draft(kind=0,wallet="card",amount="120",label="Доставка")))
            val before=db.exportAll()
            for(cut in listOf(1,file.size/2,file.size-1)) {
                val failed=runCatching {
                    val next=openBackupFile(file.copyOf(cut),code,"").snapshot
                    db.replace(db.inspectFile(ctx,next))
                }
                check(failed.isFailure && db.exportAll().sheets==before.sheets)
            }
            val issue=runCatching {
                val next=Exchange.read(book.copyOf(centralOffset(book)))
                db.replace(db.inspectFile(ctx,next))
            }.exceptionOrNull()
            check(issue is ImportIssue && db.exportAll().sheets==before.sheets)
            val valid=db.inspectFile(ctx,openBackupFile(file,code,"").snapshot)
            check(!valid.same && valid.next==incoming && db.exportAll().sheets==before.sheets)
        }
    }

    private fun balancesDb()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()

    @Test fun previewContrastsOpeningDebtsAndCashBeforeApplyingFullBackup()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        balancesDb().withDatabase {source->
            source.journal().setup(Profile(),legacyWallets.first())
            val party=Party("both","Один контакт",customer=true,supplier=true)
            source.tradeDao().saveParty(party)
            val sale=source.addTradeOpening(party,true,"А1","2026-02-28",30000L)
            source.addTradeOpening(party,false,"А1","2026-02-28",40000L)
            val j=source.journal()
            check(j.commit(sale.tradePayment("card","2026-03-01",11000L)))
            j.correctTradeOpening(j.ledger().reviewTradeOpening(sale.id,25000L,emptyList()),"Акт")
            val key=JournalBackup.recoveryCode()
            val snapshot=FullBackup.open(FullBackup.seal(source.exportAll(),key),key)
            balancesDb().withDatabase {target->
                target.journal().setup(Profile(),legacyWallets.first())
                val prior=target.exportAll()
                val trial=target.inspectFile(ctx,snapshot)
                val report=target.restoreBalances(ctx,trial)
                check(target.exportAll().sheets==prior.sheets)
                check(report.differences.contains("Было · Карта · 10000,00 RUB · card"))
                check(report.differences.contains("Стало · Карта · 10110,00 RUB · card"))
                check(report.incoming.any {"До переноса · Мне должны" in it && "остаток 140,00 RUB" in it})
                check(report.incoming.any {"До переноса · Я должен" in it && "остаток 400,00 RUB" in it})
                check(report.incoming.single {it.startsWith("Источник · ")}.startsWith("Источник · Исправления начального долга"))
                check(report.incoming.none {"Блокнот" in it || "Заём FinancePM" in it})
                target.replace(trial)
                check(target.controlTotals(identify=true)==report.incoming)
                check(target.restoreBalances(ctx,target.inspectFile(ctx,snapshot)).differences.isEmpty())
            }
        }
    }

    @Test fun fullWorkbookComparisonRetainsEqualRollsAndUnknownCosts()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        val opts=Cutover("2026-12-30",2026,"Склад","Europe/Moscow",emptyMap())
        balancesDb().withDatabase {source->
            source.journal().setup(Profile(),legacyWallets.first())
            val notes="[ ] ПНД Прозрачная\n[ ] 14см40мк 300р./кг 4кг;4кг;5,2кг;"
            source.replace(source.migrate(ctx,notes,false,opts).trial)
            val data=Exchange.read(Exchange.write(source.exportAll()))
            balancesDb().withDatabase {target->
                val empty=target.exportAll()
                val report=target.restoreBalances(ctx,target.inspectFile(ctx,data))
                val lines=report.differences.filter {it.startsWith("Стало · Экземпляр · ")}
                check(lines.size==3 && lines.distinct().size==3 && lines.count {" · 4 кг · " in it}==2)
                check(lines.all {"без стоимости" in it && " · позиция " in it})
                check(report.incoming.any {"Источник · Блокнот" in it})
                check(target.exportAll().sheets==empty.sheets)
            }
        }
    }

    @Test fun samePartyAndDebtTotalDoNotHideReplacementOfUnderlyingSale()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        suspend fun seed(db:PilotDb,id:String) {
            db.journal().setup(Profile(),legacyWallets.first())
            db.catalogDao().seed()
            db.tradeDao().saveParty(Party("customer","Учебный клиент",customer=true))
            val sales=Sales(db)
            val deal=Deal(id,"customer","2026-03-01",service="Услуга")
            sales.create(deal,listOf(Sold(id,"service","1","2500","услуга")))
            sales.deliver(Handover("done",id,deal.day),emptyMap())
        }
        balancesDb().withDatabase {source->
            seed(source,"second")
            balancesDb().withDatabase {target->
                seed(target,"first")
                val trial=target.inspectFile(ctx,source.exportAll())
                val report=target.restoreBalances(ctx,trial)
                check(report.differences.none {"Долг клиента" in it})
                check(report.differences.any {it.startsWith("Было · К оплате по сделке") && "first" in it})
                check(report.differences.any {it.startsWith("Стало · К оплате по сделке") && "second" in it})
                check(target.salesState().data.deals.single().id=="first")
            }
        }
    }

    @Test fun balanceComparisonRejectsStaleJournalEvenWhenMoneyDidNotChange()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        balancesDb().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets.first())
            val initial=db.exportAll()
            val trial=db.inspectFile(ctx,initial)
            db.tradeDao().saveParty(Party("after","Второй контакт"))
            val original=db.exportAll()
            check(runCatching {db.restoreBalances(ctx,trial)}.exceptionOrNull() is ImportIssue)
            check(db.exportAll().sheets==original.sheets)
            val refreshed=db.inspectFile(ctx,initial)
            check(!refreshed.same && db.restoreBalances(ctx,refreshed).differences.isEmpty())
            check(db.tradeDao().parties().single().id=="after")
        }
    }
}
