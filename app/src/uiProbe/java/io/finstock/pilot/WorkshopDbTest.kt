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
            val minutes=dao.data().minutesByItem(stock.snapshot(catalog.catalog())).getValue(dao.output("d").single().item)
            check(workHours(minutes,"200","500").label()=="3,6")
            stock.revalue(raw,null)
            work.reprice()
            check(value()==null)
            stock.revalue(raw,315000L)
            work.reprice()
            check(value()==315000L)
            for(method in methods) {
                val report=db.analytics().report(day,"2026-03-02",method)
                check(report.inventory.sumKnown()==315000L)
            }
        } finally {db.close()}
    }
}
