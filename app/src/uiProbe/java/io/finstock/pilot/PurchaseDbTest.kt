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
    @Test fun creditInvoiceAndAdvanceInRublesWithActualForeignDebits()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        fresh().withDatabase { db->
            val day="2026-03-01"
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0],Wallet("usd","Личная","USD",10000L,day,openingRub=830000L))
            db.tradeDao().saveParty(Party("p","Поставщик"))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Лента","200","шт"),emptyMap())
            db.stockDao().savePlace(Place("s","Ангар"))
            val h=Purchase("b",1,"p","p","s",day,8000L)
            val lines=listOf(PurchasePart("v",listOf("10"),160000L,weightKg="1"))
            val paid=SettlementInput("Товар",day,80000,"usd",foreign=1000L)
            val p=Purchases(db)
            check(runCatching {p.receive(h,lines,listOf(paid.copy(foreign=null)))}.isFailure)
            check(db.stockDao().items().isEmpty())
            p.receive(h,lines,listOf(paid))
            check(db.analytics().supplierDues.sumKnown()==88000L)
            check(j.ledger().balances.getValue("usd")==9000L)
            val trip=Draft(kind=0,wallet="usd",day=day,amount="1",business=true,label="Доставка")
            j.commit(trip)
            val link=SettlementInput("Доставка",day,8000L,"usd",trip.document,100L)
            check(runCatching {p.pay("b",link.copy(foreign=200L))}.isFailure)
            p.pay("b",link)
            check(runCatching {p.pay("b",link)}.isFailure)
            val doc=db.supplierAdvance("p",paid.copy(role=SUPPLIER_CASH,amount=88000,foreign=1100))
            db.distributeSupplierPayment(doc,emptyList(),listOf(SupplierShare(doc,"b","Товар",80000)))
            val report=db.analytics()
            check(report.supplierDues.isEmpty() && report.supplierAdvances.sumKnown()==8000L)
            val closing=report.supplierClosing(day)
            check(closing.due.isEmpty() && closing.advances.single().value==8000L)
            check(report.book.live.size==3 && report.book.balances.getValue("usd")==7800L)
            check(report.book.valuation.state.getValue("usd").rub==647400L)
            check(report.report(day,day,methods.first()).common.isEmpty())
            val source=db.exportAll()
            fresh().withDatabase {dest->
                dest.replace(dest.inspect(Exchange.read(Exchange.write(source))))
                check(dest.analytics().supplierDues.isEmpty())
                check(dest.tradingState().remaining(doc)==8000L)
                val broken=source.copy(sheets=source.sheets.map {t->if(t.name!="TradeLink") t else
                    t.copy(rows=t.rows.map {row->row.toMutableList().apply {set(t.columns.indexOf("settledRub"),null)}})})
                check(runCatching {dest.inspect(broken)}.exceptionOrNull() is ImportIssue)
                check(dest.exportAll()==source)
            }
        }
    }

    @Test fun splitSupplierPaymentBeforeGoodsWithoutDoubleCounting()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        fresh().withDatabase { db->
            val day="2026-03-01"
            db.journal().setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("p","Поставщик"))
            db.tradeDao().saveParty(Party("q","Другой"))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Скотч","20","шт"),emptyMap())
            db.stockDao().savePlace(Place("s","Ангар"))
            val entry=SettlementInput(SUPPLIER_CASH,"2026-02-20",85000,"card")
            val id=db.supplierAdvance("p",entry)
            check(runCatching {db.supplierAdvance("p",entry.copy(existing=id))}.isFailure)
            val a=db.analytics()
            check(a.supplierAdvances.sumKnown()==85000L && a.supplierDues.isEmpty())
            check(a.report("2026-02-01",day,methods.first()).common.isEmpty())
            check(db.stockDao().items().isEmpty())
            for(b in listOf("A","B","C")) {
                val party=if(b=="C") "q" else "p"
                val h=Purchase(b,1,party,party,"s",day,5000L)
                Purchases(db).receive(h,listOf(PurchasePart("v",listOf("100"),40000L)))
            }
            val goods=SupplierShare(id,"A","Товар",40000)
            val freight=SupplierShare(id,"A","Доставка",5000)
            val second=goods.copy(bill="B",amount=35000)
            val rows=listOf(goods,freight,second)
            val original=db.exportAll()
            suspend fun apply(parts:List<SupplierShare>)=db.distributeSupplierPayment(id,emptyList(),parts)
            for(bad in listOf(listOf(goods.copy(bill="C")),listOf(goods,goods),listOf(goods.copy(amount=40001)),
                rows+freight.copy(bill="B")+goods.copy(bill="B"),listOf(second.copy(amount=0)),
                listOf(goods,freight,goods.copy(bill="B"),freight.copy(bill="B")))) {
                check(runCatching {apply(bad)}.isFailure)
                check(db.exportAll().sheets==original.sheets)
            }
            apply(rows)
            val result=db.analytics()
            check(result.supplierDues.sumKnown()==55000L && result.supplierAdvances.sumKnown()==5000L)
            check(result.book.live.size==1 && result.book.balances.getValue("card")==915000L)
            check(runCatching {apply(emptyList())}.isFailure)
            check(runCatching {Purchases(db).pay("A",SettlementInput("Товар",day,1,"card"))}.isFailure)
            val saved=db.exportAll()
            fresh().withDatabase {target->
                val snapshot=Exchange.read(Exchange.write(saved))
                target.replace(target.inspect(snapshot))
                check(target.exportAll().sheets==saved.sheets && target.tradingState().remaining(id)==5000L)
                val bad=snapshot.copy(sheets=snapshot.sheets.map {t->
                    if(t.name!="SupplierShare") t else t.copy(rows=t.rows.map {it.dropLast(1)+"999999"})
                })
                check(runCatching {target.inspect(bad)}.isFailure && target.exportAll().sheets==saved.sheets)
            }
            val link=result.sales.trade.data.links.single()
            check(runCatching {db.unlinkAdvance(link)}.isFailure)
            db.distributeSupplierPayment(id,rows,emptyList())
            check(db.analytics().supplierAdvances.sumKnown()==85000L)
            db.unlinkAdvance(link)
            check(db.analytics().supplierAdvances.isEmpty() && db.journal().ledger().live.size==1)
            check(db.supplierAdvance("p",entry.copy(existing=id))==id && db.journal().ledger().live.size==1)
        }
    }

    @Test fun unknownWeightsThenCorrectedFreightConservesCentsAndJournal()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val catalog=db.catalogDao()
            catalog.seed()
            catalog.createVariant(Variant("t","tape",1,"Скотч","20","шт"),emptyMap())
            catalog.createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Склад"))
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val trade=db.tradeDao()
            trade.saveParty(Party("p","Поставщик"))
            trade.saveParty(Party("c","Заправка"))
            val day="2026-03-01"
            val fuel=Draft(kind=0,wallet="card",amount="100,01",day=day,business=true,label="Поездка за сырьём")
            j.commit(fuel)
            check(db.analytics().report(day,day,methods.first()).common.sumKnown()==10001L)
            val h=Purchase("b",1,"p","c","s",day,10001L)
            val p=Purchases(db)
            val lines=listOf(PurchasePart("t",listOf("100"),10000),PurchasePart("v",listOf("2","3"),50000))
            val trip=SettlementInput("Доставка",day,10001L,"card",fuel.document)
            p.receive(h,lines,listOf(trip))
            check(dao.items().all {it.cost==null})
            val pending=db.analytics().supplierClosing(day).inbound
            check(pending.pendingWeight.single().value==10001L && pending.due.isEmpty())
            check(pending.applied.single().document==fuel.document)
            val before=statementRows(db.analytics(),day,day,methods.first())
            check(before.table("Доставка до склада на дату").rows.last()[2]=="100.01")
            check(before.table("Доставка по строкам").rows.all {it[2]=="Нет полной оценки"})
            check(before.table("Зачтено до склада").rows.single()[3]==fuel.document)
            check(trade.trading().invoice(h).freightBasis().contains("массу"))
            check(db.analytics().report(day,day,methods.first()).common.isEmpty())
            check(runCatching {p.receive(h.copy(id="again"),lines,listOf(trip))}.isFailure)
            val prices=lines.map {it.total}
            p.revise("b",1,prices,listOf("5","5"),10001L,"c","Взвесили")
            val original=trade.trading().invoice(h.copy(version=2))
            check(original.lines.sumOf {requireNotNull(it.shipping)}==10001L)
            check(kotlin.math.abs(original.lines[0].shipping!!-5000L)<=1)
            p.revise("b",2,prices,listOf("15","5"),10001L,"c","Уточнили массу упаковки")
            val corrected=trade.trading().invoice(h.copy(version=3))
            check(corrected.lines.map {it.shipping}==listOf(7501L,2500L))
            val assigned=db.analytics().supplierClosing(day).inbound
            check(assigned.pendingWeight.isEmpty() && assigned.charges.single().value==10001L)
            check(assigned.applied.sumKnown()==10001L && assigned.due.isEmpty())
            val updated=statementRows(db.analytics(),day,day,methods.first())
            check(updated.table("Доставка до склада на дату").rows.last()[2]=="0.00")
            check(updated.table("Доставка по строкам").rows.map {it[2]}==listOf("75.01","25.00"))
            check(corrected.freightBasis()=="Масса · 20 кг · доставка 5,00 ₽/кг")
            check(dao.items().sumOf {requireNotNull(it.cost)}==70001L)
            check(j.ledger().live.size==1 && j.ledger().balances.getValue("card")==989999L)
            check(runCatching {p.revise("b",3,prices,listOf("15","6"),10001L,"c","Несовпадение")}.isFailure)
            check(trade.trading().latest.single().version==3 && dao.items().size==3)
            check(trade.trading().invoice(h.copy(version=2))==original)
        } finally {db.close()}
    }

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
            val before=db.exportAll()
            val prices=lines.map {it.total}
            suspend fun change(date:String)=p.revise("b",2,prices,listOf("",""),400000,"c","Дата накладной",date)
            check(runCatching {change("2026-03-02")}.isFailure)
            check(db.exportAll().sheets==before.sheets)
            change("2026-02-28")
            val revised=stock.snapshot(products)
            check(revised.on("2026-02-27").isEmpty())
            check(revised.on("2026-02-28").sumOf {it.remainingCost!!}==4000000L)
            check(revised.on(day).sumOf {it.remainingCost!!}==3960000L)
            check(trade.trading().purchases.map {it.day}==listOf("2026-02-28",day,day))
            check(journal.ledger().live.map {it.revision.day}.sorted()==listOf("2026-02-25",day))
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            check(runCatching {change(day)}.isFailure)
            val a=stock.receive("1","v","h",day,"",START_STOCK,listOf(Intake("10",180000))).single()
            val b=stock.receive("2","v","h",day,"",START_STOCK,listOf(Intake("12",252000))).single()
            stock.issue("3","h",day,SHIP,mapOf(b to "12"))
            val results=db.analytics().compareCosts("v","h",day,354000)
            check(results.map {it.used}==listOf(252000L,235636L,222000L))
            check(results.map {it.profit}==listOf(102000L,118364L,132000L))
            check(results.all {it.used!! + it.left!! == 432000L})
            check(stock.snapshot(products).active().single { it.item.place=="h" }.item.id==a)
            val incomplete=splitPurchase(listOf(PurchasePart("a",listOf("2"),10,"10"),PurchasePart("b",listOf("1"),5)),50)
            check(incomplete.all { it.total(0)==null })
        } finally {db.close()}
    }

    @Test fun deliveryCutoffCountsOnlyAllocatedFreightOnReceivedInvoices()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val jan="2026-01-25"
            val feb="2026-02-14"
            val mar="2026-03-10"
            db.journal().setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("p","Поставщик"))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Лента","20","шт"),emptyMap())
            db.stockDao().savePlace(Place("s","Ангар"))
            val doc=db.supplierAdvance("p",SettlementInput(SUPPLIER_CASH,jan,30000L,"card"))
            val orders=Purchases(db)
            val bill=Purchase("one",1,"p","p","s",feb,15000L)
            val row=PurchasePart("v",listOf("5"),10000L,weightKg="2")
            orders.receive(bill,listOf(row))
            orders.receive(bill.copy(id="two",day=mar,freight=8000L),listOf(row))
            db.distributeSupplierPayment(doc,emptyList(),listOf(SupplierShare(doc,"one","Товар",10000L),
                SupplierShare(doc,"one","Доставка",12000L),SupplierShare(doc,"two","Доставка",8000L)))
            orders.pay("one",SettlementInput("Доставка",mar,3000L,"card"))
            val a=db.analytics()
            val before=a.supplierClosing(jan)
            check(before.inbound.charges.isEmpty() && before.inbound.applied.isEmpty())
            check(before.advances.single().value==30000L)
            val middle=a.supplierClosing(feb)
            check(middle.inbound.charges.single().value==15000L)
            check(middle.inbound.applied.single().document==doc && middle.inbound.applied.single().value==12000L)
            check(middle.inbound.due.single().value==3000L && middle.advances.single().value==8000L)
            val part=a.invoiceCredits("one","Доставка",feb).single()
            check(part.shared && part.amount==12000L && part.row.amount == -30000L)
            val last=a.supplierClosing(mar).inbound
            check(last.charges.sumKnown()==23000L && last.applied.sumKnown()==23000L && last.due.isEmpty())
            check(last.applied.count {it.document==doc}==2)
            val allocations=statementRows(a,mar,mar,methods.first()).table("Зачтено до склада").rows.filter {it[3]==doc}
            check(allocations.size==2 && allocations.all {it[0]==jan})
            check(allocations.any {it[2]=="120.00" && "накладная one" in it[1].orEmpty()})
            check(allocations.any {it[2]=="80.00" && "накладная two" in it[1].orEmpty()})
            check(a.invoiceCredits("one","Доставка",mar).map {it.amount}==listOf(12000L,3000L))
            check(a.invoiceCredits("one","Товар",mar).single().amount==10000L)
            check(db.journal().ledger().live.size==2)
        }
    }

    @Test fun supplierCutoffSeparatesLinkedAndSharedPrepaymentsFromLateFreight()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val feb="2026-02-12"
            val mar="2026-03-04"
            val apr="2026-04-02"
            db.journal().setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("p","Поставщик"))
            db.tradeDao().saveParty(Party("c","Перевозчик"))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Лента","200","шт"),emptyMap())
            db.stockDao().savePlace(Place("s","Ангар"))
            val deposit=db.supplierAdvance("p",SettlementInput(SUPPLIER_CASH,feb,70000L,"card"))
            val p=Purchases(db)
            val first=Purchase("first",1,"p","c","s",mar,8000L)
            val goods=PurchasePart("v",listOf("5"),80000L,weightKg="2")
            p.receive(first,listOf(goods),listOf(SettlementInput("Товар",feb,30000L,"card")))
            p.receive(first.copy(id="second",day=apr,freight=0),listOf(goods.copy(total=20000L)))
            db.distributeSupplierPayment(deposit,emptyList(),listOf(SupplierShare(deposit,"first","Товар",50000L),
                SupplierShare(deposit,"second","Товар",20000L)))
            p.pay("first",SettlementInput("Доставка",apr,8000L,"card"))
            val a=db.analytics()
            check(!a.supplierClosing("2026-02-11").hasSources)
            val early=a.supplierClosing(feb)
            check(early.due.isEmpty() && early.advances.map {it.value!!}.sorted()==listOf(30000L,70000L))
            val cut=a.supplierClosing(mar)
            check(cut.advances.single().document==deposit && cut.advances.single().value==20000L)
            val freight=cut.due.single()
            check(freight.purchaseThrough==mar && freight.purchaseRole=="Доставка" && freight.document=="first")
            check(freight.value==8000L && "Перевозчик" in freight.title)
            val end="2026-03-31"
            val report=statementRows(a,end,end,methods.first())
            check(report.table("Закупки на дату").rows.map {it[2]}==listOf("80.00","200.00"))
            check(report.table("Долги по закупкам на дату").rows.single()[3]=="first")
            check(report.table("Предоплаты по закупкам на дату").rows.single()[3]==deposit)
            check(Exchange.write(report,report=true).size>500)
            val settled=a.supplierClosing(apr)
            check(settled.hasSources && settled.due.isEmpty() && settled.advances.isEmpty())
            check(a.supplierDues.isEmpty() && a.supplierAdvances.isEmpty())
            check(a.book.live.size==3 && a.book.balances.getValue("card")==892000L)
        }
    }

    private fun openingDb()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
    private val both=Party("contact:dual","Контрагент А",customer=true,supplier=true)
    private val cutoff="2026-03-31"
    private val next="2026-04-01"
    private suspend fun prepareOpening(db:PilotDb) {
        db.journal().setup(Profile(),legacyWallets.first(),legacyWallets.last())
        db.tradeDao().saveParty(both)
        db.catalogDao().seed()
    }

    @Test fun openingTradeDebtsSeparateRolesWithoutRecreatingSalesPurchasesOrCash()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val income=db.addTradeOpening(both,true,"А  71",cutoff,30000L)
            val cost=db.addTradeOpening(both,false,"А 71",cutoff,70000L)
            check(income.id!=cost.id && income.checkPrincipal()==TradeKey(both.id,true,"А 71"))
            check(runCatching {db.addTradeOpening(both,true," а 71 ",next,20000L)}.isFailure)
            check(runCatching {db.addTradeOpening(both.copy(name="Другой"),true,"2",next,100L)}.isFailure)
            val a=db.analytics()
            check(a.book.live.isEmpty() && a.book.balances.getValue("card")==1000000L)
            check(a.sales.trade.tender==a.sales.trade.tender.filterNot {it.isTradeOpening})
            check(a.sales.data.deals.isEmpty() && a.sales.trade.data.purchases.isEmpty() && db.stockDao().items().isEmpty())
            check(a.book.walletPeriods("2026-03-30".."2026-03-30").tradeDues(true).isEmpty())
            val at=a.book.walletPeriods(cutoff..cutoff)
            check(at.moneyAccounts().size==2 && at.loanAccounts().isEmpty())
            check(at.tradeDues(true,both.id).single().value==30000L && at.tradeDues(false).single().value==70000L)
            check(at.tradeDues(true,"other").isEmpty())
        }
    }

    @Test fun openingSettlementsRollBackInvalidTransfersAndSupportCancellation()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val j=db.journal()
            val debt=db.addTradeOpening(both,true,"1",cutoff,30000L)
            val supplier=db.addTradeOpening(both,false,"1",cutoff,70000L)
            val row=debt.tradePayment("card",next,11000L)
            for(bad in listOf(row.copy(day=cutoff),row.copy(fee="1"),row.copy(target=supplier.id),
                row.copy(amount="301"),row.copy(wallet="card",target=debt.id),row.copy(kind=0,target="",label="Еда"),
                row.copy(target="cash",received="110"))) {
                check(runCatching {j.commit(bad)}.isFailure)
                check(j.ledger().live.isEmpty() && j.ledger().balances.getValue(debt.id)==30000L)
            }
            check(j.commit(row) && !j.commit(row))
            val edited=j.history(row.document).first().edit()
            check(runCatching {j.commit(edited.copy(amount="401",received="401"))}.isFailure)
            check(j.ledger().balances.getValue(debt.id)==19000L)
            check(j.commit(edited,cancel=true))
            check(j.ledger().balances.getValue(debt.id)==30000L && j.ledger().balances.getValue("card")==1000000L)
        }
    }

    @Test fun openingDebtReportsReconcileAcrossPartialAndFinalPayments()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val c=db.addTradeOpening(both,true,"A1",cutoff,30000L)
            val s=db.addTradeOpening(both,false,"A1",cutoff,70000L)
            val j=db.journal()
            check(j.commit(c.tradePayment("card",next,11000L)))
            check(j.commit(s.tradePayment("card",next,20000L)))
            val last="2026-04-02"
            check(j.commit(c.tradePayment("card",last,19000L)))
            check(j.commit(s.tradePayment("card",last,50000L)))
            val a=db.analytics()
            check(a.book.balances.getValue("card")==960000L && a.book.live.all {it.revision.kind==2})
            val partial=statementRows(a,next,next,methods.first())
            check(partial.table("До переноса · мне должны").rows.single()[2]=="190.00")
            check(partial.table("До переноса · я должен").rows.single()[2]=="500.00")
            check(partial.table("Погашения старых долгов").rows.size==2)
            check(partial.table("Движения").rows.size==2 && partial.sheets.none {it.name.startsWith("Займы")})
            val report=statementRows(a,next,last,methods.first())
            check(report.table("До переноса · мне должны").rows.isEmpty())
            check(report.table("До переноса · я должен").rows.isEmpty())
            check(report.table("Погашения старых долгов").rows.size==4)
            check(a.report(next,last,methods.first(),"").revenue.isEmpty())
            check(Exchange.write(report,true).isNotEmpty())
        }
    }

    @Test fun buyerSeesOnlyOwnPriorDebtWithAnonymousNumbers()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val other=both.copy(id="second",name="Другой покупатель")
            db.tradeDao().saveParty(other)
            val c=db.addTradeOpening(both,true,"СЕКРЕТ",cutoff,30201L)
            db.addTradeOpening(both,false,"СЕКРЕТ",cutoff,70000L)
            db.addTradeOpening(other,true,"СЕКРЕТ",cutoff,90000L)
            check(db.journal().commit(c.tradePayment("card",next,11000L)))
            val a=db.analytics()
            val snapshot=a.sales.buyerStatement(next,next,both.id,both.name)
            val lines=snapshot.table("Отдельно · долги до переноса").rows
            check(lines.map {it[2]}==listOf("302.01","110.00","192.01") && lines.all {it[3]=="Д1"})
            check(listOf("СЕКРЕТ",both.name,other.name,both.id,"700.00","900.00","Карта").none {it in snapshot.toString()})
            val internal=statementRows(a,next,next,methods.first(),both.id)
            check(internal.table("До переноса · мне должны").rows.single()[2]=="192.01")
            check(internal.sheets.none {it.name=="До переноса · я должен"})
        }
    }

    @Test fun tradeOpeningRoundTripRejectsOrphanAndWrongPrincipal()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val c=db.addTradeOpening(both,false,"Т-1",cutoff,75000L)
            check(db.journal().commit(c.tradePayment("card",next,15000L)))
            val raw=db.exportAll()
            val code=JournalBackup.recoveryCode()
            val copy=FullBackup.open(FullBackup.seal(Exchange.read(Exchange.write(raw)),code),code)
            openingDb().withDatabase {target->
                target.replace(target.inspect(copy))
                check(target.journal().ledger().balances.getValue(c.id)==-60000L)
                for(broken in listOf("Party","Wallet")) {
                    val changed=copy.copy(sheets=copy.sheets.map {t->
                        if(t.name!=broken) t else if(broken=="Party") t.copy(rows=emptyList()) else
                            t.copy(rows=t.rows.map {r->if(c.id !in r) r else r.toMutableList().apply {
                                set(t.columns.indexOf("opening"),"75000")
                            }})
                    })
                    check(runCatching {target.inspect(changed)}.isFailure)
                    check(target.exportAll().sheets==raw.sheets)
                }
            }
        }
    }

    private suspend fun Journal.review(entry:Wallet,value:Long):TradeOpeningChange =
        ledger().reviewTradeOpening(entry.id,value,tradeOpeningChanges().filter {it.source==TRADE_CHANGE_SOURCE+entry.id})

    @Test fun correctionOfPartlyPaidOpeningRebuildsReportsWithoutAnotherTransfer()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val j=db.journal()
            val debt=db.addTradeOpening(both,true,"П-7",cutoff,30000L)
            val other=db.addTradeOpening(both,false,"П-7",cutoff,46000L)
            check(j.commit(debt.tradePayment("card",next,11000L)))
            val before=j.ledger()
            val preview=j.review(debt,25000L)
            check(preview.paid==11000L && preview.before==19000L && preview.after==14000L)
            check(j.ledger().balances==before.balances && j.tradeOpeningChanges().isEmpty())
            j.correctTradeOpening(preview,"Уточнение суммы")
            val after=j.ledger()
            check(after.live==before.live && after.balances.getValue("card")==1011000L)
            check(after.balances.getValue(other.id)==-46000L)
            check(after.walletPeriods(cutoff..cutoff).tradeDues(true).single().value==25000L)
            check(after.walletPeriods(next..next).tradeDues(true).single().value==14000L)
            val report=db.analytics().sales.buyerStatement(next,next,both.id,both.name)
            check(report.table("Отдельно · долги до переноса").rows.map {it[2]}==listOf("250.00","110.00","140.00"))
            check("Уточнение суммы" !in report.toString() && "П-7" !in report.toString())
            check(runCatching {j.correctTradeOpening(preview,"Повтор")}.isFailure)
            check(j.tradeOpeningChanges().size==1)
        }
    }

    @Test fun changedPaymentOrRevisionInvalidatesPriorOpeningReview()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val j=db.journal()
            val debt=db.addTradeOpening(both,false,"Т-4",cutoff,30000L)
            val stale=j.review(debt,16000L)
            check(j.commit(debt.tradePayment("card",next,12000L)))
            check(runCatching {j.correctTradeOpening(stale,"Старый расчёт")}.isFailure)
            check(runCatching {j.review(debt,11999L)}.isFailure)
            val seen=j.review(debt,16000L)
            check(runCatching {j.correctTradeOpening(seen,"   ")}.isFailure)
            check(j.tradeOpeningChanges().isEmpty())
            j.correctTradeOpening(j.review(debt,12000L),"Закрыто")
            check(j.ledger().balances.getValue(debt.id)==0L)
            j.correctTradeOpening(j.review(debt,30000L),"Восстановлен долг")
            check(runCatching {j.correctTradeOpening(seen,"Сумма снова совпала")}.isFailure)
            val state=db.tradingState()
            check(state.book.balances.getValue(debt.id)==-18000L && state.book.balances.getValue("card")==988000L)
            check(state.openingChanges.getValue(debt.id).map {it.line}==listOf(1,2))
        }
    }

    @Test fun zeroOpeningRequiresCancellationEvidenceAndCanBeReinstated()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val j=db.journal()
            val debt=db.addTradeOpening(both,false,"Т-3",cutoff,30000L)
            check(runCatching {j.review(legacyWallets.first(),10000L)}.isFailure)
            j.correctTradeOpening(j.review(debt,0L),"Повторный ввод")
            val canceled=j.ledger()
            check(canceled.live.isEmpty() && canceled.walletPeriods(next..next).tradeDues(false).isEmpty())
            check(runCatching {j.commit(debt.tradePayment("card",next,1L))}.isFailure)
            val saved=db.exportAll()
            val stripped=saved.copy(sheets=saved.sheets.map {if(it.name=="SourceRow") it.copy(rows=emptyList()) else it})
            check(runCatching {db.inspect(stripped)}.exceptionOrNull() is ImportIssue)
            check(db.inspect(Exchange.read(Exchange.write(saved))).same)
            j.correctTradeOpening(j.review(debt,5000L),"Проверено повторно")
            check(j.ledger().balances.getValue(debt.id)==-5000L)
            check(j.ledger().live.isEmpty())
        }
    }

    @Test fun amendedTradeOpeningRoundTripChecksContinuityAndLastAmount()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val j=db.journal()
            val debt=db.addTradeOpening(both,true,"A1",cutoff,20000L)
            j.correctTradeOpening(j.review(debt,31000L),"Получен акт")
            j.correctTradeOpening(j.review(debt,29000L),"Исправлена опечатка")
            val original=db.exportAll()
            val key=JournalBackup.recoveryCode()
            val snapshot=FullBackup.open(FullBackup.seal(Exchange.read(Exchange.write(original)),key),key)
            openingDb().withDatabase {target->
                target.replace(target.inspect(snapshot))
                check(target.tradingState().openingChanges==db.tradingState().openingChanges)
                for((field,value) in listOf("line" to "3","note" to "","source" to "trade-opening/unknown",
                    "raw" to (cutoff+"|31001|29000"),"raw" to (cutoff+"|31000|29001"))) {
                    val damaged=snapshot.copy(sheets=snapshot.sheets.map {t->
                        if(t.name!="SourceRow") t else t.copy(rows=t.rows.mapIndexed {index,r->
                            if(index==0) r else r.toMutableList().apply {set(t.columns.indexOf(field),value)}
                        })
                    })
                    check(runCatching {target.inspect(damaged)}.exceptionOrNull() is ImportIssue)
                    check(target.exportAll().sheets==original.sheets)
                }
            }
        }
    }

    @Test fun cardKeepsPriorDebtDistinctFromNewDealsAndAdvances()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val old=db.addTradeOpening(both,true,"1",cutoff,30000L)
            db.addTradeOpening(both,false,"1",cutoff,70000L)
            check(db.journal().commit(old.tradePayment("card",next,11000L)))
            val sales=Sales(db)
            sales.create(Deal("current",both.id,cutoff,service="Замер"),
                listOf(Sold("current","visit","1","100","услуга")))
            sales.receipt(both.id,SettlementInput("",next,3000L,"card"),emptyMap())
            val state=db.salesState()
            check(state.trade.book.carriedDebt(both.id)==CarriedDebt(19000L,70000L))
            fun on(day:String)=state.historyFor(both.id,day..day).figures
            check(on("2026-03-30").carried.isEmpty())
            check(on(cutoff).carried.single().value==30000L)
            val summary=on(next)
            check(summary.open.single().value==10000L && summary.carried.single().settlement==old.id)
            check((summary.open+summary.carried).sumKnown()==29000L)
            check(summary.received.sumKnown()==3000L && summary.advances.sumKnown()==3000L)
            check(summary.delivered.isEmpty() && summary.recognized.isEmpty())
        }
    }

    @Test fun carriedDebtsGroupByPartyIdentityCityAndChannel()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val a=both.copy(city="Город",channel="Магазин")
            val b=a.copy(id="b",channel="Сайт")
            val c=b.copy(id="c",city="Другой")
            for(p in listOf(a,b,c)) db.tradeDao().saveParty(p)
            val preview=tradeOpening(b,true,"1",cutoff,20000L,db.journal().wallets())
            val first=db.addTradeOpening(a,true,"1",cutoff,10000L)
            check(runCatching {db.addTradeOpening(b,true,"1",cutoff,20000L,preview)}.isFailure)
            val updated=tradeOpening(b,true,"1",cutoff,20000L,db.journal().wallets())
            val second=db.addTradeOpening(b,true,"1",cutoff,20000L,updated)
            val third=db.addTradeOpening(c,true,"1",cutoff,30000L)
            check(listOf(first,second,third).map {it.name}.distinct().size==3)
            check(second.name.endsWith("№2") && third.name.endsWith("№3"))
            check(runCatching {db.addTradeOpening(b,true," 1 ",next,25000L)}.isFailure)
            db.addTradeOpening(b,false,"2",cutoff,70000L)
            val report=db.analytics()
            fun group(label:String,who:String="")=report.clientsFor(next..next,who,label,emptyList())
            check(group("Клиент",b.id).single().carried.single().value==20000L)
            check(group("Город").single {it.name=="Город"}.carried.sumKnown()==30000L)
            val site=group("Канал").single {it.name=="Сайт"}
            check(site.carried.sumKnown()==50000L)
            check(site.carried.map {TradeKey.parse(it.settlement).party}.toSet()==setOf(b.id,c.id))
            check(site.open.isEmpty() && site.received.isEmpty())
        }
    }

    @Test fun customerSummaryExportsPriorOnlyContactWithExactCents()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val w=db.addTradeOpening(both,true,"1",cutoff,30001L)
            check(db.journal().commit(w.tradePayment("card",next,10002L)))
            val a=db.analytics()
            val full=statementRows(a,next,next,methods.first())
            for(label in listOf("Клиент","Город","Канал")) {
                val rows=full.table("Сводка · "+label).rows
                check(rows.single {it[1].orEmpty().endsWith("Долг до переноса на дату")}[2]=="199.99")
                check(rows.single {it[1].orEmpty().endsWith("Признанная выручка")}[2]=="0.00")
            }
            val scoped=statementRows(a,cutoff,cutoff,methods.first(),both.id)
            check(scoped.table("Сводка · Клиент").rows.last()[2]=="300.01")
            check(scoped.table("До переноса · мне должны").rows.single()[2]=="300.01")
        }
    }

    @Test fun customerCardRebuildsAfterOpeningCorrectionAndFinalPayment()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val j=db.journal()
            val w=db.addTradeOpening(both,true,"1",cutoff,30000L)
            check(j.commit(w.tradePayment("card",next,11000L)))
            j.correctTradeOpening(j.review(w,25000L),"Акт")
            val corrected=db.salesState()
            check(corrected.trade.book.carriedDebt(both.id)==CarriedDebt(14000L,0L))
            check(corrected.historyFor(both.id,cutoff..cutoff).figures.carried.single().value==25000L)
            val later="2026-04-02"
            check(j.commit(w.tradePayment("card",later,14000L)))
            val closed=db.salesState()
            check(closed.trade.book.carriedDebt(both.id)==CarriedDebt(0L,0L))
            check(closed.historyFor(both.id,next..next).figures.carried.single().value==14000L)
            check(closed.historyFor(both.id,next..later).figures.carried.isEmpty())
            check(closed.receipts.isEmpty() && closed.data.deals.isEmpty())
        }
    }

    private suspend fun supplierFixture(db:PilotDb) {
        prepareOpening(db)
        db.catalogDao().createVariant(Variant("v","tape",1,"Лента","200","шт"),emptyMap())
        db.stockDao().savePlace(Place("s","Ангар"))
    }

    @Test fun supplierCardSeparatesGoodsFreightOldDebtAndCustomerAdvance()=runBlocking {
        openingDb().withDatabase {db->
            supplierFixture(db)
            val debt=db.addTradeOpening(both,false,"1",cutoff,30000L)
            db.addTradeOpening(both,true,"1",cutoff,90000L)
            val purchases=Purchases(db)
            val line=PurchasePart("v",listOf("5"),80000L,weightKg="2")
            purchases.receive(Purchase("one",1,both.id,both.id,"s",cutoff,8000L),listOf(line),
                listOf(SettlementInput("Товар",cutoff,30000L,"card")))
            Sales(db).receipt(both.id,SettlementInput("",cutoff,12000L,"card"),emptyMap())
            check(db.journal().commit(debt.tradePayment("card",next,11000L)))
            purchases.pay("one",SettlementInput("Доставка",next,8000L,"card"))
            val report=db.analytics()
            val state=report.sales.trade
            val march=state.supplierHistory(both.id,cutoff)
            check(march.goods==50000L && march.freight==8000L && march.prior==30000L)
            check(march.total==88000L && march.advances==0L && march.debits.single().link.role=="Товар")
            val april=state.supplierHistory(both.id,next)
            check(april.total==69000L && april.prior==19000L && april.freight==0L)
            check(april.debits.size==2 && april.charges.size==2)
            check(april.goods==report.supplierClosing(next).due.sumKnown())
            check(report.customerClosing(next,both.id).advances.sumKnown()==12000L)
        }
    }

    @Test fun supplierCardKeepsNamesakesAndRevisedCarrierDistinct()=runBlocking {
        openingDb().withDatabase {db->
            supplierFixture(db)
            val other=both.copy(id="other")
            db.tradeDao().saveParty(other)
            val p=Purchases(db)
            p.receive(Purchase("one",1,both.id,other.id,"s",cutoff,5000L),
                listOf(PurchasePart("v",listOf("5"),80000L,weightKg="2")))
            val original=db.tradingState()
            check(original.supplierHistory(other.id,cutoff).charges.single().role=="Доставка")
            check(original.supplierHistory(both.id,cutoff).charges.single().role=="Товар")
            p.revise("one",1,listOf(83000L),listOf("2"),6000L,both.id,"Новая накладная")
            val updated=db.tradingState()
            check(updated.supplierHistory(other.id,cutoff).charges.isEmpty())
            val result=updated.supplierHistory(both.id,cutoff)
            check(result.total==89000L && result.charges.size==2)
            check(runCatching {updated.supplierHistory("",cutoff)}.isFailure)
            check(runCatching {updated.supplierHistory(both.id,"2026-02-30")}.isFailure)
        }
    }

    @Test fun supplierCardCountsOnePaymentOnceAcrossGoodsAndShipping()=runBlocking {
        openingDb().withDatabase {db->
            supplierFixture(db)
            val doc=db.supplierAdvance(both.id,SettlementInput(SUPPLIER_CASH,"2026-03-01",70000L,"card"))
            val p=Purchases(db)
            val h=Purchase("one",1,both.id,both.id,"s",cutoff,8000L)
            val line=PurchasePart("v",listOf("5"),50000L,weightKg="2")
            p.receive(h,listOf(line))
            p.receive(h.copy(id="two",day=next,freight=0L),listOf(line))
            db.distributeSupplierPayment(doc,emptyList(),listOf(SupplierShare(doc,"one","Товар",50000L),
                SupplierShare(doc,"one","Доставка",8000L),SupplierShare(doc,"two","Товар",12000L)))
            val state=db.tradingState()
            val before=state.supplierHistory(both.id,"2026-03-01")
            check(before.charges.isEmpty() && before.advances==70000L)
            val during=state.supplierHistory(both.id,cutoff)
            check(during.debits.single().unused==12000L && during.total==0L)
            val after=state.supplierHistory(both.id,next)
            check(after.debits.single().unused==0L && after.total==38000L && after.freight==0L)
            check(db.journal().ledger().live.size==1)
        }
    }

    @Test fun supplierCardUsesRublesForForeignPrepaymentAfterRestore()=runBlocking {
        openingDb().withDatabase {db->
            supplierFixture(db)
            val j=db.journal()
            j.addWallet(Wallet("usd","Валюта","USD",10000L,cutoff,openingRub=830000L))
            Purchases(db).receive(Purchase("one",1,both.id,null,"s",next,0L),
                listOf(PurchasePart("v",listOf("5"),81000L,weightKg="2")),
                listOf(SettlementInput("Товар",cutoff,80000L,"usd",foreign=1000L)))
            val copy=Exchange.read(Exchange.write(db.exportAll()))
            openingDb().withDatabase {other->
                other.replace(other.inspect(copy))
                val state=other.tradingState()
                val first=state.supplierHistory(both.id,cutoff)
                check(first.advances==80000L && first.debits.single().row.amount==-1000L)
                val last=state.supplierHistory(both.id,next)
                check(last.advances==0L && last.goods==1000L)
                check(state.book.balances.getValue("usd")==9000L)
            }
        }
    }

    @Test fun purchaseLookupKeepsExistingBuyerAndRefusesStaleContact()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val original=Party("customer","Север",phone="123456",supplier=false,customer=true,note="Первый заказ")
            db.tradeDao().saveParty(original)
            val contact=PurchaseAddition.Contact(original,existing=true)
            val state=db.addForPurchase(contact)
            val promoted=original.copy(supplier=true)
            check(state.suppliers.single {it.id==original.id}==promoted)
            check(db.salesState().clients.single {it.id==original.id}==promoted)
            db.tradeDao().saveParty(promoted.copy(note="Новая запись"))
            check(runCatching {db.addForPurchase(contact)}.isFailure)
            check(runCatching {db.addForPurchase(PurchaseAddition.Contact(promoted))}.isFailure)
            check(db.tradeDao().parties().single {it.id==original.id}.note=="Новая запись")
            check(db.journal().ledger().live.isEmpty())
        }
    }

    @Test fun purchaseLookupRejectsArchivedLocationsAndServicesWithoutStockEffects()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val site=PurchaseAddition.Location("  Главный  ")
            val state=db.addForPurchase(site)
            check(state.places.single()==Place(site.id,"Главный",primary=true))
            val old=Place("old","Запасной",archived=true)
            db.stockDao().savePlace(old)
            check(runCatching {db.addForPurchase(PurchaseAddition.Location(" запасной "))}.isFailure)
            check(runCatching {db.addForPurchase(site.copy(name="Изменённый"))}.isFailure)
            val service=Variant("work","water",1,"Чистка","","услуга")
            check(runCatching {db.addForPurchase(PurchaseAddition.Product(service,emptyMap(),false))}.isFailure)
            val loaded=db.tradingState()
            check(loaded.places==state.places && loaded.catalog.variants.isEmpty())
            check(loaded.stock.items.isEmpty() && loaded.data.purchases.isEmpty() && loaded.book.live.isEmpty())
        }
    }

    @Test fun purchaseLookupValidatesTemplateAndDuplicateBeforeReceivingTwoRolls()=runBlocking {
        openingDb().withDatabase {db->
            prepareOpening(db)
            val site=PurchaseAddition.Location("Ангар")
            db.addForPurchase(site)
            val film=Variant("film1","film",1,"Плёнка","295","кг")
            val values=mapOf("material" to "ПВД","width" to "20","gauge" to "80")
            val input=PurchaseAddition.Product(film,values,false)
            check(runCatching {db.addForPurchase(input.copy(fields=values-"width"))}.isFailure)
            db.addForPurchase(input)
            val copy=input.copy(row=film.copy(id="film2"),fields=values+("width" to "20,0"))
            check(runCatching {db.addForPurchase(copy)}.exceptionOrNull() is MatchingVariant)
            val saved=db.addForPurchase(copy.copy(duplicate=true))
            check(saved.stock.items.isEmpty() && saved.catalog.variants.size==2)
            val header=Purchase("first",1,both.id,null,site.id,cutoff,0L)
            val parts=listOf(PurchasePart(copy.id,listOf("5","5"),180000L))
            val p=Purchases(db)
            check(runCatching {p.receive(header,parts,listOf(SettlementInput("Товар",cutoff,190000L,"card")))}.isFailure)
            check(db.stockDao().items().isEmpty() && db.tradeDao().purchases().isEmpty())
            p.receive(header,parts)
            val finalState=db.tradingState()
            check(finalState.stock.items.size==2 && finalState.stock.items.all {it.variant==copy.id})
            check(finalState.data.latest.single()==header && finalState.book.live.isEmpty())
        }
    }
}
