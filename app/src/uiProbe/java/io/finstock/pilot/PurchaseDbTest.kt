package io.finstock.pilot

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PurchaseDbTest {
    @Test fun purchasesDeliveryPaymentsAndValuation()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val catalog=db.catalogDao()
            catalog.seed()
            val variant=Variant("v","film",1,"Рукав","295","кг")
            catalog.createVariant(variant,mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val products=catalog.catalog()
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            stock.savePlace(Place("h","Дом"))
            val journal=db.journal()
            journal.setup(Profile(),legacyWallets[0].copy(opening=9000000))
            val trade=db.tradeDao()
            trade.saveParty(Party("p","Поставщик"))
            trade.saveParty(Party("c","Перевозчик"))
            val day="2026-03-01"
            val p=Purchases(db)
            val h=Purchase("b",1,"p","c","s",day,350000)
            val lines=listOf(PurchasePart("v",listOf("10","40"),900000),PurchasePart("v",listOf("150"),2700000))
            val advance=SettlementInput("Товар","2026-02-25",2000000,"card")
            check(runCatching { p.receive(h,lines,listOf(advance,advance)) }.isFailure)
            check(stock.items().isEmpty() && journal.ledger().live.isEmpty() && trade.purchases().isEmpty())
            p.receive(h,lines,listOf(advance))
            val data=trade.trading()
            val invoice=data.invoice(h)
            check(invoice.amount("Товар")-data.paid("b","Товар",journal.ledger())==1600000L)
            check(invoice.amount("Доставка")-data.paid("b","Доставка",journal.ledger())==350000L)
            check(stock.items().sumOf { it.cost!! }==3950000L && stock.items().first().cost==197500L)
            val delivery=Draft(kind=0,wallet="card",amount="1000",day=day,business=true,label="Доставка")
            journal.commit(delivery)
            val payment=SettlementInput("Доставка",day,100000,"card",delivery.document)
            p.pay("b",payment)
            check(runCatching {p.pay("b",payment)}.isFailure)
            check(journal.ledger().live.size==2 && journal.ledger().balances["card"]==6900000L)
            val roll=stock.items().first().id
            stock.issue("dispatch","s",day,USE,mapOf(roll to "2"))
            p.revise("b",1,lines.map {it.total},listOf("",""),400000,"c","Изменилась доставка")
            check(stock.snapshot(products).active().first { it.item.id==roll }.remainingCost==160000L)
            check(trade.trading().purchases.size==2)
            val bills=db.analytics().supplierDues
            check(bills.associate {it.purchaseRole to it.value}==mapOf("Товар" to 1600000L,"Доставка" to 300000L))
            check(bills.all {it.document=="b"})
            val a=stock.receive("1","v","h",day,"",START_STOCK,listOf(Intake("10",180000))).single()
            val b=stock.receive("2","v","h",day,"",START_STOCK,listOf(Intake("12",252000))).single()
            stock.issue("3","h",day,SHIP,mapOf(b to "12"))
            val results=stock.snapshot(products).compare("v","h",day,354000)
            check(results.map {it.used}==listOf(252000L,235636L,222000L))
            check(results.map {it.profit}==listOf(102000L,118364L,132000L))
            check(results.all {it.used!! + it.left!! == 432000L})
            check(stock.snapshot(products).active().single { it.item.place=="h" }.item.id==a)
            val incomplete=splitPurchase(listOf(PurchasePart("a",listOf("2"),10,"10"),PurchasePart("b",listOf("1"),5)),50)
            check(incomplete.all { it.total(0)==null })
        } finally {db.close()}
    }
}
