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
class StockDbTest {
    @Test fun identicalRollsPartialConsumptionAndRacingShipment()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val catalog=db.catalogDao()
            catalog.seed()
            val variant=Variant("v","film",1,"Рукав","295","кг")
            catalog.createVariant(variant,mapOf("material" to "ПНД","width" to "10","gauge" to "40","note" to "Приватная заметка"))
            val products=catalog.catalog()
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            stock.savePlace(Place("h","Дом"))
            val day="2026-03-01"
            val lines=listOf("5","5","5","5","5,2","4.6").map { Intake(it,12345) }
            val ids=stock.receive("a","v","s",day,"Поставка",START_STOCK,lines)
            check(ids.distinct().size==6 && stock.receive("a","v","s",day,"Поставка",START_STOCK,lines)==ids)
            val snapshot=stock.snapshot(products)
            val (text,sum)=snapshot.quote(variant,snapshot.active())
            check("29,8" in text && sum==879100L && "Приватная" !in text && "12345" !in text)
            check(runCatching {stock.savePlace(Place("s","Склад",false,true))}.isFailure)
            check(runCatching {stock.issue(uid(),"h",day,SHIP,mapOf(ids.first() to "5"))}.isFailure)
            check(runCatching {stock.issue(uid(),"s",day,SHIP,mapOf(ids.first() to "4"))}.isFailure)
            val results=List(2) {async(Dispatchers.IO) {
                runCatching {stock.issue(uid(),"s","2026-03-02",SHIP,mapOf(ids.first() to "5"))}.isSuccess
            }}.awaitAll()
            check(results.count { it }==1)
            check(stock.snapshot(products).active().size==5)
            val shipment=stock.moves().single { it.reason==SHIP }
            stock.reverseIssue(shipment.action,1)
            check(stock.snapshot(products).active().size==6)
            check(runCatching {stock.reverseIssue(shipment.action,1)}.isFailure)
            stock.issue(uid(),"s","2026-03-02",SHIP,mapOf(ids.first() to "5"))
            check(stock.snapshot(products).on(day).count { it.quantity.signum()>0 }==6)
            val roll=stock.receive(uid(),"v","s",day,"",RECEIPT,listOf(Intake("15",270000))).single()
            stock.issue("consume","s",day,USE,mapOf(roll to "1"))
            stock.issue("consume","s",day,USE,mapOf(roll to "1"))
            val remaining=stock.snapshot(products).active().single { it.item.id==roll }
            check(remaining.quantity.label()=="14" && remaining.remainingCost==252000L)
            check(runCatching {stock.issue(uid(),"s",day,SHIP,mapOf(roll to "14"))}.isFailure)
            check(runCatching {stock.issue(uid(),"s",day,USE,mapOf(roll to "2",ids.first() to "1"))}.isFailure)
            check(stock.snapshot(products).active().single { it.item.id==roll }.quantity.label()=="14")
            stock.issue(uid(),"s",day,SHIP,mapOf(roll to "14"),approveRemainder=true)
            check(stock.snapshot(products).active().none { it.item.id==roll })
        } finally {db.close()}
    }
}
