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

    @Test fun oneClientMixedDeliveriesAndAlternativeLayers()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val day="2026-03-01"
            val date="2026-03-17"
            db.journal().setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("client","Покупатель",city="Город",channel="Площадка",customer=true))
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            val first=stock.receive("first","v","s",day,"",START_STOCK,listOf(Intake("10",180000))).single()
            val second=stock.receive("second","v","s",day,"",START_STOCK,listOf(Intake("12",252000))).single()
            val sales=Sales(db)
            sales.create(Deal("goods","client",date),listOf(Sold("goods","v","12","295","кг")))
            sales.deliver(Handover("ship","goods",date,"s"),mapOf(second to "12"))
            sales.create(Deal("service","client",date,service="Установка"),listOf(Sold("service","work","1","500","услуга")))
            sales.deliver(Handover("done","service",date),emptyMap())
            sales.receipt("client",SettlementInput("",date,374000,"card"),mapOf("goods" to 354000L,"service" to 20000L))
            val before=db.exportAll()
            val a=db.analytics()
            for((i,method) in methods.withIndex()) {
                val comparison=a.comparison(day,date,method)
                val diff=listOf(0L,16364L,30000L)[i]
                check(comparison.resultDelta==diff && comparison.beforeDelta==diff && comparison.inventoryDelta==diff)
                check(comparison.expectedDelta==0L && comparison.missing.isEmpty())
                val g=a.clientsFor(day..date,"client","Клиент",comparison.chosen.revenue).single()
                check(g.quantities.mapValues {it.value.label()}==mapOf("кг" to "12","услуга" to "1"))
                check(g.delivered.sumKnown()==404000L && g.open.sumKnown()==30000L && g.received.sumKnown()==374000L)
                check(g.recognized.sumKnown()==354000L && comparison.chosen.expected.sumKnown()==50000L)
                if(i!=0) check(statementRows(a,day,date,method).table("Итоги").rows.single {
                    it[1]?.startsWith("Отклонение результата сделок")==true
                }[2]==display(diff).replace(',','.'))
            }
            check(before==db.exportAll() && stock.snapshot(cat.catalog()).active().single().item.id==first)
        }
    }
}
