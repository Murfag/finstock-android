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
class AcceptanceDbTest {
    @Test fun k01ThroughK08()=runBlocking {acceptance(RuntimeEnvironment.getApplication(),false)}
    @Test fun delayedFreightAndUnknownOpeningValue()=runBlocking {
        for(delayed in listOf(true,false)) {
            Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
                val first="2026-03-01"
                val end="2026-03-31"
                val j=db.journal()
                j.setup(Profile(),Wallet("w","ИП","RUB",0,first,true))
                val stock=db.stockDao()
                val catalog=db.catalogDao()
                catalog.seed()
                catalog.createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
                catalog.createVariant(Variant("p","bag",1,"Пакет","30","шт"),mapOf("material" to "ПВД","width" to "20","gauge" to "80","length" to "40"))
                stock.savePlace(Place("s","Склад"))
                db.tradeDao().saveParty(Party("client","Покупатель",customer=true))
                val p=Purchases(db)
                if(delayed) p.receive(Purchase("bill",1,"client",null,"s",first,0),listOf(PurchasePart("v",listOf("10"),180000L)))
                else stock.receive("open","v","s",first,"Остаток",START_STOCK,listOf(Intake("10")))
                val item=stock.items().single()
                val rules=listOf(Rule(role=STAGE,name="Раскрой"),Rule(role=INPUT,name="Плёнка",variant="v",unit="кг",formula="10"),
                    Rule(role=OUTPUT,name="Пакеты",variant="p",unit="шт",formula="100"))
                db.recipeDao().save(ProcessPlan(Recipe("r",0,"Пакеты"),rules),stock.snapshot(catalog.catalog()),"s","1",false)
                val work=Workshop(db)
                val batch=Production("b","r",1,"1","s","s")
                work.start(batch)
                work.finish(batch,Completion("cut","b",1,first),listOf(Usage("cut",item.id,"10")),listOf(OutputPart("p","100")))
                val bags=stock.snapshot(catalog.catalog()).active().single()
                val d=Deal("d","client",first)
                val sales=Sales(db)
                sales.create(d,listOf(Sold(d.id,"p","50","30","шт")))
                sales.deliver(Handover("ship","d",first,"s"),mapOf(bags.item.id to "50"))
                sales.receipt("client",SettlementInput("",first,150000,"w"),mapOf("d" to 150000L))
                val r=db.analytics().report(first,end,methods[0])
                check(r.revenue.sumKnown()==150000L && r.net==if(delayed) 60000L else null)
                if(delayed) p.revise("bill",1,listOf(180000L),listOf("10"),20000L,"client","Поздний счёт")
                else db.completeOpeningCost(item.id,200000,"Сверено по накладной")
                check(runCatching {db.completeOpeningCost(item.id,250000,"Повтор")}.isFailure)
                check(j.ledger().balances.getValue("w")==150000L)
                for(method in methods) {
                    val corrected=db.analytics().report(first,end,method)
                    check(corrected.net==50000L && corrected.inventory.sumKnown()==100000L)
                }
                if(delayed) {
                    p.pay("bill",SettlementInput("Доставка",end,20000,"w"))
                    check(j.ledger().balances.getValue("w")==130000L)
                    check(db.analytics().report(first,end,methods[0]).net==50000L)
                }
            }
        }
    }
}
