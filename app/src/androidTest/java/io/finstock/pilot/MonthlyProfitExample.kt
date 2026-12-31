package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import java.io.File

// An isolated example for reviewing both export formats, without reading the journal.
internal suspend fun monthlyProfitExample(context:Context) {
    Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
        val day="2025-12-28"
        val end="2026-03-05"
        val journal=db.journal()
        journal.setup(Profile(),Wallet("shop","ИП","RUB",0,day,true),Wallet("personal","Карта","RUB",0,day))
        db.tradeDao().saveParty(Party("client","Пример",customer=true))
        val sales=Sales(db)
        val job=Deal("job","client",day,service="Настройка")
        sales.create(job,listOf(Sold(job.id,"service","1","2500","услуга")))
        sales.deliver(Handover("service-done",job.id,day),emptyMap())
        sales.receipt("client",SettlementInput("",day,250000L,"shop"),mapOf(job.id to 250000L))
        journal.commit(Draft(wallet="shop",day="2026-01-12",kind=0,business=true,label="Аренда",amount="300"))
        val taxes=TaxBook(db)
        taxes.record(TaxBill("tax",1,true,regimes.first(),"Пример начисления","2026-02-01","2026-02-28",
            end,"",15000L,source="Учебный пример",confirmed=true),emptyList())
        taxes.pay(SettlementInput("",end,15000L,"shop"),mapOf("tax" to 15000L))
        val a=db.analytics()
        val r=a.report(day,end,methods.first())
        check(r.net==205000L && r.before==220000L)
        check(r.monthly(ProfitMetric.NET).map {it.value}==listOf(250000L,-30000L,-15000L))
        check(a.report("2026-03-01",end,methods.first()).net==0L)
        val data=statementRows(a,day,end,methods.first())
        val rows=data.table("Прибыль по месяцам").rows
        check(rows.map {it[2]}==listOf("2500.00","2500.00","2500.00","-300.00","-300.00","-150.00"))
        check(rows.last()[0]=="2026-02-28")
        check(data.table("Сверка налогов ИП").rows.map {it[2]}==listOf("150.00","-150.00","0.00"))
        check(a.tax.positions("2026-03-01","2026-03-04").single().closing==15000L)
        val snap=db.exportAll()
        val probe=db.checkProfile(context,day,end,methods.first())
        check(probe.alternativesMs.size==2 && db.exportAll()==snap)
        File(context.cacheDir,"monthly-full.xlsx").writeBytes(Exchange.write(snap))
        File(context.cacheDir,"monthly.xlsx").writeBytes(Exchange.write(data,true))
        File(context.cacheDir,"monthly.pdf").writeBytes(printReport(data))
    }
}

// Only the paired, synthetic workbook from monthlyProfitExample is accepted.
internal suspend fun verifyEditorCopy(context:Context) {
    fun read(name:String)=Exchange.read(File(context.cacheDir,name).inputStream().use {it.bounded()})
    val source=read("monthly-full.xlsx")
    val edited=read("monthly-editor.xlsx")
    check(source==edited)
    Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
        db.replace(db.inspect(edited))
        check(db.exportAll().sheets==source.sheets)
        val model=db.analytics()
        for(method in methods) {
            check(model.report("2025-12-28","2026-03-05",method).net==205000L)
            check(model.report("2026-03-01","2026-03-05",method).net==0L)
        }
        check(model.tax.positions("2026-03-01","2026-03-05").single().closing==0L)
    }
}
