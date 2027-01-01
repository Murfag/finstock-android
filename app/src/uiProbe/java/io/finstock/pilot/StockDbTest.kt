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
    @Test fun moveRemainderKeepsItsIdHistoryAndBlocksAnOldIssueDraft()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("f","film",1,"Лента","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Склад"))
            dao.savePlace(Place("h","Дом"))
            val start="2026-02-01"
            val day="2026-02-02"
            val ids=dao.receive("r","f","s",start,"",START_STOCK,listOf(Intake("5",10001),Intake("5",10001)))
            val id=ids.last()
            dao.issue("cut","s",start,USE,mapOf(id to "2"))
            suspend fun stock()=dao.snapshot(cat.catalog())
            val before=stock()
            val units=before.active().filter {it.item.id==id}
            val draft=IssueDraft.start("s","f",dateLabel(day),units)
            val request=Relocation("test",before.places.single {it.id=="s"},before.places.single {it.id=="h"},day,units)
            val money=db.journal().ledger().balances
            dao.relocate(request)
            check(runCatching {dao.relocate(request)}.isFailure)
            check(runCatching {dao.issueReviewed(draft,true)}.isFailure)
            val after=stock()
            check(after.on(start)==before.on(start))
            check(draft.latest(after).isEmpty())
            check(after.active().single {it.item.id==ids.first()}.item.place=="s")
            val moved=after.active().single {it.item.id==id}
            check(moved.item.place=="h" && moved.quantity.label()=="3" && moved.remainingCost==6001L)
            check(moved.partial && moved.events.size==3 && moved.events.first().place=="s")
            check(runCatching {dao.savePlace(request.destination.copy(archived=true))}.isFailure)
            db.tradeDao().saveParty(Party("p","Покупатель",customer=true))
            val sales=Sales(db)
            sales.create(Deal("sale","p",day),listOf(Sold("sale","f","3","295","кг")))
            check(runCatching {sales.deliver(Handover("wrong","sale",day,"s"),mapOf(id to "3"),true)}.isFailure)
            check(runCatching {sales.deliver(Handover("partial","sale",day,"h"),mapOf(id to "2"),true)}.isFailure)
            sales.deliver(Handover("sent","sale",day,"h"),mapOf(id to "3"),true)
            check(stock().active().single().item.id==ids.first())
            check(db.journal().ledger().balances==money)
            val snapshot=db.exportAll()
            val key=JournalBackup.recoveryCode()
            val copy=FullBackup.open(FullBackup.seal(snapshot,key),key)
            check(db.inspect(copy).same)
        }
    }

    @Test fun staleMultiItemMoveRollsBackEvenWhenFirstUnitWasStillAvailable()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","tape",1,"Скотч","20","шт"),emptyMap())
            val dao=db.stockDao()
            val day="2026-03-01"
            dao.savePlace(Place("a","Склад"))
            dao.savePlace(Place("b","Дом"))
            val ids=dao.receive("r","v","a",day,"",START_STOCK,listOf(Intake("10",200L),Intake("10",200L)))
            suspend fun stock()=dao.snapshot(cat.catalog())
            val initial=stock()
            val order=Relocation("both",initial.places.single {it.id=="a"},initial.places.single {it.id=="b"},
                day,initial.active())
            check(runCatching {dao.relocate(order.copy(day="2026-02-28"))}.isFailure)
            check(runCatching {dao.relocate(order.copy(destination=order.source))}.isFailure)
            check(runCatching {dao.relocate(order.copy(units=order.units+order.units))}.isFailure)
            dao.issue("take","a",day,USE,mapOf(ids.last() to "4"))
            val changed=stock()
            check(runCatching {dao.relocate(order)}.exceptionOrNull() is RelocationChanged)
            check(stock()==changed)
            dao.relocate(order.copy(units=changed.active()))
            val moved=stock()
            check(moved.active().all {it.item.place=="b"})
            check(moved.active().sumOf {it.quantity.longValueExact()}==16L)
            check(moved.active().sumOf {it.remainingCost!!}==320L)
            dao.relocate(Relocation("back",order.destination,order.source,day,moved.active()))
            check(stock().active().all {it.item.place=="a"})
            check(runCatching {dao.relocate(order.copy(token="retry"))}.isFailure)
            check(stock().moves.count {it.reason==RELOCATE}==4)
        }
    }

    @Test fun reversalChecksEveryPositionAndRejectsStaleCostsBeforeWriting()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val c=db.catalogDao()
            c.seed()
            c.createVariant(Variant("v","tape",1,"Скотч","20","шт"),emptyMap())
            c.createVariant(Variant("f","film",1,"Рукав","295","кг"),mapOf("material" to "ПНД","width" to "10","gauge" to "40"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Склад"))
            val day="2026-03-02"
            val box=dao.receive("a","v","s",day,"",START_STOCK,listOf(Intake("6",600L))).single()
            val roll=dao.receive("b","f","s",day,"",START_STOCK,listOf(Intake("5"))).single()
            val selected=mapOf(box to "2",roll to "1.5")
            dao.issue("one","s",day,USE,selected,"Заказ")
            suspend fun review(action:String):ReversalReview {
                val book=dao.snapshot(c.catalog())
                return book.reviewReversal(book.moves.first {it.action==action})
            }
            val before=review("one")
            check(before.cost==null && before.blocked==0 && before.rows.size==2)
            check(before.quantities.mapValues {it.value.label()}==mapOf("шт" to "2","кг" to "1,5"))
            db.completeOpeningCost(roll,1000L,"Сверка")
            val saved=db.exportAll()
            check(runCatching {dao.reverseIssue("one",2,before.movements)}.exceptionOrNull() is ReversalConflict)
            check(db.exportAll()==saved)
            val current=review("one")
            check(current.cost==500L)
            dao.reverseIssue("one",2,current.movements)
            check(dao.snapshot(c.catalog()).active().sumOf {it.remainingCost!!}==1600L)
            check(runCatching {dao.issue("one","s",day,USE,selected,"Заказ")}.exceptionOrNull() is ReversalConflict)
            dao.issue("two","s",day,USE,selected,"Заказ")
            val clear=review("two")
            dao.issue("next","s",day,USE,mapOf(roll to "1"))
            val locked=review("two")
            check(locked.blocked==1 && locked.rows.single {it.blocked}.move.item==roll)
            val lockedSnapshot=db.exportAll()
            check(runCatching {dao.reverseIssue("two",2,clear.movements)}.exceptionOrNull() is ReversalConflict)
            check(db.exportAll()==lockedSnapshot && dao.actionRows("reverse/two").isEmpty())
            check(db.inspect(Exchange.read(Exchange.write(lockedSnapshot))).same)
        }
    }

    @Test fun movementsAndBalancesMatchBySiteAndDate()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val catalog=db.catalogDao()
            catalog.seed()
            catalog.createVariant(Variant("v","tape",1,"Скотч","20","шт"),emptyMap())
            val dao=db.stockDao()
            val one="2026-03-01"
            val two="2026-03-02"
            val three="2026-03-03"
            dao.savePlace(Place("s","Склад"))
            dao.savePlace(Place("h","Дом"))
            val s=dao.receive("a","v","s",one,"",START_STOCK,listOf(Intake("100",10000L))).single()
            val h=dao.receive("b","v","h",two,"",START_STOCK,listOf(Intake("20",2000L))).single()
            dao.issue("issue","s",two,USE,mapOf(s to "30"),"Свободный текст")
            dao.issue("ship","h",three,SHIP,mapOf(h to "15"),"Ручное выбытие")
            check(dao.documents(s).isEmpty() && dao.documents(h).isEmpty())
            val book=dao.snapshot(catalog.catalog())
            for((day,expected) in listOf(one to listOf(100L,0L),two to listOf(70L,20L),three to listOf(70L,5L))) {
                for((i,site) in listOf("s","h").withIndex()) {
                    val sum=book.on(day).filter {it.item.place==site}.sumOf {it.quantity.longValueExact()}
                    val changes=book.moves.filter {it.place==site && it.day<=day}.sumOf {
                        number(it.after).longValueExact()-number(it.before).longValueExact()
                    }
                    check(sum==expected[i] && sum==changes)
                }
            }
        } finally {db.close()}
    }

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

    @Test fun keepTheSourceAndDiscrepancyOnTheIndividualRoll()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПНД","width" to "18","gauge" to "20"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Склад"))
            val length=rollLength("10,8",null,false,"1400","101","","","",false)
            suspend fun add(line:Intake)=dao.receive("a","v","s","2026-03-01","Первая",START_STOCK,listOf(line))
            val input=Intake("10,8",measurement=length,parameters="101 м/кг")
            check(runCatching {add(input)}.isFailure && dao.items().isEmpty())
            val verified=input.copy(note="Метраж по замеру")
            val id=add(verified).single()
            check(runCatching {add(verified.copy(measurement=length.copy(method="Другая методика")))}.isFailure)
            val actual=dao.items().single()
            check(actual.id==id && actual.measured=="1400" && actual.estimated=="1090,8")
            check(actual.method==length.method && actual.parameters=="101 м/кг" && actual.note==verified.note)
            check((number(actual.measured)-number(actual.estimated)).label()=="309,2")
            val original=db.exportAll()
            val copied=Exchange.read(Exchange.write(original))
            check(copied.table("StockItem")==original.table("StockItem"))
        }
    }

    @Test fun issueDraftRetainsTypedValuesAndRejectsConflictingWrites()=runBlocking {
        val dir=java.io.File(RuntimeEnvironment.getApplication().noBackupFilesDir,uid())
        check(dir.mkdirs())
        try {
            val a=IssueDraftFile(dir)
            val b=IssueDraftFile(dir)
            val one=IssueDraft(uid(),"storage","v","21.0",USE,"Заказ · 4",
                listOf(IssueLine("left","m","5","1,"),IssueLine("right","n","5","")))
            check(a.load()==null)
            a.save(null,one)
            check(b.load()==one)
            val two=one.copy(day="21.01.2026",reference="Исправлено")
            b.save(one,two)
            check(runCatching {a.save(one,one)}.isFailure)
            check(runCatching {a.clear(one)}.isFailure)
            check(runCatching {a.clear(null)}.isFailure)
            check(a.load()==two)
            check(runCatching {a.save(two,two.copy(reference="x".repeat(70000)))}.isFailure)
            check(a.load()==two)
            dir.listFiles()!!.single().writeBytes(byteArrayOf(1,2,3))
            check(runCatching {b.load()}.isFailure)
            check(runCatching {a.save(null,one)}.isFailure)
            b.clear(null)
            check(a.load()==null)
        } finally {dir.deleteRecursively()}
        Unit
    }

    @Test fun oldIssueDraftCannotConsumeSoldOrReplacedRolls()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val catalog=db.catalogDao()
            catalog.seed()
            catalog.createVariant(Variant("f","film",1,"Плёнка","295","кг"),
                mapOf("material" to "ПНД","width" to "10","gauge" to "40"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Склад"))
            val day="2026-01-20"
            val ids=dao.receive("receipt","f","s",day,"",START_STOCK,listOf(Intake("5"),Intake("5")))
            suspend fun book()=dao.snapshot(catalog.catalog())
            val before=book()
            val initial=IssueDraft.start("s","f",dateLabel(day),ids.map {id->before.active().single {it.item.id==id}})
            val form=initial.copy(reason=USE,reference="Тест",
                lines=initial.lines.map {it.copy(amount="1,2")})
            val last=ids.last()
            dao.issue("sold","s",day,SHIP,mapOf(last to "5"))
            val sold=book()
            check(runCatching {dao.issueReviewed(form,false)}.exceptionOrNull() is StaleIssue)
            check(book()==sold && form.latest(sold).getValue(last).after=="0")
            val review=sold.reviewReversal(sold.moves.single {it.action=="sold"})
            dao.reverseIssue("sold",1,review.movements)
            val sameWeight=book()
            check(sameWeight.active().size==2)
            check(runCatching {dao.issueReviewed(form,false)}.exceptionOrNull() is StaleIssue)
            check(book()==sameWeight)
            val updated=form.copy(lines=form.lines.map {
                it.copy(movement=form.latest(sameWeight).getValue(it.item).id)
            })
            val invalid=updated.copy(lines=listOf(updated.lines.first(),updated.lines.last().copy(amount="9")))
            check(runCatching {dao.issueReviewed(invalid,false)}.isFailure)
            check(book()==sameWeight)
            dao.issueReviewed(updated,false)
            val posted=book()
            check(posted.active().all {it.quantity.label()=="3,8"})
            check(dao.actionRows(updated.action).size==2)
            check(runCatching {dao.issueReviewed(updated,false)}.exceptionOrNull() is StaleIssue)
            check(book()==posted)
        }
    }
}
