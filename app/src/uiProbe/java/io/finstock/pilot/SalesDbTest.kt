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
class SalesDbTest {
    private suspend fun receiptExample(block:suspend (PilotDb,Sales,Deal,Deal)->Unit) {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0].copy(opening=0))
            db.tradeDao().saveParty(Party("p","Пример",customer=true))
            val sales=Sales(db)
            val a=Deal("a","p","2026-03-05",service="Консультация")
            val b=a.copy(id="b",service="Замер")
            for(d in listOf(a,b)) {
                sales.create(d,listOf(Sold(d.id,"svc","1","100","услуга")))
                sales.deliver(Handover("done"+d.id,d.id,d.day),emptyMap())
            }
            block(db,sales,a,b)
        }
    }

    @Test fun receiptReviewRejectsAdvanceUsedAfterOpeningBothForms()=runBlocking {
        receiptExample {db,sales,a,b->
            val doc=sales.receipt("p",SettlementInput("",a.day,20000L,"card"),mapOf(a.id to 10000L))
            val state=db.salesState()
            val edit=state.reviewReceipt(doc,"2026-04-02",20000L,mapOf(a.id to 10000L))
            val unlink=state.reviewUnlink(doc)
            sales.assign(doc,mapOf(b.id to 7500L))
            val baseline=db.exportAll()
            for(review in listOf(edit,unlink)) {
                val error=runCatching {sales.changeReceipt(review,"Правка",emptySet())}.exceptionOrNull()
                check(error is ReceiptChanged)
                check(baseline==db.exportAll())
            }
            val current=db.salesState()
            check(current.result(b).due==2500L && current.advance(doc)==2500L)
            check(current.cash.getValue(doc).revision.version==1)
        }
    }

    @Test fun receiptPreviewMatchesReportsAcrossMonthsAndKeepsOtherPayments()=runBlocking {
        receiptExample {db,sales,a,b->
            val march="2026-03-31"
            val april="2026-04-30"
            val may="2026-05-01"
            val doc=sales.receipt("p",SettlementInput("",march,14000L,"card"),mapOf(a.id to 10000L,b.id to 4000L))
            sales.receipt("p",SettlementInput("",april,6000L,"card"),mapOf(b.id to 6000L))
            val original=db.salesState()
            val review=original.reviewReceipt(doc,may,13500L,mapOf(a.id to 9000L,b.id to 4000L))
            check(review.advance==500L && review.effects.map {it.nextDue}==listOf(1000L,0L))
            check(review.effects.map {it.recognized}==listOf(march,april))
            check(review.effects.map {it.nextRecognized}==listOf(null,may))
            check(runCatching {original.reviewReceipt(doc,may,14000L,mapOf(b.id to 4001L))}.isFailure)
            check(runCatching {original.reviewReceipt(doc,may,1L,mapOf(a.id to 100L))}.isFailure)
            sales.changeReceipt(review,"Выписка",emptySet())
            val after=db.analytics()
            val state=after.sales
            check(state.advance(doc)==review.advance && state.trade.book.live.size==2)
            for(line in review.effects) {
                val result=state.result(line.deal)
                check(result.due==line.nextDue && result.recognized==line.nextRecognized)
            }
            check(after.report(a.day,april,methods.first()).revenue.isEmpty())
            val recognized=after.report(may,may,methods.first()).revenue
            check(recognized.single().value==10000L && recognized.single().document==b.id)
            val control=state.revenueCheck(may..may,"",recognized)
            check(control.reconciled && control.result==10000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun unlinkLeavesCashAndOnlyReopensSelectedFutureNotice()=runBlocking {
        receiptExample {db,sales,a,b->
            val future=java.time.LocalDateTime.now().plusDays(2).toString()
            for(id in listOf(a.id,b.id)) sales.setNotice(DueNotice(id,future,"Проверить"))
            val doc=sales.receipt("p",SettlementInput("",a.day,20000L,"card"),mapOf(a.id to 10000L,b.id to 10000L))
            val state=db.salesState()
            val unlink=state.reviewUnlink(doc)
            check(unlink.effects.all {it.nextDue==10000L && it.canResume(System.currentTimeMillis())})
            sales.changeReceipt(unlink,"",setOf(a.id))
            val after=db.salesState()
            check(after.cash==state.cash && after.data.credits.isEmpty() && doc !in after.receipts)
            check(after.data.notices.single { !it.closed }.deal==a.id)
            check(after.result(a).earned==null && after.result(b).due==10000L)
            check(runCatching {sales.changeReceipt(unlink,"",emptySet())}.exceptionOrNull() is ReceiptChanged)
        }
    }

    @Test fun receiptRejectsChangedOrExpiredReminderAndRollsBack()=runBlocking {
        receiptExample {db,sales,a,_->
            val deadline=java.time.LocalDateTime.now().plusDays(1)
            val n=DueNotice(a.id,deadline.toString(),"Сверить")
            sales.setNotice(n)
            val doc=sales.receipt("p",SettlementInput("",a.day,10000L,"card"),mapOf(a.id to 10000L))
            val edit=db.salesState().reviewReceipt(doc,a.day,8000L,mapOf(a.id to 8000L))
            sales.setNotice(n.copy(due=deadline.minusDays(2).toString(),closed=true))
            val baseline=db.exportAll()
            val recent=db.salesState().reviewReceipt(doc,a.day,8000L,mapOf(a.id to 8000L))
            for(review in listOf(edit,recent))
                check(runCatching {sales.changeReceipt(review,"Сумма",setOf(a.id))}.exceptionOrNull() is ReceiptChanged)
            check(db.exportAll()==baseline)
            sales.changeReceipt(recent,"Сумма",emptySet())
            check(db.salesState().result(a).due==2000L && db.salesDao().notices().single().closed)
        }
    }

    @Test fun contactsWarnAcrossDomesticPrefixesWithoutMergingParties() {
        val old=Party("one","Склад","+7 (900) 000-00-01",address="ул. Примерная")
        val new=Party("two","Клиент","8 900 000 00 01",supplier=false,customer=true)
        check(old.matches(new.phone) && new.matches(old.phone) && old.matches("примерная"))
        val similar=new.possibleDuplicates(listOf(old,new,old.copy(id="3",phone="+8 900 000 00 01")))
        check(similar==listOf(old) && old.phone.startsWith("+7"))
        check(new.copy(phone="").possibleDuplicates(listOf(old)).isEmpty())
        check(new.copy(name="склад ",phone="").possibleDuplicates(listOf(old))==listOf(old))
    }

    @Test fun wholeRollPriceNeedsEqualWeightsAndExactRate() {
        val one=PickedUnit("i1","v","s","5")
        val two=one.copy(id="i2",amount="5.00")
        check(listOf(one,two).fromRollPrice("1250")==RollPrice(250000L,"250"))
        check(listOf(one,two.copy(amount="4,5")).fromRollPrice("1250")==RollPrice(250000L,null))
        check(listOf(one.copy(amount="3")).fromRollPrice("100")==RollPrice(10000L,null))
        check(runCatching {listOf(one,one).fromRollPrice("1250")}.isFailure)
    }
    @Test fun customerCardKeepsWorkRemindersAndCashAtSeparateDates()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val dec="2025-12-31"
            val jan="2026-01-03"
            val feb="2026-02-01"
            db.journal().setup(Profile(),legacyWallets[0])
            val s=Sales(db)
            for(id in listOf("a","b")) {
                db.tradeDao().saveParty(Party(id,"Клиент "+id,customer=true))
                s.create(Deal(id,id,jan,service="Уход"),listOf(Sold(id,"pets","1","1000","услуга")))
                db.workshopDao().record(WorkLog("work"+id,id,jan,"Услуга",30))
                s.deliver(Handover("done"+id,id,jan),emptyMap())
                s.setNotice(DueNotice(id,feb+"T12:00","Уточнить"))
            }
            val first=s.receipt("a",SettlementInput("",dec,40000L,"card"),mapOf("a" to 40000L))
            s.receipt("a",SettlementInput("",feb,30000L,"card"),mapOf("a" to 30000L))
            val state=db.salesState()
            val previous=state.historyFor("a",historyRange("2025","",""))
            check(previous.figures.advances.single().document==first && previous.credits.isEmpty())
            check(previous.figures.open.isEmpty() && previous.work.isEmpty())
            val card=state.historyFor("a",historyRange("","03.01.2026","31.01.2026"))
            check(card.work.single().minutes==30 && card.reminders.single().deal=="a")
            check(card.figures.delivered.single().value==100000L && card.figures.received.isEmpty())
            check(card.figures.open.single().value==60000L && card.figures.advances.isEmpty())
            check(state.historyFor("a",historyRange("","","")).figures.open.single().value==30000L)
            check(runCatching {historyRange("26","","")}.isFailure)
            check(runCatching {historyRange("","02.02.2026","01.02.2026")}.isFailure)
        }
    }

    @Test fun stockOffersRespectDatesAndNeverCopyPrivateDetails()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            stock.savePlace(Place("s","Дом"))
            val day="2026-03-01"
            for((id,width) in listOf("A" to "23,5","B" to "9","C" to "11")) {
                cat.createVariant(Variant(id,"film",1,"Плёнка "+id,"295","кг"),mapOf(
                    "material" to "ПВД","width" to width,"gauge" to (if(id=="C") "75" else "80"),"note" to "Секрет"))
                stock.receive("receipt"+id,id,"s",day,"Поставка",START_STOCK,listOf(Intake("5",12345),Intake("5",12345),Intake("4,5",12345)))
            }
            val book=stock.snapshot(cat.catalog())
            val filter=StockSelection("film",mapOf("material" to "ПВД","gauge" to "80"),"width","5","5.00")
            val groups=filter.groups(book,book.active(),"")
            check(groups.map {it.first.id}==listOf("B","A") && groups.all {it.second.size==2})
            check(filter.copy(descending=true).groups(book,book.active(),"").first().first.id=="A")
            check(filter.copy(filters=mapOf("width" to "23.50")).groups(book,book.active(),"").single().first.id=="A")
            check(runCatching {filter.copy(high="4").groups(book,book.active(),"")}.isFailure)
            val (product,rows)=groups.last()
            db.tradeDao().saveParty(Party("p","Покупатель",customer=true))
            val sales=Sales(db)
            sales.create(Deal("one","p",day),listOf(Sold("one","A","1","250","кг")))
            sales.create(Deal("two","p","2026-03-03"),listOf(Sold("two","A","1","270","кг")))
            val dao=db.salesDao()
            val price=dao.stockPrice("p","A","кг",day)
            check(price==PersonalPrice("250",day) && dao.stockPrice("p","A","кг","2026-03-03")?.amount=="270")
            check(dao.stockPrice("p","A","кг","2026-02-28")==null && dao.stockPrice("other","A","кг",day)==null)
            check(dao.stockPrice("p","A","шт",day)==null && dao.stockPrice("p","B","кг",day)==null)
            val (text,total)=book.clientQuote(product,rows,price)
            check(total==250000L && book.clientQuote(product,rows,null).second==295000L)
            check(listOf("Покупатель","Секрет","Дом","Поставка","123,45").none {it in text})
            check("250 ₽/кг" in text && "5 кг, 5 кг" in text)
        }
    }

    @Test fun carrierCutoffShowsAdvancesAndNeverOffsetsCustomerCompensation()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val jan="2026-01-11"
            val feb="2026-02-01"
            val mar="2026-03-11"
            db.journal().setup(Profile(),legacyWallets[0])
            for(id in listOf("A","B")) db.tradeDao().saveParty(Party(id,"Заказчик "+id,customer=true))
            val sales=Sales(db)
            val first=Deal("bill","A",feb,service="Выезд",carrier="Курьер",freight=40000L,compensation=15000L,kg="130")
            val later=first.copy(id="other",day=mar,freight=10000L,compensation=0)
            val direct=first.copy(id="direct",clientPays=true,compensation=0)
            val second=first.copy(id="second",customer="B",freight=6000L,compensation=0)
            for(d in listOf(first,later,direct,second)) {
                sales.create(d,listOf(Sold(d.id,"work","1","1000","услуга")))
                sales.deliver(Handover("done-"+d.id,d.id,d.day),emptyMap())
            }
            sales.payFreight(first.id,SettlementInput(OUTBOUND_FREIGHT,jan,12500L,"card"))
            sales.payFreight(first.id,SettlementInput(OUTBOUND_FREIGHT,mar,27500L,"card"))
            sales.payFreight(later.id,SettlementInput(OUTBOUND_FREIGHT,feb,10000L,"card"))
            sales.receipt("A",SettlementInput("",feb,115000L,"card"),mapOf(first.id to 115000L))
            val a=db.analytics()
            check(!a.carrierClosing("2026-01-10").hasSources)
            val early=a.carrierClosing(jan)
            check(early.prepaid.single().value==12500L && early.due.isEmpty() && early.applied.isEmpty())
            val cut=a.carrierClosing(feb,"A")
            check(cut.charges.single().document==first.id && cut.charges.single().value==40000L)
            check(cut.applied.single().document==early.prepaid.single().document)
            check(cut.applied.single().value==12500L && cut.prepaid.single().value==10000L)
            check(cut.due.single().value==27500L && cut.due.single().origin==ReportOrigin.SALE)
            check(cut.compensation.single().value==15000L)
            check(cut.ownCharges().single().document==first.id && cut.ownCharges().single().value==25000L)
            check(a.carrierClosing(feb).ownCharges().sumKnown()==31000L)
            check(a.carrierClosing(mar,"A").ownCharges().sumKnown()==35000L)
            check(a.carrierClosing(mar).ownCharges().none {it.document==direct.id})
            check(a.customerClosing(feb,"A").due.none {it.document==first.id})
            check(a.dealDetail(first.id,feb,methods.first()).freight.single().amount== -12500L)
            check(a.report(feb,feb,methods.first(),"A").earned.single().value==75000L)
            check(a.carrierClosing(feb).due.sumKnown()==33500L)
            check(a.carrierClosing(feb,"B").due.single().value==6000L)
            val end="2026-02-28"
            val sheet=statementRows(a,end,end,methods.first(),"A")
            check(sheet.table("Отправки на дату").rows.map {it[2]}==listOf("400.00","125.00","275.00","100.00","150.00","250.00"))
            check(sheet.table("Затраты ИП на отправки").rows.single()[3]==first.id)
            check(sheet.table("Осталось перевозчикам").rows.single()[3]==first.id)
            check(sheet.table("Зачтено перевозчикам").rows.single()[3]==early.prepaid.single().document)
            check(sheet.table("Предоплата будущих отправок").rows.single()[3]==cut.prepaid.single().document)
            check(Exchange.write(sheet,report=true).size>500)
            val after=a.carrierClosing(mar,"A")
            check(after.due.isEmpty() && after.prepaid.isEmpty() && after.applied.sumKnown()==50000L)
            check(a.carrierDues.single().document==second.id)
            check(a.book.live.size==4)
        }
    }

    @Test fun splitOrderWithPausedBatchAndTwoReceipts()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val day="2026-03-16"
            db.journal().setup(Profile(),legacyWallets[0])
            seedOrder(db,day)
            val b=Production("batch","kit",1,"16","site","site",orderRef="ORD001")
            Workshop(db).start(b)
            db.workshopDao().pause(b)
            check(db.controlTotals().single {it.startsWith("Производство · ")}.contains("Пауза · этап 1 · batch"))
            finishOrder(db,b.copy(state=PAUSED),day)
            check(db.controlTotals().none {it.startsWith("Производство · ")})
        } finally {db.close()}
    }

    @Test fun directCarrierAndExistingFreightExpenseDoNotDuplicateCosts()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val day="2026-03-01"
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("client","Покупатель",customer=true))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Товар","100","шт"),emptyMap())
            db.stockDao().savePlace(Place("s","Цех"))
            val item=db.stockDao().receive("opening","v","s",day,"",START_STOCK,listOf(Intake("2",20000L))).single()
            val sales=Sales(db)
            val h=Deal("seller","client",day,carrier="Перевозчик",kg="130",freight=40000L,compensation=15000L)
            val direct=h.copy(id="buyer",clientPays=true,compensation=0L)
            for(d in listOf(h,direct)) {
                sales.create(d,listOf(Sold(d.id,"v","1","1000","шт")))
                sales.deliver(Handover("ship/"+d.id,d.id,day,"s"),mapOf(item to "1"))
            }
            val a=db.salesState()
            check(a.result(h).expected==65000L && a.result(direct).expected==90000L)
            check(h.perKg()==308L && j.ledger().live.isEmpty())
            val outstanding=db.analytics()
            check(outstanding.carrierDues.single().document==h.id)
            check(outstanding.carrierDues.single().value==40000L)
            val sheet=statementRows(outstanding,day,day,methods.first()).table("За отправку сейчас")
            check(sheet.rows.single()[2]=="400.00" && sheet.rows.single()[3]==h.id)
            val expense=Draft(kind=0,day=day,wallet="card",label="Отправка",business=true,amount="400")
            j.commit(expense)
            val payment=SettlementInput(OUTBOUND_FREIGHT,day,40000L,"card",expense.document)
            check(runCatching {sales.payFreight(direct.id,payment)}.isFailure)
            check(runCatching {sales.payFreight(h.id,payment.copy(day="2026-03-02"))}.isFailure)
            sales.payFreight(h.id,payment)
            check(runCatching {sales.payFreight(h.id,payment)}.isFailure)
            val report=db.analytics()
            check(report.carrierDues.isEmpty())
            check(report.book.live.size==1 && report.book.balances["card"]==960000L)
            check(report.report(day,day,methods.first()).common.isEmpty())
            check(report.sales.result(h).paid==0L && report.sales.result(h).expected==65000L)
            check(db.inspect(db.exportAll()).same)
            sales.releaseFreight(report.sales.trade.data.links.single())
            check(db.analytics().carrierDues.single().value==40000L)
            check(db.analytics().report(day,day,methods.first()).common.sumKnown()==40000L)
            sales.payFreight(h.id,payment)
            check(j.ledger().live.size==1)
        }
    }

    @Test fun preselectedUnitsAreNotReservedAndCannotSilentlyChange()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("p","Покупатель",customer=true))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Ангар"))
            val day="2026-03-01"
            val ids=dao.receive("r","v","s",day,"",START_STOCK,listOf(Intake("5"),Intake("5"),Intake("4,7")))
            val before=db.salesState()
            val picks=before.stock.active().map {it.pick()}.filterNot {it.id==ids[1]}
            check(picks.quantity()=="9,7")
            check(runCatching {(picks+picks).quantity()}.isFailure)
            val line=Sold("sale","v",picks.quantity(),"295","кг")
            check(line.total()==286150L)
            val sales=Sales(db)
            sales.create(Deal("sale","p",day),listOf(line))
            val current=db.salesState()
            check(current.stock.active().size==3 && current.reviewSelection("sale",picks)==picks)
            check(current.reviewSelection("sale",listOf(picks.first().copy(place="other"))).isEmpty())
            sales.deliver(Handover("a","sale",day,"s"),mapOf(ids[0] to "5"))
            val after=db.salesState()
            check(after.reviewSelection("sale",picks).isEmpty())
            check(after.reviewSelection("sale",picks.filter {it.id==ids[2]}).single().amount=="4,7")
            check(after.reviewSelection("sale",after.stock.active().map {it.pick()}).isEmpty())
            check(after.stock.active().any {it.item.id==ids[1]})
        } finally {db.close()}
    }

    @Test fun clientPricesAndServiceWithoutGoods()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val catalog=db.catalogDao()
            catalog.seed()
            catalog.createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val journal=db.journal()
            journal.setup(Profile(),legacyWallets[0].copy(opening=9000000))
            val trade=db.tradeDao()
            trade.saveParty(Party("p","Покупатель",customer=true))
            trade.saveParty(Party("c","Другой",supplier=false,customer=true))
            val day="2026-03-01"
            val sales=Sales(db)
            val a=Deal("a","p",day)
            sales.create(a,listOf(Sold("a","v","1","250","кг")))
            val s=db.salesState()
            check(s.personal("p","v","кг",day)==PersonalPrice("250",day))
            check(s.personal("c","v","кг",day)==null && s.trade.item("v").price=="295")
            val svc=Deal("svc","p",day,service="Уход")
            sales.create(svc,listOf(Sold("svc","pets","1","2500","услуга")))
            val doc=sales.receipt("p",SettlementInput("",day,260000,"card"),mapOf("svc" to 250000L))
            check(db.salesState().result(svc).earned==null)
            sales.deliver(Handover("done","svc","2026-04-04"),emptyMap())
            check(db.salesState().result(svc).hourly==null)
            db.workshopDao().record(WorkLog("l","svc",day,"Услуга",120))
            val result=db.salesState().result(svc)
            check(result.hourly==125000L && result.recognized=="2026-04-04" && db.stockDao().items().isEmpty())
            val stats=db.analytics()
            val summary=stats.report(day,"2026-04-04",methods.first())
            val comparison=stats.compareWork(summary,"Деятельность").single()
            check(comparison.name=="Услуги" && comparison.hourly==125000L && comparison.hours.label()=="2")
            check(db.inspect(db.exportAll()).same)
            check(db.salesState().advance(doc)==10000L)
            sales.assign(doc,mapOf("a" to 10000L))
            check(db.salesState().advance(doc)==0L && db.salesState().result(a).due==15000L)
            check(runCatching {sales.deliver(Handover("again","svc",day),emptyMap())}.isFailure)
            sales.release(doc)
            check(db.salesState().result(svc).earned==null && journal.ledger().live.size==1)
            sales.receipt("p",SettlementInput("",day,260000,"card",doc),mapOf("svc" to 250000L))
            check(db.salesState().result(svc).hourly==125000L && journal.ledger().live.size==1)
        } finally {db.close()}
    }

    @Test fun orderAndPartialPayment()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0].copy(opening=0))
            db.tradeDao().saveParty(Party("p","Покупатель",customer=true))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Упаковка","100","шт"),emptyMap())
            val day="2026-03-01"
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            val item=stock.receive("r","v","s",day,"Тест",START_STOCK,listOf(Intake("200",1200000))).single()
            val sales=Sales(db)
            val ordered=Ordered("o","v","200","100","шт")
            sales.order(CustomerOrder("o","p",day,"",""),listOf(ordered))
            check(db.controlTotals().single {it.startsWith("Осталось оформить по заказу")}.endsWith("200 шт"))
            val a=Deal("a","p",day,orderId="o")
            val b=a.copy(id="b",freight=40000,compensation=15000,kg="130")
            for(d in listOf(a,b)) sales.create(d,listOf(Sold(d.id,"v","100","100","шт")))
            check(b.perKg()==308L && db.salesState().outstanding(ordered).signum()==0)
            check(runCatching {sales.create(a.copy(id="new"),listOf(Sold("new","v","1","100","шт")))}.isFailure)
            sales.deliver(Handover("x","a",day,"s"),mapOf(item to "60"))
            check(db.salesState().result(a).fulfilled==null)
            val controls=db.controlTotals()
            check(controls.none {it.startsWith("Осталось оформить по заказу")})
            val pending=controls.filter {it.startsWith("Отгрузить · ")}
            check(pending.size==2 && " · 40 шт · " in pending.single {"сделка a ·" in it})
            check(" · 100 шт · " in pending.single {"сделка b ·" in it})
            check(runCatching {sales.deliver(Handover("bad","a",day,"s"),mapOf(item to "60"))}.isFailure)
            sales.deliver(Handover("y","a",day,"s"),mapOf(item to "40"))
            val first=SettlementInput("",day,500000,"card")
            sales.receipt("p",first,mapOf("a" to first.amount))
            val half=db.salesState().result(a)
            check(half.due==500000L && half.earned==null && half.expected==400000L)
            val n=DueNotice("a","2027-01-01T10:00","Проверить")
            sales.setNotice(n)
            check(db.salesDao().notices().single()==n)
            val doc=sales.receipt("p",first.copy(day="2026-04-01",amount=600000),mapOf("a" to 500000L,"b" to 100000L))
            check(db.salesDao().notices().single().closed)
            check(runCatching {sales.setNotice(n)}.isFailure)
            val r=db.salesState().result(a)
            check(r.earned==400000L && r.recognized=="2026-04-01")
            sales.deliver(Handover("z","b",day,"s"),mapOf(item to "100"))
            val second=db.salesState().result(b)
            check(second.expected==375000L && second.due==915000L && second.earned==null)
            val stats=db.analytics()
            val year="2026-01-01".."2026-12-31"
            val report=stats.report(year.start,year.endInclusive,methods.first())
            val orderStats=stats.compareWork(report,"Заказ").single()
            check(orderStats.noTime==1 && orderStats.hourly==null && orderStats.earned.sumKnown()==400000L)
            val revenue=report.revenue
            for(group in listOf("Клиент","Город","Канал")) {
                val g=stats.clientsFor(year,"",group,revenue).single()
                check(g.quantities.getValue("шт").label()=="200" && g.delivered.size==3)
                check(g.delivered.sumKnown()==2000000L && g.open.sumKnown()==915000L)
                check(g.received.sumKnown()==1100000L && g.recognized.sumKnown()==1000000L)
            }
            sales.payFreight("b",SettlementInput("",day,40000,"card"))
            check(db.salesState().result(b)==second)
            check(runCatching {sales.payFreight("b",SettlementInput("",day,40000,"card"))}.isFailure)
            check(db.journal().ledger().balances.getValue("card")==1060000L)
            val original=db.exportAll()
            check(db.inspect(Exchange.read(Exchange.write(original))).same)
            suspend fun reject(table:String,column:String,bad:String,marker:String=table) {
                val wrong=original.copy(sheets=original.sheets.map {t->
                    if(t.name!=table) t else t.copy(rows=t.rows.mapIndexed {i,r->
                        if(i!=0) r else r.toMutableList().apply {set(t.columns.indexOf(column),bad)}
                    })
                })
                val fail=runCatching {db.inspect(Exchange.read(Exchange.write(wrong)))}.exceptionOrNull()
                check(fail is ImportIssue && marker in fail.detail) {"Expected $marker for $column, got $fail"}
                check(db.exportAll().sheets==original.sheets)
            }
            reject("CustomerOrder","due","2026-02-28")
            reject("Ordered","quantity","199")
            reject("Sold","unit","кг")
            reject("Sold","price","0")
            reject("Deal","orderId","unknown")
            reject("Deal","compensation","50000")
            reject("Handover","day","2026-03-02")
            reject("Delivered","delivery","unknown")
            reject("Delivered","quantity","59")
            reject("Delivered","unit","кг")
            reject("Credit","amount","700000")
            reject("DueNotice","deal","unknown")
            sales.release(doc)
            check(db.salesState().result(a)==half)
        } finally {db.close()}
    }
    @Test fun correctionAndPrepaymentAreAtomic()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        val name="receipt-"+uid()+".db"
        fun open()=Room.databaseBuilder(ctx,PilotDb::class.java,name).build()
        val nov="2026-11-25"
        val dec="2026-12-01"
        val jan="2027-01-03"
        val d=Deal("d","p",dec,service="Услуга")
        try {
            open().withDatabase {db->
                db.journal().setup(Profile(),Wallet("w","ИП","RUB",0,nov,true))
                db.tradeDao().saveParty(Party("p","Клиент",customer=true))
                val sales=Sales(db)
                sales.create(d,listOf(Sold("d","svc","1","2500","услуга")))
                val doc=sales.receipt("p",SettlementInput("",nov,250000,"w"),mapOf("d" to 250000L))
                sales.deliver(Handover("done","d",dec),emptyMap())
                check(db.analytics().report(nov,nov,methods[0]).net==0L)
                check(db.salesState().result(d).recognized==dec)
                val before=db.exportAll()
                check(runCatching {sales.correctReceipt(doc,1,jan,150000,mapOf("d" to 200000L),"Ошибка")}.isFailure)
                check(db.exportAll()==before)
                sales.correctReceipt(doc,1,jan,150000,mapOf("d" to 150000L),"Часть суммы")
                check(db.salesState().result(d).due==100000L && db.salesState().result(d).earned==null)
                check(runCatching {sales.correctReceipt(doc,1,jan,250000,mapOf("d" to 250000L),"Старая версия")}.isFailure)
                sales.correctReceipt(doc,2,jan,250000,mapOf("d" to 250000L),"Уточнено")
            }
            open().withDatabase {db->
                val state=db.salesState()
                check(state.result(d).recognized==jan && state.result(d).due==0L)
                val record=state.cash.values.single().revision
                check(record.note=="Уточнено" && db.journal().history(record.document).size==3)
                check(db.analytics().report(nov,dec,methods[0]).net==0L && db.analytics().report(jan,jan,methods[0]).net==250000L)
            }
        } finally {ctx.deleteDatabase(name)}
    }

    @Test fun splitAcrossYearsMultipleUnitsAndCentRounding()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val dec="2025-12-30"
            val jan="2026-01-03"
            db.journal().setup(Profile(),legacyWallets[0])
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Набор","10","шт"),emptyMap())
            val s=Sales(db)
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            val i=stock.receive("in","v","s",dec,"",START_STOCK,listOf(Intake("3",100))).single()
            for(p in listOf("a","b")) db.tradeDao().saveParty(Party(p,p,city="Город",channel=p,customer=true))
            s.create(Deal("goods","a",dec),listOf(Sold("goods","v","3","10.005","шт")))
            s.deliver(Handover("first","goods",dec,"s"),mapOf(i to "1"))
            s.deliver(Handover("last","goods",jan,"s"),mapOf(i to "2"))
            s.create(Deal("svc","b",jan,service="Настройка"),listOf(Sold("svc","service","1","200","услуга")))
            s.deliver(Handover("service","svc",jan),emptyMap())
            val stats=db.analytics()
            fun report(from:String,to:String,group:String)=stats.clientsFor(from..to,"",group,emptyList())
            val byCity=report(jan,jan,"Город").single()
            check(byCity.name=="Город" && byCity.quantities.mapValues {it.value.label()}==mapOf("шт" to "2","услуга" to "1"))
            check(byCity.delivered.sumKnown()==22001L && byCity.recognized.isEmpty())
            check(report(dec,dec,"Город").single().delivered.sumKnown()==1001L)
            check(report(dec,jan,"Канал").associate {it.name to it.delivered.sumKnown()}==mapOf("a" to 3002L,"b" to 20000L))
        }
    }

    @Test fun novemberOrderAdvanceEarnsOnceAfterDecemberShipmentAndRestore()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        fun open()=Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build()
        val nov="2026-11-30"
        val dec="2026-12-01"
        val sale=Deal("sale","p",nov,orderId="order")
        val paid=open().withDatabase {db->
            db.journal().setup(Profile(),Wallet("card","ИП","RUB",0L,nov,true))
            db.tradeDao().saveParty(Party("p","Покупатель",customer=true))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Упаковка","100","шт"),emptyMap())
            db.stockDao().savePlace(Place("s","Склад"))
            db.stockDao().receive("r","v","s",nov,"Тест",START_STOCK,listOf(Intake("10",60000)))
            val sales=Sales(db)
            sales.order(CustomerOrder("order","p",nov,"",""),listOf(Ordered("order","v","10","100","шт")))
            sales.create(sale,listOf(Sold("sale","v","10","100","шт")))
            sales.receipt("p",SettlementInput("",nov,100000,"card"),mapOf("sale" to 100000L))
            val a=db.analytics()
            check(a.book.balances.getValue("card")==100000L)
            check(a.results.getValue("sale").earned==null && a.sales.stock.active().single().remainingCost==60000L)
            check(methods.all {a.report(nov,nov,it).gross==0L})
            Exchange.read(Exchange.write(db.exportAll()))
        }
        val shipped=open().withDatabase {db->
            db.replace(db.inspect(paid))
            val item=db.stockDao().items().single().id
            val sales=Sales(db)
            sales.deliver(Handover("ship","sale",dec,"s"),mapOf(item to "10"))
            check(runCatching {sales.deliver(Handover("again","sale",dec,"s"),mapOf(item to "10"))}.isFailure)
            val code=JournalBackup.recoveryCode()
            FullBackup.open(FullBackup.seal(db.exportAll(),code),code)
        }
        open().withDatabase {db->
            db.replace(db.inspect(shipped))
            val a=db.analytics()
            val r=a.results.getValue("sale")
            check(r.recognized==dec && r.due==0L && r.earned==40000L)
            check(a.sales.stock.active().isEmpty() && a.book.balances.getValue("card")==100000L)
            for(method in methods) {
                check(a.report(nov,nov,method).gross==0L)
                check(a.report(dec,dec,method).gross==40000L)
                check(a.report(nov,dec,method).earned.single().value==40000L)
            }
        }
    }

    @Test fun formerBuyerKeepsSalesReportsAndCanSettleWithoutNewBusiness()=runBlocking {
        receiptExample {db,sales,a,b->
            val first=SettlementInput("",a.day,4000L,"card")
            sales.receipt("p",first,mapOf(a.id to 4000L))
            val old=db.tradeDao().parties().single()
            db.tradeDao().saveParty(old.copy(customer=false))
            val report=db.analytics()
            val data=report.sales
            check(data.clients.isEmpty() && data.historyClients.single().id==old.id)
            val rows=report.clientsFor(a.day..a.day,"","Клиент",emptyList()).single()
            check(rows.open.sumKnown()==16000L && rows.received.sumKnown()==4000L)
            check(rows.delivered.sumKnown()==20000L)
            val printed=statementRows(report,a.day,a.day,methods.first(),"p")
            check(printed.table("Сводка · Клиент").rows.single {it[1].orEmpty().endsWith("Осталось по сделкам на дату")}[2]=="160.00")
            val buyer=data.buyerStatement(a.day,a.day,old.id,old.name)
            check(buyer.table("На конец").rows.size==2)
            check(runCatching {sales.create(a.copy(id="new"),listOf(Sold("new","svc","1","30","услуга")))}.isFailure)
            check(runCatching {sales.receipt("p",first,emptyMap())}.isFailure)
            check(runCatching {sales.receipt("p",first,mapOf(a.id to 1000L))}.isFailure)
            check(db.journal().ledger().live.size==1)
            sales.receipt("p",first.copy(amount=16000L),mapOf(a.id to 6000L,b.id to 10000L))
            val settled=db.salesState()
            check(settled.historyFor("p",a.day..a.day).figures.open.isEmpty())
            check(settled.cash.size==2 && settled.data.deals.all {settled.result(it).recognized==a.day})
        }
    }

    @Test fun formerBuyerPickerDistinguishesOrdersAdvancesAndBothOpeningRoles()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val day="2026-03-31"
            db.journal().setup(Profile(),legacyWallets[0])
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Лента","","шт"),emptyMap())
            val people=listOf("order","cash","old","other","none","active").map {Party(it,"Контакт",customer=true)}
            for(p in people) db.tradeDao().saveParty(p)
            val sales=Sales(db)
            sales.order(CustomerOrder("order1","order",day,"",""),listOf(Ordered("order1","v","1","80","шт")))
            sales.receipt("cash",SettlementInput("",day,2500L,"card"),emptyMap())
            db.addTradeOpening(people[2],true,"1",day,12000L)
            db.addTradeOpening(people[3],false,"1",day,4000L)
            for(p in people.dropLast(1)) db.tradeDao().saveParty(p.copy(customer=false))
            val state=db.salesState()
            val expected=setOf("order","cash","old","active")
            check(db.reportBuyers().keys==expected && state.historyClients.map {it.id}.toSet()==expected)
            check(state.clients.single().id=="active")
            check(state.historyFor("order",day..day).orders.single().id=="order1")
            check(state.historyFor("cash",day..day).figures.advances.sumKnown()==2500L)
            check(state.historyFor("old",day..day).figures.carried.sumKnown()==12000L)
            check(runCatching {state.buyerStatement(day,day,"other","Контакт")}.isFailure)
            check(runCatching {sales.order(CustomerOrder("second","order",day,"",""),listOf(Ordered("second","v","1","80","шт")))}.isFailure)
        }
    }

    @Test fun disabledRolesRetainPriorAndUnappliedSupplierAmounts()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val day="2026-04-01"
            db.journal().setup(Profile(),legacyWallets[0])
            val first=Party("old","Одно имя",customer=true)
            val second=first.copy(id="prepaid")
            val third=first.copy(id="unrelated")
            for(p in listOf(first,second,third)) db.tradeDao().saveParty(p)
            db.addTradeOpening(first,false,"A",day,45000L)
            val input=SettlementInput(SUPPLIER_CASH,day,21000L,"card")
            db.supplierAdvance(second.id,input)
            for(p in listOf(first,second,third)) db.tradeDao().saveParty(p.copy(supplier=false))
            val state=db.tradingState()
            check(state.suppliers.isEmpty() && state.supplierHistoryIds==setOf(first.id,second.id))
            check(state.supplierHistory(first.id,day).total==45000L)
            check(state.supplierHistory(second.id,day).advances==21000L)
            check(runCatching {db.supplierAdvance(second.id,input)}.isFailure)
            check(db.journal().ledger().live.size==1)
        }
    }

    @Test fun formerBuyerHistorySurvivesWorkbookAndProtectedBackup()=runBlocking {
        receiptExample {db,sales,a,_->
            val old=db.tradeDao().parties().single()
            db.catalogDao().seed()
            db.addTradeOpening(old,true,"A",a.day,3500L)
            sales.receipt(old.id,SettlementInput("",a.day,2000L,"card"),mapOf(a.id to 2000L))
            db.tradeDao().saveParty(old.copy(customer=false))
            val original=db.exportAll()
            val code=JournalBackup.recoveryCode()
            for(copy in listOf(Exchange.read(Exchange.write(original)),FullBackup.open(FullBackup.seal(original,code),code))) {
                Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {target->
                    target.replace(target.inspect(copy))
                    val state=target.salesState()
                    check(state.clients.isEmpty() && target.reportBuyers()==mapOf(old.id to old.name))
                    val f=state.historyFor(old.id,a.day..a.day).figures
                    check((f.open+f.carried).sumKnown()==21500L && f.received.sumKnown()==2000L)
                    check(state.buyerStatement(a.day,a.day,old.id,old.name).table("Отдельно · долги до переноса").rows.last()[2]=="35.00")
                    check(target.exportAll().sheets==original.sheets)
                }
            }
        }
    }

    private suspend fun onlyAdvance(block:suspend (PilotDb,Sales,Party,SettlementInput,String)->Unit) {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0].copy(opening=0))
            val p=Party("only","Партнёр",customer=true)
            db.tradeDao().saveParty(p)
            val sales=Sales(db)
            val input=SettlementInput("","2026-03-15",2500L,"card")
            val doc=sales.receipt(p.id,input,emptyMap())
            block(db,sales,p,input,doc)
        }
    }

    @Test fun unlinkThenRelinkExistingIncomeNeverDuplicatesMoney()=runBlocking {
        onlyAdvance {db,sales,p,input,doc->
            db.tradeDao().saveParty(p.copy(customer=false))
            val before=db.salesState()
            sales.changeReceipt(before.reviewUnlink(doc),"",emptySet())
            val state=db.salesState()
            check(state.historyClients.isEmpty() && db.reportBuyers().isEmpty())
            check(state.cash==before.cash && state.trade.book.balances.getValue("card")==2500L)
            val link=input.copy(existing=doc)
            check(runCatching {sales.receipt(p.id,link,emptyMap())}.isFailure)
            db.tradeDao().saveParty(p)
            check(sales.receipt(p.id,link,emptyMap())==doc)
            check(runCatching {sales.receipt(p.id,link,emptyMap())}.isFailure)
            val again=db.salesState()
            check(again.cash==before.cash && again.advance(doc)==2500L)
            check(again.historyFor(p.id,input.day..input.day).figures.received.single().value==2500L)
            check(again.trade.book.balances.getValue("card")==2500L)
        }
    }

    @Test fun unlinkKeepsActiveBuyerAndRejectsObsoletePreviewAfterReassignment()=runBlocking {
        onlyAdvance {db,sales,p,input,doc->
            val other=p.copy(id="other")
            db.tradeDao().saveParty(other)
            val preview=db.salesState().reviewUnlink(doc)
            sales.changeReceipt(preview,"",emptySet())
            val state=db.salesState()
            check(state.historyFor(p.id,input.day..input.day).figures.received.isEmpty())
            check(db.reportBuyers().keys==setOf(p.id,other.id))
            sales.receipt(other.id,input.copy(existing=doc),emptyMap())
            check(runCatching {sales.changeReceipt(preview,"",emptySet())}.exceptionOrNull() is ReceiptChanged)
            val after=db.salesState()
            check(after.cash==state.cash && after.receipts.getValue(doc).party==other.id)
            check(after.historyFor(other.id,input.day..input.day).figures.advances.single().value==2500L)
        }
    }

    @Test fun unlinkDoesNotConfuseOpeningBuyerAndSupplierBalances()=runBlocking {
        onlyAdvance {db,sales,p,input,doc->
            val other=p.copy(id="dual")
            db.tradeDao().saveParty(other)
            db.addTradeOpening(p,false,"S",input.day,4500L)
            db.addTradeOpening(other,true,"B",input.day,3500L)
            val second=sales.receipt(other.id,input,emptyMap())
            for(person in listOf(p,other)) db.tradeDao().saveParty(person.copy(customer=false))
            for(id in listOf(doc,second)) sales.changeReceipt(db.salesState().reviewUnlink(id),"",emptySet())
            val after=db.salesState()
            check(after.receipts.isEmpty() && after.cash.keys==setOf(doc,second))
            check(after.historyClients.single().id==other.id && db.reportBuyers().keys==setOf(other.id))
            check(after.historyFor(other.id,input.day..input.day).figures.carried.sumKnown()==3500L)
            check(after.trade.supplierHistory(p.id,input.day).total==4500L)
            check(after.trade.book.balances.getValue("card")==5000L)
        }
    }
}
