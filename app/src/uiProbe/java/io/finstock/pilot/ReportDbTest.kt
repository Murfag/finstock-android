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
class ReportDbTest {
    @Test fun recognitionRentTaxPersonalTransferAndLoss()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            val day="2026-03-01"
            val end="2026-03-31"
            db.tradeDao().saveParty(Party("client","Клиент",customer=true))
            val sales=Sales(db)
            val h=Deal("a","client",day,service="Услуга",direct=10000000)
            sales.create(h,listOf(Sold("a","svc","1","200000","услуга")))
            sales.deliver(Handover("done","a",day),emptyMap())
            val before=db.analytics().report(day,end,methods[0])
            check(before.net==0L && before.expected.sumKnown()==10000000L)
            sales.receipt("client",SettlementInput("",day,20000000,"card"),mapOf("a" to 20000000L))
            j.commit(Draft(kind=0,wallet="card",label="Аренда",business=true,amount="20000",day=day))
            j.commit(Draft(kind=2,wallet="card",target="cash",business=true,amount="40000",received="40000",day=day))
            val tax=TaxBook(db)
            val x=TaxBill("a",1,true,regimes[0],"ИП",day,end,end,"",1000000,source="Пример",confirmed=true)
            tax.record(x,emptyList())
            tax.record(x.copy(id="b",regime=regimes[3],business=false),emptyList())
            tax.pay(SettlementInput("",day,500000,"card"),mapOf("a" to 500000L))
            val model=db.analytics()
            for(method in methods) {
                val r=model.report(day,end,method)
                check(r.revenue.sumKnown()==20000000L && r.before==8000000L && r.net==7000000L && r.personal==r.net)
                check(r.hourly==null && r.noTime==1)
                check(model.report(day,end,method,"client").gross==10000000L)
            }
            j.commit(Draft(kind=0,wallet="card",label="Расход",business=true,amount="80000",day=day))
            check(db.analytics().report(day,end,methods[0]).personal== -1000000L)
            check(listOf(Figure(day,"Нет стоимости",null)).sumKnown()==null)
        } finally {db.close()}
    }
}
