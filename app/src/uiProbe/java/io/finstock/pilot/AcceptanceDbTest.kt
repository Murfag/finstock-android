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
    @Test fun k01ThroughK08PaidInFullBeforeShipment()=runBlocking {
        acceptance(RuntimeEnvironment.getApplication(),false,prepaid=true)
    }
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
                if(!delayed) {
                    val missing=db.analytics().comparison(first,end,methods.first()).missing
                    check(missing.size==2 && missing.all {it.value==null} && missing.any {it.document=="d"})
                }
                if(delayed) {
                    val original=db.exportAll()
                    val change=RevisionInput("bill",1,listOf(180000L),listOf("10"),20000L,"client","Поздний счёт",first)
                    val review=db.purchaseReview(change)
                    check(review.affected.any {it.startsWith("Выпуск") && it.contains("1800,00 ₽ → 2000,00 ₽")})
                    check(review.affected.any {it.startsWith("Остаток") && it.contains("900,00 ₽ → 1000,00 ₽")})
                    check(review.affected.any {it.startsWith("Продажа") && it.contains("600,00 ₽ → 500,00 ₽")})
                    check(db.exportAll().sheets==original.sheets)
                    check(runCatching {db.purchaseReview(change.copy(freight=30000),review)}.isFailure)
                    check(db.exportAll().sheets==original.sheets)
                    db.purchaseReview(change,review)
                    check(runCatching {db.purchaseReview(change,review)}.isFailure)
                }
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

    @Test fun customTwoStageRunKeepsItsOwnNorms()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            val recipes=db.recipeDao()
            val dao=db.workshopDao()
            val workshop=Workshop(db)
            val date="2026-03-08"
            stock.savePlace(Place("s","Цех"))
            cat.saveTemplate(Template(ItemType("custom",1,"Заготовки","шт"),emptyList()))
            for(name in listOf("Материал","Заготовка","А","Б")) {
                cat.createVariant(Variant(name,"custom",1,name,"","шт"),emptyMap())
            }
            val raw=stock.receive("open","Материал","s",date,"Партия",START_STOCK,listOf(Intake("10",100001))).single()
            fun plan(norm:String,version:Int)=ProcessPlan(Recipe("p",version,"Комплект"),listOf(
                Rule(role=STAGE,name="Подготовка"),
                Rule(role=INPUT,name="Исходный материал",variant="Материал",unit="шт",formula=norm),
                Rule(role=OUTPUT,name="Промежуточный продукт",variant="Заготовка",unit="шт",formula="5"),
                Rule(role=STAGE,name="Сборка"),
                Rule(role=INPUT,name="Заготовка",variant="Заготовка",unit="шт",formula="5"),
                Rule(role=OUTPUT,name="Первый",variant="А",unit="шт",formula="3"),
                Rule(role=OUTPUT,name="Второй",variant="Б",unit="шт",formula="2")))
            suspend fun state()=stock.snapshot(cat.catalog())
            recipes.save(plan("10",0),state(),"s","1",false)
            val batch=Production("b","p",1,"1","s","s")
            workshop.start(batch)
            val original=dao.plan("b")
            workshop.finish(batch,Completion("step1","b",1,date),listOf(Usage("step1",raw,"10")),listOf(OutputPart("Заготовка","5")))
            val blank=state().active().single()
            workshop.finish(dao.batches().single(),Completion("step2","b",2,date),listOf(Usage("step2",blank.item.id,"5")),
                listOf(OutputPart("А","3"),OutputPart("Б","2")))
            val values=state().active().associate { it.item.variant to it.item.cost }
            check(values==mapOf("А" to 60000L,"Б" to 40001L))
            recipes.save(plan("8",1),state(),"s","1",false)
            workshop.start(batch.copy(id="next",version=2))
            check(dao.plan("b")==original && dao.batches().single { it.id=="b" }.let {it.version==1 && it.state==FINISHED})
            check(number(original.first().need).toInt()==10 && number(dao.plan("next").first().need).toInt()==8)
            check(state().active().associate {it.item.variant to it.item.cost}==values)
        }
    }

    @Test fun abortAfterFirstLegAndRetry()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],legacyWallets[1])
            val input=Draft(kind=2,wallet="card",target="cash",amount="8300",received="100")
            dao.saveDraft(input)
            val before=db.exportAll()
            val sql=db.openHelper.writableDatabase
            sql.execSQL("""CREATE TRIGGER stop_transfer AFTER INSERT ON Movement WHEN NEW.leg=0
                BEGIN SELECT RAISE(FAIL,'first_leg_written'); END""")
            val failure=runCatching {dao.commit(input)}.exceptionOrNull()
            check(failure?.message?.contains("first_leg_written")==true) {failure.toString()}
            sql.execSQL("DROP TRIGGER stop_transfer")
            check(db.exportAll()==before && dao.draft()==input)
            check(dao.commit(input) && !dao.commit(input))
            check(dao.draft()==null && db.exportAll().table("Movement").rows.size==2)
            check(dao.ledger().balances==mapOf("card" to 170000L,"cash" to 10000L))
        }
    }

    @Test fun sqliteFullRollsBackAndKeepsDraftAcrossReopen()=runBlocking {
        quotaRecovery(RuntimeEnvironment.getApplication())
    }

    @Test fun offlineMonthBoundarySurvivesReopensAndRetroactiveCorrection()=runBlocking {
        val token=java.util.UUID.randomUUID().toString().replace("-","")
        for(step in listOf("dayStart","dayClose","dayCorrect","dayCheck"))
            offlineSession(RuntimeEnvironment.getApplication(),token,step)
    }
}
