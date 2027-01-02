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
    @Test fun profitControlsKeepUnknownSeparateFromZeroAndRejectBrokenGrouping() {
        fun result(value:Long?,text:String)=compareProfit("До налогов",value,text)
        check(result(null,"").outcome==ProfitCheckOutcome.EMPTY)
        check(result(null,"0").outcome==ProfitCheckOutcome.UNVALUED)
        check(result(0L,"0").outcome==ProfitCheckOutcome.SAME)
        check(result(-100123L," −1\u202f001,23 ").outcome==ProfitCheckOutcome.SAME)
        check(result(450L,"+4.5").outcome==ProfitCheckOutcome.SAME)
        for(input in listOf("12 34","1,005","1.00,00","2e3","12 ₽","92233720368547758.08"))
            check(result(0L,input).outcome==ProfitCheckOutcome.INVALID)
        check(result(0L,"0,01").label()=="В отчёте меньше на 0,01 ₽")
        val wide=result(Long.MAX_VALUE,"-92233720368547758.08")
        check(wide.label()=="В отчёте больше на 184467440737095516,15 ₽")
    }

    @Test fun profitControlsCompareSignedComponentsAndOnlyVisibleTotalsWithoutWriting()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            addProfitEntries(db)
            val date="2026-04-30"
            val before=db.exportAll()
            val model=db.analytics()
            val input=mapOf("Выручка" to "2 700","Чистая прибыль" to "1749,99",
                "Доставка покупателю за счёт ИП" to "-399.99","Начисления ИП" to "-150",
                "Личный доход с прибылью ИП" to "1800")
            for(method in methods) {
                fun lines(client:String):List<ProfitCheckLine> {
                    val report=model.report(date,date,method,client)
                    return model.profitBridge(date,method,client,report).controls(input)
                }
                val all=lines("")
                check(all.size==14 && all.count {it.outcome==ProfitCheckOutcome.SAME}==3)
                check(all.single {it.title=="Чистая прибыль"}.label()=="В отчёте больше на 0,01 ₽")
                check(all.single {it.title=="Доставка покупателю за счёт ИП"}.difference==(-1L).toBigInteger())
                val buyer=lines("client")
                check(buyer.size==7)
                check(buyer.filter {it.reference!=null}.map {it.title}==listOf("Выручка","Доставка покупателю за счёт ИП"))
                check(buyer.none {it.title=="Личный доход с прибылью ИП"})
            }
            check(db.exportAll().sheets==before.sheets)
        }
    }

    @Test fun keepPrintedAmountAndWrappedDescriptionOnTheSamePage() {
        check(!movePrintedRow(804f,115f,1))
        check(!movePrintedRow(790f,115f,2))
        check(movePrintedRow(791f,115f,2))
        check(movePrintedRow(777f,115f,3))
        check(movePrintedRow(804f,115f,50))
        check(!movePrintedRow(804f,115f,51))
        check(!movePrintedRow(791f,128f,50))
        check(movePrintedRow(805f,115f,100))
    }

    @Test fun chartKeepsIncompleteGroupsDistinctFromZeroAndKeepsSourceRows() {
        val rows=listOf("Склад" to listOf(100L,null),"Вне" to listOf(-500L),"Аренда" to listOf(0L),
            "Поставка" to listOf(100L,123L),"Работы" to listOf(223L)).map {(name,values)->
            name to values.mapIndexed {index,value->Figure("2026-03-01",name,value,"row"+index)}
        }
        val ordered=chartTotals(rows,"По сумме")
        check(ordered.map {it.value}==listOf(223L,223L,0L,-500L,null))
        check(ordered.first().rows==rows[3].second)
        check(chartTotals(rows,"По названию").first().name=="Аренда")
        check(chartTotals(rows,"Как в отчёте").map {it.name}==rows.map {it.first})
    }

    @Test fun valuationDeltasKeepUnknownCostsAndSignedLossesBySource() {
        val day="2026-03-01"
        val first=Figure(day,"Рулон",null,lot="a" to "s")
        val second=Figure(day,"Рулон",500L,lot="b" to "s")
        val expense=Figure(day,"Аренда",100L,"mixed")
        val loss=Figure(day,"Брак",400L,"mixed",origin=ReportOrigin.LOSS)
        val actual=PeriodResult(emptyList(),emptyList(),listOf(expense,loss),emptyList(),emptyList(),
            emptyList(),java.math.BigDecimal.ZERO,emptyList(),listOf(first,second),0)
        val selected=actual.copy(common=listOf(expense,loss.copy(value=300L)),
            inventory=listOf(second.copy(value=300L),first.copy(value=200L)))
        val pair=CostComparison(actual,selected)
        val inventory=pair.stockChanges()
        check(inventory.map {it.value}==listOf(-200L,null) && pair.inventoryDelta==null)
        check(inventory.last().lot==first.lot && inventory.last().valuation==ValuationPair(null,200L))
        val before=pair.beforeChanges()
        check(before.map {it.value}==listOf(0L,100L) && before.sumKnown()==pair.beforeDelta)
        check(before.last().origin==ReportOrigin.LOSS && before.last().valuation==ValuationPair(-400L,-300L))
    }

    @Test fun extendedJournalExceedsPreviousExchangeLimit()=runBlocking {
        val timing=volumeProbe(RuntimeEnvironment.getApplication(),1800)
        check(timing.split(",").size==5)
        println("12600 movements · "+timing)
    }

    @Test fun journalAcrossSixHundredDays()=kotlinx.coroutines.runBlocking {
        val timing=volumeProbe(org.robolectric.RuntimeEnvironment.getApplication())
        check(timing.split(",").size==5)
        println("Synthetic report ms "+timing)
    }

    @Test fun historicalWalletBalancesUseTheCorrectDateAndFilterClients()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val j=db.journal()
            val first="2026-03-01"
            val last="2026-03-31"
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            j.addWallet(Wallet("late","Вклад","RUB",100000,"2026-04-01"))
            j.commit(Draft(wallet="card",kind=2,target="cash",amount="8300",received="100",day="2026-02-28"))
            j.commit(Draft(wallet="cash",kind=0,label="Кафе",amount="10",day=first))
            j.commit(Draft(wallet="card",kind=1,label="Личный доход",amount="90",day=last))
            j.commit(Draft(wallet="card",kind=0,label="Будущий платёж",amount="45",day="2026-04-02"))
            db.tradeDao().saveParty(Party("client","Клиент",customer=true))
            val a=db.analytics()
            val windows=a.book.walletPeriods(first..last).associateBy {it.wallet.id}
            check(windows.keys==setOf("card","cash"))
            val usd=windows.getValue("cash")
            check(usd.start==CurrencyState(10000L,830000L) && usd.end==CurrencyState(9000L,747000L))
            check(usd.changes().single().value == -83000L)
            val rub=windows.getValue("card")
            check(rub.start.quantity==170000L && rub.end.quantity==179000L)
            val all=statementRows(a,first,last,methods.first())
            check(all.table("Остатки денег").rows.map {it[2]}.toSet()==setOf("1790.00","7470.00"))
            val r=a.report(first,last,methods.first())
            check(r.breakdown(true).isEmpty() && r.breakdown(true,true).single().value==9000L)
            check(all.table("Другие личные доходы").rows.single()[2]=="90.00")
            val filtered=statementRows(a,first,last,methods.first(),"client")
            check(filtered.sheets.map {it.name}==listOf("Итоги","Сделки","Ожидается"))
            check(filtered.sheets.flatMap {it.rows}.flatten().none {it?.contains("Кафе")==true})
            check(runCatching {statementRows(a,first,last,methods.first(),"unknown")}.isFailure)
        } finally {db.close()}
    }

    @Test fun moneyFilterTracksPurposeOnBothLegsAndFeeWithoutInventingBalances()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val j=db.journal()
            val day="2026-03-14"
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            j.commit(Draft(kind=0,wallet="card",day=day,amount="20",label="Обед"))
            val fx=Draft(kind=2,wallet="card",target="cash",day=day,amount="8300",received="100",
                fee="15",business=true,tags="Заказ, Юг")
            j.commit(fx)
            val periods=j.ledger().walletPeriods(day..day)
            val filter=CashSelection(purpose=CashPurpose.BUSINESS,tag=MovementTag("юг"))
            val both=filter.applyTo(periods,"Метка")
            check(both.sections.keys==setOf(0,2,3) && both.sections.getValue(0).sumKnown()==1500L)
            check(both.groups.getValue(0).size==2 && both.groups.getValue(0).all {it.second.single().document==fx.document})
            val card=filter.copy(account="card").applyTo(periods,"День")
            check(card.balances.single().end.quantity==166500L && card.sections.keys==setOf(0,2))
            check(card.balances.single().explain(day).sumKnown()==166500L)
            check(card.movements.getValue("card").map {it.signed()}.sumKnown()==-831500L)
            val usd=filter.copy(account="cash").applyTo(periods,"Кошелёк")
            check(usd.balances.single().end.quantity==10000L && usd.sections.keys==setOf(3))
            check(usd.sections.getValue(3).single().value==830000L)
            val personal=CashSelection("card",CashPurpose.PERSONAL,MovementTag("")).applyTo(periods,"Категория")
            check(personal.sections.getValue(0).single().value==2000L && personal.sections.size==1)
            check(filter.copy(tag=MovementTag("За")).applyTo(periods,"Метка").sections.isEmpty())
            val correction=j.ledger().live.single {it.revision.document==fx.document}.edit().copy(business=false)
            check(j.commit(correction))
            val updated=j.ledger().walletPeriods(day..day)
            check(filter.applyTo(updated,"Метка").sections.isEmpty())
            check(filter.copy(purpose=CashPurpose.PERSONAL).applyTo(updated,"Метка").sections.getValue(0).single().value==1500L)
        } finally {db.close()}
    }

    @Test fun cashSelectionSeparatesLiteralTagMissingBasisAndAbsentAccounts() {
        val day="2026-03-14"
        val account=Wallet("old","Архив","EUR",10000L,day,business=true,archived=true)
        val expense=Posted(Revision("a","d",1,day,0,"Кофе",false,false,"Тест",1L,tags="Без меток"),
            "old",-1000L,null,null)
        val periods=Ledger(listOf(account),listOf(expense),null).walletPeriods(day..day)
        val filter=CashSelection("old",CashPurpose.PERSONAL,MovementTag("Без меток"))
        val result=filter.applyTo(periods,"Категория")
        check(result.sections.getValue(0).single().value==null)
        check(result.balances.single().end.quantity==9000L)
        check(filter.copy(tag=MovementTag("")).applyTo(periods,"День").sections.isEmpty())
        check(filter.copy(account="missing").applyTo(periods,"День").balances.isEmpty())
        check(filter.copy(purpose=CashPurpose.BUSINESS).applyTo(periods,"День").sections.isEmpty())
    }

    @Test fun movementsKeepBothCurrenciesAndChargeOnlyTheFee()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val j=db.journal()
            val first="2026-03-01"
            val day="2026-03-02"
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            j.addWallet(Wallet("eur","Евро","EUR",0,first))
            j.commit(Draft(kind=2,wallet="card",target="cash",amount="8300",received="100",day=first))
            val d=Draft(kind=2,wallet="cash",target="eur",amount="50",received="40",fee="1",business=true,day=day)
            j.commit(d)
            val a=db.analytics()
            val cash=a.book.cashLines(day..day)
            check(cash.map {it.kind}==listOf(2,3,0))
            check(cash.map {it.groupByName("Кошелёк").single()}==listOf("Наличные","Евро","Наличные"))
            check(cash.map {it.signed().value}==listOf(-415000L,415000L,-8300L))
            val out=statementRows(a,day,day,methods.first()).table("Движения").rows
            check(out.map {it[2]}==listOf("-4150.00","4150.00","-83.00"))
            check(out.all {it[3]==d.document} && out[0][1]!!.contains("50,00 USD") && out[1][1]!!.contains("40,00 EUR"))
            check(a.report(first,day,methods.first()).net == -8300L)
            check(j.commit(a.book.live.single {it.revision.document==d.document}.edit(),cancel=true))
            check(j.ledger().cashLines(day..day).isEmpty())
            j.addWallet(Wallet("unpriced","Без оценки","USD",10000,first))
            j.commit(Draft(kind=2,wallet="unpriced",target="card",amount="10",received="850",fee="1",day=day))
            val sale=statementRows(db.analytics(),day,day,methods.first()).table("Движения").rows
            check(sale.map {it[2]}==listOf("Нет полной оценки","850.00","Нет полной оценки"))
        } finally {db.close()}
    }

    @Test fun allTimeInPeriodIncludesTravelOnlyOnceAndSeparatesUnpaidWork()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val day="2026-03-05"
            val end="2026-03-31"
            db.tradeDao().saveParty(Party("client","Клиент",customer=true))
            val sales=Sales(db)
            val h=Deal("d","client",day,service="Услуга")
            sales.create(h,listOf(Sold("d","svc","1","2500","услуга")))
            sales.deliver(Handover("done","d",day),emptyMap())
            sales.receipt("client",SettlementInput("",day,250000,"card"),mapOf("d" to 250000L))
            j.commit(Draft(kind=0,wallet="card",label="Аренда",business=true,amount="250",day=day))
            val dao=db.workshopDao()
            dao.rate(HourGoal(rate=100000L))
            dao.record(WorkLog("one","d",day,"Услуга",120))
            dao.record(WorkLog("two","поездка",end,"Поездка",25))
            dao.record(WorkLog("three","заказ",end,"Консультация",null))
            dao.record(WorkLog("later","заказ","2026-04-01","Упаковка",30))
            val a=db.analytics()
            val r=a.report(day,end,methods.first())
            val t=a.periodWork(day,end,r)
            check(r.net==225000L && r.hourly==125000L)
            check(t.minutes==145L && t.untimed==1 && t.duration=="2 ч 25 мин")
            check(t.before==93103L && t.net==93103L && t.difference==-6897L)
            val empty=a.periodWork("2026-01-01","2026-02-28",a.report("2026-01-01","2026-02-28",methods.first()))
            check(empty.net==null && empty.difference==null)
            val lines=statementRows(a,day,end,methods.first()).table("Итоги").rows
            check(lines.single {it[1]=="После налогов относительно цели за час"}[2]=="-68.97")
            check(j.ledger().live.size==2)
        } finally {db.close()}
    }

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
                check(r.earned.single().document==r.taxes.single().document)
                check(r.earned.single().origin==ReportOrigin.SALE)
                check(r.taxes.single().origin==ReportOrigin.TAX)
                check(r.breakdown(true).any {it.origin==ReportOrigin.TAX && it.value== -1000000L})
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
                val change=comparison.saleChanges().single()
                check(change.value==diff && change.document=="goods" && change.origin==ReportOrigin.SALE)
                check(change.valuation==ValuationPair(102000L,102000L+diff))
                check(comparison.beforeChanges().sumKnown()==comparison.beforeDelta)
                check(comparison.stockChanges().sumKnown()==comparison.inventoryDelta)
                check(comparison.expectedChanges().single().document=="service" && comparison.expectedChanges().sumKnown()==0L)
                val detail=a.dealDetail("goods",date,method)
                check(detail.inventory==252000L-diff && detail.lines.single().value==detail.inventory)
                val bridge=a.profitBridge(date,method,"",a.report(day,date,method))
                check(bridge.reconciled && bridge.complete && bridge.results.last().second==102000L+diff)
                check(bridge.parts.single {it.title=="Стоимость отгруженных запасов"}.amount==diff-252000L)
                check(bridge.parts.flatMap {it.rows}.none {it.document=="service"})
                val flow=a.stockTurnover(day,date,method)
                check(flow.incoming.sumKnown()==432000L && flow.outgoing.sumKnown()==diff-252000L)
                val movement=flow.outgoing.single()
                check(movement.document=="ship" && movement.title.contains(second))
                val trace=a.stockProof(movement,method)
                check(trace.event?.item==second && trace.physical?.amount==252000L)
                when(i) {
                    0->check(trace.fifo.isEmpty() && trace.pooledQuantity==null)
                    1->check(trace.pooledQuantity?.label()=="22" && trace.pooledAmount==432000L)
                    2->{
                        check(trace.fifo.map {it.source.item}==listOf(first,second))
                        check(trace.fifo.map {it.quantity.label()}==listOf("10","2"))
                        check(trace.fifo.map {it.amount}==listOf(180000L,42000L))
                        val layer=a.stockProof(comparison.chosen.inventory.single(),method).fifo.single()
                        check(layer.source.item==second && layer.quantity.label()=="10" && layer.amount==210000L)
                    }
                }
                check(detail.lines.single().title.endsWith("12 кг"))
                check(detail.result.earned==comparison.chosen.earned.single().value)
                check(detail.payments.sumKnown()==354000L && detail.result.due==0L)
                val g=a.clientsFor(day..date,"client","Клиент",comparison.chosen.revenue).single()
                check(g.quantities.mapValues {it.value.label()}==mapOf("кг" to "12","услуга" to "1"))
                check(g.delivered.sumKnown()==404000L && g.open.sumKnown()==30000L && g.received.sumKnown()==374000L)
                check(g.recognized.sumKnown()==354000L && comparison.chosen.expected.sumKnown()==50000L)
                val report=statementRows(a,day,date,method)
                val breakdown=report.table("Расчёт сделок").rows
                check(breakdown.all {it[3]=="goods"} && breakdown.size==2)
                check(breakdown.sumOf {it[2]!!.toBigDecimal()}.movePointRight(2).longValueExact()==detail.result.earned)
                check(report.table("Расчёт ожидаемых").rows.single()[2]=="500.00")
                val lines=report.table("Сводка · Клиент").rows
                check(lines.map {it[2]}==listOf("4040.00","3740.00","3540.00","300.00","0.00"))
                check("12 кг" in lines.first()[1]!! && "1 услуга" in lines.first()[1]!!)
                check(report.table("Труд · Деятельность").rows.isNotEmpty())
                check(report.table("Остатки").rows.single()[1]!!.contains("кг"))
                val out=report.table("Выбытия запасов").rows.single()
                check(out[0]==date && out[1]!!.endsWith(movement.stockMove) && out[3]=="ship")
                check(out[2]==display(diff-252000L).replace(',','.'))
                check(report.table("Поступления запасов").rows.map {it[3]}==listOf("first","second"))
                val filtered=statementRows(a,day,date,method,"client")
                check(filtered.sheets.none {it.name=="Сверка налогов ИП"})
                check(filtered.table("Прибыль по месяцам").rows.single()==
                    listOf(date,"Результат сделок",display(102000L+diff).replace(',','.'),""))
                check(filtered.table("Расчёт сделок").rows==breakdown)
                check(filtered.sheets.none {it.name in setOf("Поступления запасов","Выбытия запасов")})
                if(i==0) check(report.sheets.none {it.name.startsWith("Изменение ")})
                else {
                    val deltaRow=report.table("Изменение сделок").rows.single()
                    check(deltaRow[3]=="goods" && deltaRow[2]==display(diff).replace(',','.'))
                    check(deltaRow[1]!!.contains(requireNotNull(change.valuation).label(method)))
                    check(filtered.table("Изменение сделок").rows.single()==deltaRow)
                    check(filtered.sheets.none {it.name=="Изменение запасов" || it.name=="Изменение до налогов"})
                }
                check(filtered.table("Сводка · Клиент").rows==lines)
                check(filtered.sheets.none {it.name=="Остатки" || it.name=="Сводка · Город"})
                check(Exchange.write(filtered,report=true).size>500)

                if(i!=0) check(statementRows(a,day,date,method).table("Итоги").rows.single {
                    it[1]?.startsWith("Отклонение результата сделок")==true
                }[2]==display(diff).replace(',','.'))
            }
            check(before==db.exportAll() && stock.snapshot(cat.catalog()).active().single().item.id==first)
        }
    }

    @Test fun turnoverIncludesDepletedRollsButExcludesReversalsLaterReceiptsAndOtherSites()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Склад"))
            dao.savePlace(Place("h","Дом"))
            val day="2026-03-01"
            val end="2026-03-31"
            dao.receive("elsewhere","v","h",day,"",START_STOCK,listOf(Intake("3",400)))
            val roll=dao.receive("opening","v","s",day,"",START_STOCK,listOf(Intake("3"))).single()
            dao.issue("cancel","s",end,SHIP,mapOf(roll to "3"))
            dao.reverseIssue("cancel",1)
            dao.issue("cut","s",end,USE,mapOf(roll to "1"))
            dao.issue("dispatch","s",end,SHIP,mapOf(roll to "2"),approveRemainder=true)
            dao.receive("future","v","s","2026-04-01","",START_STOCK,listOf(Intake("5",900)))
            val unknown=db.analytics()
            for(method in methods) {
                val earlier=unknown.stockTurnover(day,day,method)
                check(earlier.incoming.size==2 && earlier.outgoing.isEmpty() && earlier.incoming.sumKnown()==null)
                val sold=unknown.stockTurnover(end,end,method)
                check(sold.incoming.isEmpty() && sold.outgoing.map {it.document}==listOf("cut","dispatch"))
                check(sold.outgoing.all {it.value==null} && sold.outgoing.sumKnown()==null)
                check(unknown.report(day,end,method).inventory.single().lot==("v" to "h"))
                val last=unknown.stockProof(sold.outgoing.last(),method)
                check(last.physical?.item==roll && last.physical?.amount==null)
                if(method=="FIFO") check(last.fifo.single().amount==null && last.fifo.single().source.item==roll)
            }
            db.completeOpeningCost(roll,100L,"Уточнение")
            val priced=db.analytics()
            for(method in methods) {
                val sold=priced.stockTurnover(end,end,method)
                check(sold.outgoing.map {it.value}==listOf(-33L,-67L))
                val trace=priced.stockProof(sold.outgoing.last(),method)
                if(method=="FIFO") check(trace.fifo.single().amount==67L && trace.fifo.single().quantity.label()=="2")
                if(method==methods[1]) check(trace.pooledQuantity?.label()=="2" && trace.pooledAmount==67L)
                check(unknown.stockTurnover(end,end,method).outgoing.sumKnown()==null)
            }
        }
    }

    @Test fun tenThousandReceiptsAndHistoricalDrilldown()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            db.journal().setup(Profile(),legacyWallets[0])
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val base=db.analytics()
            val n=10000
            val start="2026-03-01"
            val end="2026-03-02"
            val items=List(n) {i->StockItem("i$i","v","s","b$i","1",100L+i,START_STOCK,"")}
            val incoming=items.map {x->StockMove("r"+x.id,"a"+x.id,x.id,"s",start,START_STOCK,"0","1",x.cost,"")}
            val departed=items.takeLast(n/2).map {x->StockMove("o"+x.id,"z"+x.id,x.id,"s",end,SHIP,"1","0",x.cost,"")}
            val stock=base.sales.stock.copy(places=listOf(Place("s","Склад")),items=items,moves=incoming+departed)
            val a=base.copy(sales=base.sales.copy(trade=base.sales.trade.copy(stock=stock)))
            val mark=System.nanoTime()
            val first=a.report(start,start,"FIFO").inventory.single()
            val loaded=System.nanoTime()
            check(first.value==items.sumOf {it.cost!!})
            val second=a.comparison(start,end,"FIFO")
            val filtered=System.nanoTime()
            val remaining=second.chosen.inventory.single()
            val rows=a.lotRows(remaining)
            val opened=System.nanoTime()
            println("SYNTHETIC_10000_NS first=${loaded-mark} change=${filtered-loaded} detail=${opened-filtered}")
            check(remaining.value==items.takeLast(n/2).sumOf {it.cost!!})
            check(rows.map {it.item}==items.take(n/2))
            val sources=a.stockProof(remaining,"FIFO").fifo
            check(sources.map {it.source.item}==items.takeLast(n/2).map {it.id})
            check(sources.sumOf {it.amount!!}==remaining.value)
            check(rows.sumOf {it.remainingCost!!}==second.actual.inventory.single().value)
            check(a.lotRows(first).size==n && a.lotRows(first).all {it.events.size==1})
            check(a.report(start,start,"FIFO").inventory.single()==first)
            val closed=stock.copy(moves=stock.moves+departed.mapIndexed {i,r->r.copy(id="f$i",item="i$i",amount=items[i].cost)})
            for(method in methods) check(a.sales.copy(trade=a.sales.trade.copy(stock=closed)).replay(method,end,emptyMap()).stockValues.isEmpty())
        }
    }

    @Test fun periodChangesReuseOnlyTheRightClosingValuation()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            db.journal().setup(Profile(),legacyWallets[0])
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Коробка","100","шт"),emptyMap())
            val day="2026-03-04"
            val end="2026-03-31"
            val dao=db.stockDao()
            dao.savePlace(Place("s","Склад"))
            dao.receive("i","v","s",day,"Поставка",START_STOCK,listOf(Intake("10",180000)))
            val a=db.analytics()
            val byMethod=methods.associateWith {a.closing(it,end)}
            for(method in methods) {
                val expected=a.sales.replay(method,end,a.usage)
                check(byMethod.getValue(method)==expected)
                for(first in listOf(day,end)) for(client in listOf("","separate")) {
                    check(a.report(first,end,method,client)==a.copy().report(first,end,method,client))
                    check(a.closing(method,end)===byMethod.getValue(method))
                }
            }
            check(a.report("2026-03-01","2026-03-03","FIFO").inventory.isEmpty())
            check(a.closing("FIFO",end)!==byMethod.getValue("FIFO"))
            dao.receive("j","v","s",day,"Дополнение",START_STOCK,listOf(Intake("1",900)))
            val changed=db.analytics()
            for(method in methods) {
                check(changed.report(day,end,method).inventory.single().value==180900L)
                check(a.report(day,end,method).inventory.single().value==180000L)
            }
        }
    }

    @Test fun balancesExplainOpeningRepricingAndBothExchangeLegs()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],legacyWallets[1])
            val range="2026-04-01".."2026-04-30"
            fun buy(day:String,amount:String,received:String,fee:String="")=
                Draft(kind=2,wallet="card",target="cash",amount=amount,received=received,fee=fee,day=day)
            dao.commit(buy("2026-03-31","8300","100"))
            dao.commit(Draft(wallet="cash",kind=0,label="Кафе",amount="10",day="2026-04-01"))
            dao.commit(buy("2026-04-02","930","10","5"))
            dao.commit(Draft(wallet="cash",kind=0,label="Кафе",amount="10",day="2026-04-03"))
            val snapshot=db.analytics()
            val periods=snapshot.book.walletPeriods(range).associateBy {it.wallet.id}
            val usd=periods.getValue("cash").explain(range.start)
            val rub=periods.getValue("card").explain(range.start)
            check(usd.first().value==830000L && usd.sumKnown()==756000L)
            check(rub.first().value==170000L && rub.sumKnown()==76500L)
            check(orderedDetails(usd,"КАФЕ","По возрастанию суммы").map {it.value}==listOf(-84000L,-83000L))
            check(orderedDetails(rub,"Комиссия","Сначала новые").single().value == -500L)
            check(orderedDetails(usd,"2026-04-02","Сначала старые").single().value==93000L)
            val missing=Figure("2026-04-02","Без оценки",null)
            for(order in listOf("По возрастанию суммы","По убыванию суммы"))
                check(orderedDetails(usd+missing,"",order).last()==missing)
            check(snapshot.book.walletPeriods(range).all {it.explain(range.start).sumKnown()==it.end.rub})
        }
    }

    @Test fun partialSaleUsesOnlyStageAndDealMinutesKnownAtCutoff()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val day="2026-03-05"
            val late="2026-04-01"
            db.journal().setup(Profile(),legacyWallets[0])
            val cat=db.catalogDao()
            cat.seed()
            val stock=db.stockDao()
            stock.savePlace(Place("s","Цех"))
            for(id in listOf("basic","middle","packed"))
                cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
            val raw=stock.receive("in","basic","s",day,"",START_STOCK,listOf(Intake("10",10000L))).single()
            val rules=listOf(Rule(role=STAGE,name="Подготовить"),
                Rule(role=INPUT,name="Основа",variant="basic",unit="шт",formula="1"),
                Rule(role=OUTPUT,name="Промежуточный",variant="middle",unit="шт",formula="1"),
                Rule(role=STAGE,name="Упаковать"),
                Rule(role=INPUT,name="Промежуточный",variant="middle",unit="шт",formula="1"),
                Rule(role=OUTPUT,name="Товар",variant="packed",unit="шт",formula="1"))
            db.recipeDao().save(ProcessPlan(Recipe("p",0,"Цепочка"),rules),stock.snapshot(cat.catalog()),"s","10",false)
            val batch=Production("run","p",1,"10","s","s")
            val work=Workshop(db)
            val dao=db.workshopDao()
            work.start(batch)
            work.finish(batch,Completion("first",batch.id,1,day),listOf(Usage("first",raw,"10")),
                listOf(OutputPart("middle","10")))
            val second=dao.batches().single()
            work.finish(second,Completion("second",batch.id,2,day),
                listOf(Usage("second",dao.output("first").single().item,"10")),listOf(OutputPart("packed","10")))
            val packed=dao.output("second").single().item
            dao.record(WorkLog("setup",batch.ref(),day,"Подготовка",90))
            dao.record(WorkLog("pack",second.ref(),day,"Упаковка",30))
            db.tradeDao().saveParty(Party("buyer","Клиент",customer=true))
            val sales=Sales(db)
            sales.create(Deal("sale","buyer",day),listOf(Sold("sale","packed","5","250","шт")))
            sales.deliver(Handover("delivery","sale",day,"s"),mapOf(packed to "5"))
            sales.receipt("buyer",SettlementInput("",day,125000L,"card"),mapOf("sale" to 125000L))
            dao.record(WorkLog("trip","sale",day,"Поездка",30))
            dao.record(WorkLog("later",batch.ref(),late,"Подготовка",60))
            dao.record(WorkLog("call","sale",late,"Связь",30))
            val a=db.analytics()
            for(method in methods) {
                val all=a.report(day,late,method)
                check(all.hours.label()=="2,5" && all.hourly==48000L)
                val early=a.report(day,day,method)
                check(early.net==120000L && early.hours.label()=="1,5" && early.hourly==80000L)
                check(a.compareWork(early,"Деятельность").single().hourly==80000L)
                check(a.dealDetail("sale",day,method).result.hours==early.hours)
                check(a.periodWork(day,day,early).net==48000L)
                val report=statementRows(a,day,day,method)
                check(report.table("Журнал работ").rows.map {it[5]}.toSet()==setOf("setup","pack","trip"))
                check(report.table("Труд · Деятельность").rows.last()[2]=="800.00")
                check(statementRows(a,day,day,method,"buyer").sheets.none {it.name=="Журнал работ"})
                check(a.report(day,late,method).hours==all.hours)
            }
        }
    }

    @Test fun historicalMarginDoesNotShowLaterCashOrHours()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val march="2026-03-20"
            val april="2026-04-04"
            val may="2026-05-01"
            db.journal().setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("client","Клиент",customer=true))
            val sales=Sales(db)
            val d=Deal("svc","client",march,service="Установка",direct=10000,freight=40000,compensation=20000)
            sales.create(d,listOf(Sold(d.id,"work","1","2500","услуга")))
            sales.deliver(Handover("done",d.id,march),emptyMap())
            db.workshopDao().record(WorkLog("visit",d.id,march,"Работа",120,"Визит"))
            db.workshopDao().record(WorkLog("support",d.id,may,"Связь",60,"Поддержка"))
            sales.receipt("client",SettlementInput("",march,70000L,"card"),mapOf(d.id to 70000L))
            sales.receipt("client",SettlementInput("",april,200000L,"card"),mapOf(d.id to 200000L))
            val a=db.analytics()
            for(method in methods) {
                val period=a.report(march,"2026-03-31",method)
                check(period.expected.single().value==220000L && period.earned.isEmpty())
                val entries=a.marginEntries(period.expected,"2026-03-31",method)
                check(entries.map {it.value}==listOf(250000L,20000L,-10000L,-40000L))
                check(entries.sumKnown()==period.expected.single().value)
                val partial=a.dealDetail(d.id,"2026-03-31",method)
                check(partial.payments.single().day==march && partial.result.paid==70000L)
                check(partial.result.earned==null && partial.result.recognized==null && partial.result.paidOn==null)
                check(partial.result.expected==220000L && partial.result.due==200000L)
                val settled=a.dealDetail(d.id,april,method)
                check(settled.payments.size==2 && settled.result.recognized==april && settled.result.earned==220000L)
                check(settled.result.hours?.label()=="2")
                val recognized=a.report(april,april,method)
                check(recognized.hourly==110000L && recognized.hours.label()=="2")
                check(a.compareWork(recognized,"Деятельность").single().hourly==110000L)
                check(a.report(march,may,method).hours.label()=="3")
            }
        }
    }

    private fun checkBoundaries(book:Ledger,days:List<String>) {
        val all=book.cashLines("0001-01-01".."9999-12-31")
        for(first in days) for(last in days.filter {it>=first}) {
            val range=first..last
            val expected=book.live.filter {it.revision.day in range}
            check(book.inPeriod(range)==expected)
            val reference=book.replayedPeriods(range,all.filter {it.figure.day in range})
            check(book.walletPeriods(range)==reference) {"Mismatch for "+first+" / "+last}
        }
    }

    @Test fun indexedCashPeriodsKeepFeesSameDayOrderAndCorrectedHistory()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],legacyWallets[1])
            val days=listOf("2026-01-01","2026-01-02","2026-01-03","2026-01-04","2026-01-05","2026-01-07")
            val buy=Draft(kind=2,wallet="card",target="cash",amount="8300",received="100",day=days[1],fee="5")
            dao.commit(buy)
            dao.commit(Draft(wallet="cash",kind=0,label="Кафе",amount="10",day=days[1]))
            dao.commit(Draft(wallet="card",kind=2,target="cash",amount="930",received="10",day=days[2]))
            dao.commit(Draft(wallet="cash",kind=2,target="card",amount="10",received="850",fee="1",day=days[4]))
            val first=dao.ledger()
            check(first.orderedDays)
            checkBoundaries(first,days)
            val focus=days[1]..days[1]
            check(first.walletPeriods(focus).single {it.wallet.id=="cash"}.end==CurrencyState(9000L,747000L))
            check(first.walletPeriods(focus).single {it.wallet.id=="card"}.end.quantity==169500L)
            dao.commit(dao.history(buy.document).first().edit().copy(day=days.first()))
            val corrected=dao.ledger()
            checkBoundaries(corrected,days)
            check(corrected.walletPeriods(focus).single {it.wallet.id=="cash"}.start.quantity==10000L)
            check(first.walletPeriods(focus).single {it.wallet.id=="cash"}.start.quantity==0L)
            dao.commit(dao.history(buy.document).first().edit(),cancel=true)
            val cancelled=dao.ledger()
            checkBoundaries(cancelled,days)
            check(cancelled.walletPeriods(focus).single {it.wallet.id=="cash"}.end==CurrencyState(-1000L,null))
        }
    }

    @Test fun sparseDaysPreserveUnknownBasisLateWalletAndUnsortedFallback() {
        val days=listOf("2026-02-01","2026-02-02","2026-02-03","2026-02-04","2026-02-05")
        val wallets=legacyWallets+Wallet("early","Архив","EUR",2000L,days[1],archived=true)
        val empty=Ledger(wallets,emptyList(),null)
        checkBoundaries(empty,days)
        fun entry(i:Int,day:String,amount:Long,manual:Long?=null)=Posted(
            Revision("a"+i,"d"+i,1,day,if(amount<0) 0 else 1,"Пример",false,false,"Тест",i.toLong(),incomeRub=manual),
            "early",amount,null,null)
        val rows=listOf(entry(3,days[4],300,29000L),entry(2,days[3],-1000),entry(1,days[1],-1000))
        val book=empty.copy(rows=rows)
        checkBoundaries(book,days)
        val euro=book.walletPeriods(days[3]..days[3]).single {it.wallet.id=="early"}
        check(euro.start==CurrencyState(1000L,null) && euro.end==CurrencyState(0L,0L))
        val changed=book.copy(rows=rows.reversed())
        check(!changed.orderedDays && changed.inPeriod(days.last()..days.first()).isEmpty())
        checkBoundaries(changed,days)
    }

    @Test fun groupedCustomersRetainOpeningDebtAndAdvancesDespiteLaterPayments()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val early="2024-01-01"
            val cut="2024-02-29"
            val next="2024-03-01"
            db.journal().setup(Profile(),legacyWallets[0])
            val sales=Sales(db)
            for(id in listOf("A","B","C")) {
                db.tradeDao().saveParty(Party(id,"Клиент "+id,city=if(id=="C") "" else "Город",
                    channel=if(id=="B") "Магазин" else "Сайт",customer=true))
            }
            val receipt=sales.receipt("A",SettlementInput("",early,60000L,"card"),emptyMap())
            // Deliberately use a receipt ID for an unrelated sale.
            for((id,who,day) in listOf(Triple("one","A",early),Triple(receipt,"B",early),Triple("future","A",next))) {
                sales.create(Deal(id,who,day,service="Выезд"),listOf(Sold(id,"work","1","500","услуга")))
            }
            sales.assign(receipt,mapOf("one" to 10000L,"future" to 50000L))
            sales.receipt("A",SettlementInput("",next,40000L,"card"),mapOf("one" to 40000L))
            sales.receipt("C",SettlementInput("",early,125L,"card"),emptyMap())
            val a=db.analytics()
            val before=db.exportAll()
            val report=statementRows(a,cut,cut,methods.first())
            for(by in listOf("Клиент","Город","Канал")) {
                val rows=a.clientsFor(cut..cut,"",by,emptyList())
                check(rows.all {it.received.isEmpty() && it.delivered.isEmpty() && it.recognized.isEmpty()})
                check(rows.flatMap {it.open}.sumKnown()==90000L)
                check(rows.flatMap {it.advances}.sumKnown()==50125L)
                val table=report.table("Сводка · "+by).rows
                check(table.size==rows.size*5 && table.all {it[0]==cut})
                rows.forEachIndexed {index,g->
                    check(table[5*index+3][2]==display(requireNotNull(g.open.sumKnown())).replace(',','.'))
                    check(table[5*index+4][2]==display(requireNotNull(g.advances.sumKnown())).replace(',','.'))
                }
            }
            val cities=a.clientsFor(cut..cut,"","Город",emptyList()).associateBy {it.name}
            check(cities.getValue("Город").open.sumKnown()==90000L)
            check(cities.getValue("Город").advances.single().document==receipt)
            check(cities.getValue("Без города").advances.single().value==125L)
            val channels=a.clientsFor(cut..cut,"","Канал",emptyList()).associateBy {it.name}
            check(channels.getValue("Сайт").open.single().value==40000L)
            check(channels.getValue("Сайт").advances.sumKnown()==50125L)
            check(channels.getValue("Магазин").open.single().document==receipt)
            check(channels.getValue("Магазин").advances.isEmpty())
            val only=statementRows(a,cut,cut,methods.first(),"A")
            check(only.table("Сводка · Клиент").rows.map {it[2]}==listOf("0.00","0.00","0.00","400.00","500.00"))
            check(only.sheets.none {it.name in listOf("Сводка · Город","Сводка · Канал")})
            val paid=a.clientsFor(next..next,"A","Клиент",emptyList()).single()
            check(paid.open.isEmpty() && paid.advances.isEmpty() && paid.received.single().value==40000L)
            check(db.exportAll().sheets==before.sheets)
        }
    }

    @Test fun customerClosingSeparatesFutureAllocationsAndLatePaymentAcrossClients()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val jan="2026-01-10"
            val feb="2026-02-02"
            val mar="2026-03-01"
            val apr="2026-04-25"
            db.journal().setup(Profile(),legacyWallets[0])
            val sales=Sales(db)
            for(id in listOf("A","B")) db.tradeDao().saveParty(Party(id,"Клиент "+id,customer=true))
            val advance=sales.receipt("A",SettlementInput("",jan,100000L,"card"),emptyMap())
            val first=Deal("first","A",feb,service="Выезд",compensation=10000L,freight=15000L)
            val later=Deal("later","A",mar,service="Монтаж")
            val other=Deal("other","B",feb,service="Настройка")
            sales.create(first,listOf(Sold(first.id,"work","1","900","услуга")))
            sales.create(later,listOf(Sold(later.id,"work","1","400","услуга")))
            sales.create(other,listOf(Sold(other.id,"work","1","75","услуга")))
            sales.deliver(Handover("visit",first.id,feb),emptyMap())
            sales.assign(advance,mapOf(first.id to 60000L,later.id to 40000L))
            sales.receipt("A",SettlementInput("",apr,40000L,"card"),mapOf(first.id to 40000L))
            val a=db.analytics()
            check(!a.customerClosing("2026-01-09").hasSources)
            val pre=a.customerClosing(jan)
            check(pre.due.isEmpty() && pre.advances.single().value==100000L)
            val cut=a.customerClosing(feb)
            check(cut.due.sumKnown()==47500L && cut.advances.sumKnown()==40000L)
            val only=a.customerClosing(feb,"A")
            val row=only.due.single()
            check(row.document==first.id && row.value==40000L && row.origin==ReportOrigin.SALE)
            check(only.advances.single().document==advance && only.advances.single().value==40000L)
            check(a.dealDetail(first.id,feb,methods.first()).result.due==row.value)
            check(a.customerClosing(feb,"B").advances.isEmpty())
            check(a.customerClosing(mar,"A").advances.isEmpty())
            check(a.customerClosing(mar,"A").due.single().value==40000L)
            check(a.customerClosing(apr,"A").due.isEmpty() && a.buyerAdvances.isEmpty())
            check(a.customerClosing(apr).due.single().document==other.id)
            check(a.report(feb,feb,methods.first()).earned.isEmpty())
            check(a.report(apr,apr,methods.first()).earned.single().value==85000L)
            // The start date cannot erase an older balance. A filtered report
            // must not leak another customer's amounts or the later payment.
            val end="2026-02-28"
            val sheet=statementRows(a,end,end,methods.first(),"A")
            check(sheet.table("Покупатели на дату").rows.map {it[2]}==listOf("400.00","400.00"))
            val debt=sheet.table("Долги покупателей на дату").rows.single()
            val unused=sheet.table("Авансы покупателей на дату").rows.single()
            check(debt[0]==feb && debt[2]=="400.00" && debt[3]==first.id)
            check(unused[0]==jan && unused[2]=="400.00" && unused[3]==advance)
            val closed=statementRows(a,apr,apr,methods.first(),"A")
            check(closed.table("Покупатели на дату").rows.map {it[2]}==listOf("0.00","0.00"))
            check(closed.sheets.none {it.name=="Долги покупателей на дату" || it.name=="Авансы покупателей на дату"})
            check(Exchange.write(sheet,report=true).size>500)
        }
    }

    @Test fun interestRowsKeepOriginalForecastSeparateFromRevisedRatesAndLaterCredits()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val dao=db.journal()
            val c=Contract("save",1,SAVINGS,"out","2024-01-30","2024-02-02",
                "30.01.2024 02.02.2024 10",calendar=365)
            dao.setup(Profile(),Wallet("save","Накопления","RUB",3650000,c.start),
                Wallet("out","Карта","RUB",0,c.start))
            db.catalogDao().seed()
            db.tradeDao().saveParty(Party("buyer","Клиент",supplier=false,customer=true))
            dao.saveContract(c)
            dao.settle(c.wallet,1,"2024-01-31","2024-02-01",1980,0,"Уточнение")
            dao.saveContract(c.copy(version=2,terms="30.01.2024 02.02.2024 20"))
            dao.settle(c.wallet,2,c.end,"2024-02-05",4000,0,"")
            val saved=db.exportAll()
            val a=db.analytics()
            fun report(day:String,client:String="")=statementRows(a,day,day,methods.first(),client)
            val before=report("2024-01-31")
            val then=before.table(INTEREST_SHEET).rows
            check(then.size==2 && then.map {it[1]}==listOf("Без подтверждения","Будущий период"))
            check(then.all {it[2]==null && it[7]=="40.00" && it[8]==null && it[9]==null && it[11]==null})
            val pending=report(c.end)
            val table=pending.table(INTEREST_SHEET)
            val paid=table.rows.first()
            check(paid.take(7)==listOf(c.end,"Зачислено","19.80","RUB","Накопления",c.start,"2024-01-31"))
            check(paid.slice(7..10)==listOf("20.00","-0.20","2024-02-01","40.00"))
            check(paid[11]!=null && paid.drop(12)==listOf("1","2","save",SAVINGS))
            check(table.rows.last()[1]=="Без подтверждения" && table.rows.last()[2]==null)
            val lines=interestPrintLabel(paid) {it.length<=38}.lines()
            for(part in listOf("отклонение -0.20","по текущим условиям 40.00","план выплаты 20.00"))
                check(lines.any {part in it})
            val after=report("2024-02-05")
            val last=after.table(INTEREST_SHEET).rows.last()
            check(last[2]=="40.00" && last[8]=="0.00" && last[9]=="2024-02-05")
            check(Exchange.reportNumber(table,8,"-0.20")=="-0.20")
            check(Exchange.reportNumber(table,10,"1234567890123.45")==null)
            check(Exchange.reportNumber(table,11,"10.00")==null)
            for(file in listOf(before,pending,after)) Exchange.checkReport(Exchange.write(file,true),file)
            val damaged=pending.copy(sheets=pending.sheets.map {sheet->
                if(sheet.name!=INTEREST_SHEET) sheet else sheet.copy(rows=sheet.rows.map {row->
                    row.mapIndexed {column,value->if(column==8) "0.00" else value}
                })
            })
            val failure=runCatching {Exchange.checkReport(Exchange.write(damaged,true),pending)}.exceptionOrNull()
            check(failure is ImportIssue && "$INTEREST_SHEET · I2" in failure.detail)
            check(report(c.end,"buyer").sheets.none {it.name==INTEREST_SHEET})
            check(db.exportAll()==saved)
        }
    }

    @Test fun unlinkedLoanSheetSeparatesJournalTransferAndFeeUntilMatched()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val dao=db.journal()
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-02-29","29.02.2024 1500 50")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-150000,c.start,type=LOAN),
                Wallet("bank","Карта","RUB",250000,c.start))
            db.catalogDao().seed()
            db.tradeDao().saveParty(Party("buyer","Клиент",supplier=false,customer=true))
            dao.saveContract(c)
            val draft=Draft(kind=2,wallet="bank",target="loan",day="2024-02-28",amount="125,25",fee="2,75")
            check(dao.commit(draft))
            val a=db.analytics()
            val report=statementRows(a,c.end,c.end,methods.first())
            val outside=report.table(BANK_UNLINKED)
            val row=outside.rows.single()
            check(row[8]==draft.document && row[13]==c.end && row[2]=="125.25" && row[6]=="2.75")
            check(report.table(BANK_SCHEDULE).rows.single()[2]=="1500.00")
            check(report.sheets.none {it.name==BANK_PAYMENTS})
            check(statementRows(a,c.start,c.start,methods.first()).sheets.none {it.name==BANK_UNLINKED})
            check(statementRows(a,c.end,c.end,methods.first(),"buyer").sheets.none {it.name==BANK_UNLINKED})
            check(loanPrintLabel(BANK_UNLINKED,row).contains("комиссия 2.75 RUB"))
            check(Exchange.reportNumber(outside,2,"125.25")=="125.25" && Exchange.reportNumber(outside,6,"2.75")=="2.75")
            check(Exchange.reportNumber(outside,8,"123.00")==null)
            Exchange.checkReport(Exchange.write(report,true),report)
            val changed=report.copy(sheets=report.sheets.map {sheet->
                if(sheet.name!=BANK_UNLINKED) sheet else sheet.copy(rows=listOf(row.mapIndexed {i,value->if(i==2) "900.00" else value}))
            })
            val error=runCatching {Exchange.checkReport(Exchange.write(changed,true),report)}.exceptionOrNull()
            check(error is ImportIssue && "$BANK_UNLINKED · C2" in error.detail)
            dao.matchLoanTransfer(dao.loanTransfers(c,c.end).single(),"Часть")
            val linked=statementRows(db.analytics(),c.end,c.end,methods.first())
            check(linked.sheets.none {it.name==BANK_UNLINKED})
            check(linked.table(BANK_PAYMENTS).rows.single()[7]==draft.document)
            check(linked.table(BANK_SCHEDULE).rows.single()[2]=="1374.75")
            check(dao.ledger().live.size==1)
        }
    }

    @Test fun bankLoanExportSeparatesInstalmentsFromPaymentsAndVerifiesExactCells()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val dao=db.journal()
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-03-31",
                "29.02.2024 1500 50\n31.03.2024 500 10")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-200000,c.start,type=LOAN),
                Wallet("bank","Банк","RUB",250000,c.start))
            db.catalogDao().seed()
            db.tradeDao().saveParty(Party("buyer","Клиент",supplier=false,customer=true))
            dao.saveContract(c)
            suspend fun pay(day:String,principal:Long,fee:Long) {
                val state=c.loanSchedule(dao.ledger()).first()
                dao.settle(c.wallet,1,state.key(principal),day,principal,fee,"Часть",reviewedLoan=state)
            }
            pay("2024-02-28",60000,2000)
            pay("2024-03-02",90000,3000)
            val saved=db.exportAll()
            val a=db.analytics()
            fun report(day:String,client:String="")=statementRows(a,day,day,methods.first(),client)
            val early=report("2024-02-27")
            check(early.sheets.none {it.name==BANK_PAYMENTS})
            check(early.table(BANK_SCHEDULE).rows.all {it[10]==null})
            val due=report("2024-03-01")
            val line=due.table(BANK_SCHEDULE).rows.first()
            check(line.take(6)==listOf("2024-03-01","Просрочено","900.00","RUB","Кредит","2024-02-29"))
            check(line.slice(6..11)==listOf("1500.00","50.00","600.00","20.00","900.00",null))
            check(due.table(BANK_PAYMENTS).rows.single()[0]=="2024-02-28")
            val later=report("2024-03-02")
            val plan=later.table(BANK_SCHEDULE)
            val money=later.table(BANK_PAYMENTS)
            check(plan.rows.size==2 && money.rows.size==2 && money.rows.map {it[7]}.distinct().size==2)
            check(plan.rows.first()[2]=="0.00" && plan.rows.first()[11]=="2024-03-02")
            check(money.rows.map {it[6]}==listOf("20.00","30.00"))
            check(loanPrintLabel(BANK_SCHEDULE,line).contains("не хватало в срок 900.00"))
            val printed=loanPrintLabel(BANK_SCHEDULE,line) {it.length<=51}
            check(printed.lines().size>1 && printed.lines().all {it.length<=51})
            for(text in listOf("план долга 1500.00","план процентов 50.00","проценты и комиссии 20.00",
                    "не хватало в срок 900.00")) check(printed.lines().any {text in it})
            check(loanPrintLabel(BANK_PAYMENTS,money.rows.first()).contains("проценты и комиссии 20.00"))
            check(Exchange.reportNumber(plan,7,"50.00")=="50.00")
            check(Exchange.reportNumber(plan,7,"1234567890123.01")==null)
            check(Exchange.reportNumber(money,7,"12.00")==null)
            for(file in listOf(early,due,later)) Exchange.checkReport(Exchange.write(file,true),file)
            val corrupted=later.copy(sheets=later.sheets.map {sheet->
                if(sheet.name!=BANK_PAYMENTS) sheet else sheet.copy(rows=sheet.rows.map {row->
                    row.mapIndexed {column,value->if(column==6) "99.00" else value}
                })
            })
            val failure=runCatching {Exchange.checkReport(Exchange.write(corrupted,true),later)}.exceptionOrNull()
            check(failure is ImportIssue && "$BANK_PAYMENTS · G2" in failure.detail)
            check(report(c.end,"buyer").sheets.none {it.name==BANK_SCHEDULE || it.name==BANK_PAYMENTS})
            check(db.exportAll()==saved)
        }
    }

    @Test fun unassignedCardTransfersStayOutOfDeadlinesAndHaveTheirOwnReportCells()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val dao=db.journal()
            val c=Contract("cc",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=50000,
                due="2024-02-05",graceAmount=80000,graceDate="2024-02-20")
            dao.setup(Profile(),Wallet("cc","Карта","RUB",-100000,c.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",100000,c.start))
            dao.saveContract(c)
            db.catalogDao().seed()
            db.tradeDao().saveParty(Party("buyer","Клиент",supplier=false,customer=true))
            val tx=Draft(kind=2,wallet="bank",target="cc",day=c.end,amount="46,25",fee="1,75")
            check(dao.commit(tx))
            val a=db.analytics()
            val report=statementRows(a,c.graceDate,c.graceDate,methods.first())
            val outside=report.table(CARD_UNLINKED)
            val row=outside.rows.single()
            check(row.take(8)==listOf(c.end,"Вне выписок","46.25","RUB","Карта","Счёт","1.75","RUB"))
            check(row.drop(8)==listOf(tx.document,"1",c.start,"cc","bank",c.graceDate))
            check(report.sheets.none {it.name==CARD_DAYS || it.name==BANK_UNLINKED})
            check(report.table("Кредитные карты на дату").rows.map {it[2]}==
                listOf("0.00","500.00","500.00","500.00","800.00","800.00","800.00"))
            check(statementRows(a,c.start,c.graceDate,methods.first(),"buyer").sheets.none {it.name==CARD_UNLINKED})
            check(loanPrintLabel(CARD_UNLINKED,row).contains("комиссия 1.75 RUB"))
            check(Exchange.reportNumber(outside,2,"46.25")=="46.25" && Exchange.reportNumber(outside,6,"1.75")=="1.75")
            Exchange.checkReport(Exchange.write(report,true),report)
            val changed=report.copy(sheets=report.sheets.map {sheet->
                if(sheet.name!=CARD_UNLINKED) sheet else sheet.copy(rows=listOf(row.mapIndexed {i,value->if(i==6) "2.00" else value}))
            })
            val issue=runCatching {Exchange.checkReport(Exchange.write(changed,true),report)}.exceptionOrNull()
            check(issue is ImportIssue && "$CARD_UNLINKED · G2" in issue.detail)
            dao.matchCardTransfer(dao.cardTransfers(c).single(),"Часть")
            val assigned=statementRows(db.analytics(),c.graceDate,c.graceDate,methods.first())
            check(assigned.sheets.none {it.name==CARD_UNLINKED})
            check(assigned.table(CARD_DAYS).rows.single()[2]=="46.25")
        }
    }

    @Test fun cardReportPreservesCutoffAndOmitsBankDataWhenFilteringCustomers()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val dao=db.journal()
            val c=Contract("credit",1,CREDIT,"money","2024-01-01","2024-01-31",
                minimumDue=50000,due="2024-02-02",graceAmount=70000,graceDate="2024-02-10")
            dao.setup(Profile(),Wallet("credit","Личная карта","RUB",-70000,c.start,type=CREDIT),
                Wallet("money","Наличные","RUB",90000,c.start))
            db.catalogDao().seed()
            db.tradeDao().saveParty(Party("buyer","Клиент",supplier=false,customer=true))
            dao.saveContract(c)
            dao.settle("credit",1,c.end,"2024-02-06",50000,175,"")
            val a=db.analytics()
            fun report(day:String,party:String="")=statementRows(a,day,day,methods.first(),party)
            val table="Кредитные карты на дату"
            check(a.book.cardCalendar(c.due).single().payments.isEmpty())
            val paid=a.book.cardCalendar(c.graceDate).single()
            check(paid.payments.single().fee==175L && paid.credited==50000L)
            check(paid.payments.single()==a.book.payment(c.wallet,c.end))
            check(report(c.due).sheets.none {it.name==CARD_DAYS})
            val detail=report(c.graceDate).table(CARD_DAYS).rows.single()
            check(detail.take(7)==listOf("2024-02-06","Зачислено за день","500.00","RUB","Личная карта",c.end,"500.00"))
            check(detail[8]=="Сумма набрана 06.02.2024 · позже срока на 4 дн." && detail[9]==null)
            val before=report(c.due).table(table)
            check(before.rows.map {it[2]}==listOf("0.00","500.00","500.00","500.00","700.00","700.00"))
            val after=report(c.graceDate).table(table)
            check(after.rows.map {it[2]}==listOf("500.00","500.00","0.00","500.00","700.00","200.00","200.00"))
            check(after.rows.all {it[0]==c.graceDate && it[3]=="RUB" && it[5]==c.end && it[7]==c.wallet})
            val customer=report(c.graceDate,"buyer")
            check(customer.sheets.none {it.name==table || it.name==CARD_DAYS})
            check(customer.sheets.none {sheet->sheet.rows.any {row->row.any {it?.contains("Личная карта")==true}}})
        }
    }

    @Test fun closingExampleKeepsCustomerAndSupplierBalancesSeparate()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val snapshot=closingExample(db)
            check(Exchange.write(snapshot,report=true).size>500)
        }
    }

    @Test fun dealWindowsMatchFullScanAcrossFiveYearsAndClientFilters() {
        check(dealPeriodProbe().split(",").map {it.toLong()}.all {it>=0})
    }

    @Test fun compactDatesKeepOpenBoundsEarlyYearsAndFallbackOrder() {
        val rows=listOf("1999-12-31","0001-01-01","2000-02-29","9999-12-31","2026-01-01")
            .mapIndexed {i,day->Deal("d"+i,"buyer",day)}
        val outcomes=rows.associate {it.id to DealResult(500,0,it.day,null,400,null,null)}
        val index=DealPeriodIndex(rows,outcomes)
        check(index.select("0001-01-01","9999-12-31","")==rows)
        check(index.select("0001-01-01","0001-01-01","")==listOf(rows[1]))
        check(index.select("9999-12-31","9999-12-31","")==listOf(rows[3]))
        check(index.select("","2000-02-29"," ")==rows.take(3))
        check(index.select("2000-01-01","9999-12-31","missing").isEmpty())
        val revised=outcomes+("d1" to outcomes.getValue("d1").copy(fulfilled="0000-01-01"))
        check(DealPeriodIndex(rows,revised).select("0000-01-01","0000-01-01","")==listOf(rows[1]))
        val legacy=outcomes+("d1" to outcomes.getValue("d1").copy(fulfilled="1999-12-31T12:00"))
        check(DealPeriodIndex(rows,legacy).select("1999-12-31","2000-01-01","")==rows.take(2))
        check(runCatching {index.select("2026-01-02","2026-01-01","")}.isFailure)
    }

    @Test fun fulfillmentAndRecognitionShareOneRowAndKeepJournalOrder() {
        val day="2024-02-29"
        val later="2024-03-07"
        val orders=listOf("old","later","instant","partial","advance","other")
            .map {Deal(it,if(it=="other") "b" else "a","2024-01-01")}
        fun result(delivery:String?,paid:String?)=DealResult(100,if(paid==null) 25L else 100L,delivery,
            if(delivery==null || paid==null) null else maxOf(delivery,paid),70L,null,paid)
        val data=mapOf("old" to result(day,later),"later" to result(later,later),
            "instant" to result(day,day),"partial" to result(day,null),
            "advance" to result(null,day),"other" to result(later,day))
        val index=DealPeriodIndex(orders,data)
        fun ids(first:String,last:String,client:String="")=index.select(first,last,client).map {it.id}
        check(ids("2024-01-01","2024-02-28").isEmpty())
        check(ids(day,day)==listOf("old","instant","partial"))
        check(ids("2024-03-01","2024-03-06").isEmpty())
        check(ids(later,later)==listOf("old","later","other"))
        check(ids(later,later,"a")==listOf("old","later"))
        check(ids(day,later)==listOf("old","later","instant","partial","other"))
        check(ids(day,later,"b")==listOf("other"))
        check(ids("2024-03-08","2024-03-31").isEmpty())
        val amended=DealPeriodIndex(orders,data+("old" to result(day,null)))
        check(amended.select(later,later,"a").map {it.id}==listOf("later"))
        check(ids(later,later,"a")==listOf("old","later"))
    }

    @Test fun profileRehearsalTracksDelayedPaymentTaxesAndTimeByWeek()=runBlocking {
        val context=RuntimeEnvironment.getApplication()
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0].copy(name="PrivateWallet"))
            val day="2026-03-01"
            val next="2026-03-08"
            val end="2026-03-14"
            db.tradeDao().saveParty(Party("client","PrivateClient",customer=true))
            val sales=Sales(db)
            sales.create(Deal("work","client",day,service="PrivateService"),
                listOf(Sold("work","svc","1","2500","услуга")))
            sales.deliver(Handover("done","work",day),emptyMap())
            sales.receipt("client",SettlementInput("",day,100000L,"card"),mapOf("work" to 100000L))
            sales.receipt("client",SettlementInput("",next,150000L,"card"),mapOf("work" to 150000L))
            j.commit(Draft(kind=0,wallet="card",label="Аренда",business=true,amount="250",day=day))
            db.workshopDao().record(WorkLog("visit","work",day,"Услуга",120))
            TaxBook(db).record(TaxBill("work",1,true,regimes[0],"ИП",day,end,end,"",15000L,
                source="Пример",confirmed=true),emptyList())
            val before=db.exportAll().sheets
            val model=db.analytics()
            val early=model.report(day,"2026-03-07","FIFO")
            check(early.expected.single().document=="work" && early.net== -25000L)
            val late=model.report(next,end,"FIFO")
            check(late.earned.single().document=="work" && late.net==235000L)
            check(model.explainsPeriod(next..end,late))
            check(!model.explainsPeriod(next..end,late.copy(taxes=emptyList())))
            check(!model.explainsPeriod(next..end,late.copy(earned=late.earned+late.earned)))
            check(!model.explainsPeriod(next..end,late.copy(revenue=late.revenue.map {it.copy(value=1L)})))
            val audit=db.checkProfile(context,day,end,"FIFO").business
            check(audit.windows==2 && audit.pending==1 && audit.recognized==1 && audit.unvalued==0)
            check(audit.reportUs>=0L && audit.relatedUs>=0L && "Private" !in audit.summary())
            check(db.exportAll().sheets==before)
        }
    }

    @Test fun weeklyAuditDetectsEarlierDebtEvenWithSameClosingTotals()=runBlocking {
        val context=RuntimeEnvironment.getApplication()
        val first="2026-04-01"
        val last="2026-04-14"
        suspend fun profile(partial:String):Analytics {
            val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
            try {
                db.journal().setup(Profile(),legacyWallets[0])
                db.tradeDao().saveParty(Party("customer","PrivateClient",customer=true))
                val sales=Sales(db)
                sales.create(Deal("service","customer",first,service="Выезд"),
                    listOf(Sold("service","svc","1","500","услуга")))
                sales.deliver(Handover("delivery","service",first),emptyMap())
                sales.receipt("customer",SettlementInput("",partial,20000L,"card"),mapOf("service" to 20000L))
                sales.receipt("customer",SettlementInput("",last,30000L,"card"),mapOf("service" to 30000L))
                return db.analytics()
            } finally {db.close()}
        }
        val source=profile("2026-04-07")
        val changed=profile("2026-04-08")
        check(source.customerClosing(last)==changed.customerClosing(last))
        check(source.report(first,last,"FIFO").net==changed.report(first,last,"FIFO").net)
        val error=runCatching {source.checkBusinessPeriods(changed,first,last,"FIFO")}.exceptionOrNull()
        check(error is ImportIssue && "Покупатели" in error.detail && "Private" !in error.detail)
    }

    @Test fun profileChecksSupplierCarrierAndStockOnIntermediateDays()=runBlocking {
        val context=RuntimeEnvironment.getApplication()
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            closingExample(db)
            val first="2026-03-01"
            val last="2026-04-11"
            val before=db.exportAll().sheets
            val audit=db.checkProfile(context,first,last,methods.first()).business
            check(audit.windows==6)
            val model=db.analytics()
            check(model.checkBusinessPeriods(db.analytics(),"2024-01-01","2026-12-31","FIFO").windows==12)
            check(db.exportAll().sheets==before)
        }
    }

    @Test fun periodSamplesCoverLeapDayAndKeepBothEndsOfLongSelections() {
        val first=java.time.LocalDate.of(2024,2,26)
        for(days in listOf(1,6,7,8,28,84,85,365,366,1800)) {
            val last=first.plusDays(days-1L)
            val windows=checkWindows(first.toString(),last.toString())
            check(windows.first().start==first.toString() && windows.last().endInclusive==last.toString())
            check(windows.size==minOf(12,(days+6)/7))
            check(windows.zipWithNext().all {(a,b)->a.endInclusive<b.start})
            val covered=windows.sumOf {w->
                val count=java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(w.start),
                    java.time.LocalDate.parse(w.endInclusive))+1
                check(count in 1L..7L)
                count
            }
            check(covered==minOf(days,84).toLong())
        }
        check(runCatching {checkWindows("2026-02-01","2026-01-31")}.exceptionOrNull() is ImportIssue)
    }

    @Test fun devicePeriodCheckReadsOnlyOneSnapshotAndExposesNoAccountDetails()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0].copy(name="A-private-wallet"),legacyWallets[1])
            val first="2026-01-01"
            val last="2026-01-14"
            val transfer=Draft(kind=2,wallet="card",target="cash",day=first,amount="8300",received="100",fee="5")
            j.commit(transfer)
            j.commit(Draft(kind=0,wallet="cash",day=last,amount="10",label="Private-category"))
            j.commit(Draft(kind=0,wallet="card",day="2026-02-01",amount="20",label="Другой период"))
            val before=db.exportAll()
            val snapshot=j.ledger()
            val audit=snapshot.checkPeriods(first,last)
            check(audit.windows==2 && audit.total==3 && audit.sampled==2 && audit.detailRows==4)
            val lines=snapshot.cashLines(first..last)
            fun accepts(details:List<CashLine>)=auditCashLines(snapshot.inPeriod(first..last),
                snapshot.valuation.costs,details,snapshot.wallets.associateBy {it.id})
            check(accepts(lines))
            check(!accepts(lines.dropLast(1)) && !accepts(lines+lines.last()))
            check(!accepts(lines.filterNot {it.kind==3}))
            check(!accepts(lines.map {it.copy(figure=it.figure.copy(value=1L))}))
            check(!accepts(lines.map {it.copy(wallet=snapshot.wallets.first())}))
            check(!accepts(lines.map {it.copy(figure=it.figure.copy(document="other"))}))
            check(audit.replayUs>=0 && audit.indexedUs>=0)
            val text=audit.summary(first,last)
            check(listOf("A-private-wallet","Private-category",transfer.document,"8300,00","USD").none {it in text})
            val empty=snapshot.checkPeriods("2026-01-02","2026-01-13")
            check(empty.sampled==0 && "нет операций" in empty.summary("2026-01-02","2026-01-13"))
            check(runCatching {snapshot.copy(rows=snapshot.rows.reversed()).checkPeriods(first,last)}.exceptionOrNull() is ImportIssue)
            check(db.exportAll()==before)
        }
    }

    @Test fun comparisonSeparatesUnpricedBalanceFromKnownDebitAndReversal()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","film",1,"Лента","","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("a","Склад"))
            val day="2026-03-02"
            val ids=dao.receive("pair","v","a",day,"",START_STOCK,listOf(Intake("4",4000L),Intake("4")))
            dao.issue("use","a",day,USE,mapOf(ids.first() to "2"))
            val unpriced=db.analytics().compareCosts("v","a",day,6000L)
            check(unpriced.all {it.left==null})
            check(unpriced.map {it.used}==listOf(2000L,null,2000L))
            check(unpriced.map {it.profit}==listOf(4000L,null,4000L))
            dao.reverseIssue("use",1)
            check(db.analytics().compareCosts("v","a",day).all {it.left==null && it.used==0L})
            db.completeOpeningCost(ids.last(),8000L,"Ведомость")
            dao.issue("sale","a",day,SHIP,mapOf(ids.last() to "4"))
            val priced=db.analytics().compareCosts("v","a",day,9000L)
            check(priced.map {it.used}==listOf(8000L,6000L,4000L))
            check(priced.map {it.left}==listOf(4000L,6000L,8000L))
            check(priced.map {it.profit}==listOf(1000L,3000L,5000L))
        }
    }

    @Test fun routeBookMatchesEitherEndpointOnceAndExcludesUnrelatedSites()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","film",1,"Лента","","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            for(site in listOf("Дом","Цех","Резерв")) dao.savePlace(Place(site,site))
            val day="2026-03-01"
            val end="2026-03-02"
            val ids=dao.receive("stock","v","Дом",day,"Т-2",START_STOCK,listOf(Intake("4",4000L),Intake("4",8000L)))
            val s=dao.snapshot(cat.catalog())
            val sites=s.places.associateBy {it.id}
            dao.relocate(Relocation("pair",sites.getValue("Дом"),sites.getValue("Цех"),end,
                s.active().filter {it.item.id==ids.last()}))
            val a=db.analytics()
            for((i,method) in methods.withIndex()) {
                val expected=listOf(8000L,6000L,4000L)[i]
                val row=a.stockTurnover(end,end,method).routes.single().row
                check(row.title.contains("Дом → Цех · Лента · 4 кг · Т-2 · "+ids.last()))
                check(row.title.contains(rubles(8000L)) && row.value==expected)
                val proof=a.stockProof(row,method)
                check(proof.event?.reason==SITE_IN && proof.physical?.item==ids.last())
                if(method=="FIFO") check(proof.fifo.single().source.item==ids.first() && proof.fifo.single().amount==4000L)
                if(method==methods[1]) check(proof.pooledAmount==12000L && proof.pooledQuantity?.label()=="8")
                val all=statementRows(a,end,end,method).table(STOCK_ROUTES).rows.single()
                check(all[0]==end && all[2]==display(expected).replace(',','.') && all[3]=="move/pair")
                for(site in listOf("","Дом","Цех","Резерв")) {
                    val file=stockStatement(a,StockExport(end,end,method,site,site,"По сумме"))
                    if(site=="Резерв") check(file.sheets.none {it.name==STOCK_ROUTES})
                    else check(file.table(STOCK_ROUTES).rows.single()==all)
                }
                check(a.stockTurnover(day,day,method).routes.isEmpty())
            }
        }
    }

    @Test fun repeatedRoutesKeepSeparateUnitsAndPreserveMissingCostInExcel()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","pack",1,"Пакет","","шт"),emptyMap())
            val dao=db.stockDao()
            dao.savePlace(Place("a","Склад"))
            dao.savePlace(Place("b","Магазин"))
            val day="2026-03-02"
            val ids=dao.receive("stock","v","a",day,"",START_STOCK,listOf(Intake("6",6001L),Intake("6")))
            suspend fun move(token:String,from:String,to:String) {
                val s=dao.snapshot(cat.catalog())
                dao.relocate(Relocation(token,s.places.single {it.id==from},s.places.single {it.id==to},day,s.active()))
            }
            move("go","a","b")
            dao.issue("use","b",day,USE,mapOf(ids.first() to "2"))
            move("back","b","a")
            val a=db.analytics()
            val request=StockExport(day,day,methods.first(),"","","По сумме")
            val report=request.snapshot(a)
            val rows=report.table(STOCK_ROUTES).rows
            check(rows.size==4 && rows.count {it[2]=="Нет полной оценки"}==2)
            val back=rows.single {it[3]=="move/back" && it[2]=="40.01"}
            check(back[1]!!.contains("Магазин → Склад · Пакет · 4 шт"))
            val flow=a.stockTurnover(day,day,methods.first())
            check(flow.routes.map {it.row.stockMove}.distinct().size==4)
            check(flow.incoming.size==2 && flow.outgoing.single().value== -2000L)
            check(Exchange.checkReport(Exchange.write(report,true),report).contains(request.heading))
        }
    }

    @Test fun transferCarriesTheChosenValuationAcrossSitesWithoutCreatingGlobalTurnover()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","film",1,"Лента","250","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("a","Цех"))
            dao.savePlace(Place("b","Дом"))
            val day="2026-03-01"
            val end="2026-03-02"
            val ids=dao.receive("open","v","a",day,"",START_STOCK,listOf(Intake("4",4000L),Intake("4",8000L)))
            val original=dao.snapshot(cat.catalog())
            val chosen=original.active().filter {it.item.id==ids.last()}
            dao.relocate(Relocation("pair",original.places.single {it.id=="a"},original.places.single {it.id=="b"},end,chosen))
            val a=db.analytics()
            val stock=a.sales.stock
            val expected=listOf(8000L,6000L,4000L)
            check(a.compareCosts("v","b",end,null).map {it.left}==expected)
            check(a.compareCosts("v","a",end,null).all {it.used==0L})
            for((i,method) in methods.withIndex()) {
                val r=a.report(end,end,method)
                val values=r.inventory.associate {it.lot!!.second to it.value}
                check(values==mapOf("a" to 12000L-expected[i],"b" to expected[i]))
                val positions=stock.positions(end,r.inventory)
                val flow=a.stockTurnover(end,end,method)
                check(flow.incoming.isEmpty() && flow.outgoing.isEmpty())
                val incoming=StockSummary(positions,flow,"b").incoming.single()
                val outgoing=StockSummary(positions,flow,"a").outgoing.single()
                check(incoming.value==expected[i] && outgoing.value== -expected[i])
                check(a.stockProof(outgoing,method).event?.reason==SITE_OUT)
                check(a.stockProof(incoming,method).event?.reason==SITE_IN)
                val sheet=stockStatement(a,StockExport(end,end,method,"b","Дом","По сумме"))
                check(sheet.table(STOCK_PIECES).rows.single()[4]==ids.last())
                check(sheet.table("Поступления запасов").rows.size==1)
            }
            dao.issue("use","b",end,USE,mapOf(ids.last() to "1"))
            val now=db.analytics()
            check(now.compareCosts("v","b",end,null).map {it.used}==listOf(2000L,1500L,1000L))
            for((i,method) in methods.withIndex()) {
                val costs=now.closing(method,end).stockValues
                check(costs["v" to "b"]==expected[i]*3/4)
                check(now.stockTurnover(day,end,method).outgoing.single().value== -(expected[i]/4))
            }
        }
    }

    @Test fun stockSummarySeparatesUnitsSitesAndObservedLengthsThroughClosing()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            val fields=mapOf("material" to "ПВД","width" to "20","gauge" to "80")
            cat.createVariant(Variant("v","film",1,"Лента","250","кг"),fields)
            cat.createVariant(Variant("b","bag",1,"Пакет","","шт"),fields+("length" to "30"))
            val dao=db.stockDao()
            dao.savePlace(Place("a","Цех"))
            dao.savePlace(Place("h","Дом"))
            val day="2026-03-01"
            val end="2026-03-31"
            val m=LengthResult(number("4"),number("80"),null,"Замер")
            val e=LengthResult(number("2"),null,number("32"),"Расчёт")
            val ids=dao.receive("open","v","a",day,"",START_STOCK,
                listOf(Intake("4",40000,m),Intake("4",40000,m),Intake("2",20000,e)))
            dao.receive("units","b","a",day,"",START_STOCK,listOf(Intake("120",6000)))
            val home=dao.receive("home","v","h",day,"",START_STOCK,listOf(Intake("3"))).single()
            dao.issue("use","a",end,USE,mapOf(ids.first() to "1"))
            dao.issue("leave","h","2026-04-01",SHIP,mapOf(home to "3"))
            val a=db.analytics()
            for(method in methods) {
                fun summary(until:String,site:String):StockSummary {
                    val r=a.report(day,until,method)
                    return StockSummary(a.sales.stock.positions(until,r.inventory),a.stockTurnover(day,until,method),site)
                }
                val before=summary(day,"a")
                check(before.groups.any {it.caption=="Метраж по замеру · 160 м"})
                val site=summary(end,"a")
                check(site.balances.sumKnown()==96000L)
                check(site.incoming.sumKnown()==106000L && site.outgoing.sumKnown()==-10000L)
                check(site.groups.map {it.caption}.toSet()==setOf("Остаток · 9 кг","Остаток · 120 шт",
                    "Метраж по замеру · 80 м","Расчётный метраж · 92 м"))
                val total=summary(end,"")
                check(total.balances.sumKnown()==null && total.groups.any {it.caption=="Остаток · 12 кг"})
                val missing=total.groups.single {it.caption=="Без метража · 1 экз."}
                check(missing.lines.single().lot==("v" to "h"))
                check(total.groups.single {it.caption=="Позиции без стоимости · 1"}.lines==missing.lines)
                val closed=summary("2026-04-01","h")
                check(closed.balances.isEmpty() && closed.groups.isEmpty() && closed.outgoing.single().document=="leave")
                val report=statementRows(a,day,end,method)
                val titles=report.table("Остатки").rows.map {it[1]}
                val line=site.groups.single {it.caption=="Остаток · 9 кг"}.lines.single()
                check(line.title=="Лента · Цех · 9 кг · по замеру 80 м · расчётно 92 м")
                check(line.title in titles && missing.lines.single().title in titles)
            }
        }
    }

    @Test fun warehouseReportOnlyIncludesSelectedBalancesUnitsAndMovements()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val cat=db.catalogDao()
            cat.seed()
            val props=mapOf("material" to "ПВД","width" to "20","gauge" to "80")
            cat.createVariant(Variant("film","film",1,"Лента","210","кг"),props)
            cat.createVariant(Variant("bag","bag",1,"Пакет","","шт"),props+("length" to "30"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Цех"))
            dao.savePlace(Place("h","Второй склад"))
            val start="2026-03-01"
            val end="2026-03-31"
            val weight=LengthResult(number("4"),number("80"),null,"Замер")
            val rolls=dao.receive("initial","film","s","2026-02-28","",START_STOCK,
                listOf(Intake("4",40000,weight),Intake("4",40000,weight)))
            dao.receive("bags","bag","s",start,"",START_STOCK,listOf(Intake("120",6000)))
            val outside=dao.receive("outside","film","h",start,"Чужая партия",START_STOCK,listOf(Intake("3"))).single()
            dao.issue("cut","s",end,USE,mapOf(rolls.first() to "1.5"))
            dao.issue("out","h","2026-04-01",SHIP,mapOf(outside to "3"))
            val original=db.exportAll()
            val model=db.analytics()
            for(method in methods) {
                val request=StockExport(start,end,method,"s","Цех","По сумме","hidden-client")
                val report=stockStatement(model,request)
                check(report.sheets.map {it.name}==listOf("Итоги","Остатки","Поступления запасов",
                    "Выбытия запасов","Сводка по единицам","Количество по позициям",STOCK_PIECES))
                check(listOf("Чужая партия","Второй склад","outside","hidden-client").none {it in report.toString()})
                val totals=report.table("Итоги").rows
                check(totals.first()[1]==request.heading)
                check(totals.drop(1).map {it[2]}==listOf("710.00","60.00","-150.00"))
                check(report.table("Остатки").rows.first()[1]!!.startsWith("Лента"))
                val units=report.table("Сводка по единицам").rows
                val pieces=report.table(STOCK_PIECES).rows.associateBy {it[4]}
                check(pieces.size==3 && outside !in pieces)
                val cut=pieces.getValue(rolls.first())
                check(cut[2]=="2.5" && cut[5]==null && cut[6]!!.toBigDecimal().label()=="50")
                check(cut.subList(7,11)==listOf("210","кг","2026-02-28","4"))
                check("расчётно" in physicalStockLabel(cut) && "по замеру" !in physicalStockLabel(cut))
                val whole=pieces.getValue(rolls.last())
                check(whole[2]=="4" && whole[5]!!.toBigDecimal().label()=="80" && whole[6]==null)
                val bag=pieces.values.single {it[3]=="шт"}
                check(bag[2]=="120" && bag[7]==null && "цена не задана" in physicalStockLabel(bag))
                check(units.map {it[2]!!.toBigDecimal().label()+" "+it[3]}.toSet()==setOf("6,5 кг","120 шт","80 м","50 м"))
                check(report.table("Поступления запасов").rows.single()[3]=="bags")
                val bytes=Exchange.write(report,true)
                check(Exchange.checkReport(bytes,report).contains(request.heading))
                check(runCatching {Exchange.read(bytes)}.exceptionOrNull() is ImportIssue)
                val wrong=stockStatement(model,request.copy(order="По названию"))
                check(runCatching {Exchange.checkReport(bytes,wrong)}.exceptionOrNull() is ImportIssue)
                check(runCatching {stockStatement(model,request.copy(site="absent"))}.exceptionOrNull() is ImportIssue)
                val all=stockStatement(model,request.copy(site="",siteName=""))
                check(all.table("Итоги").rows[1][2]=="Нет полной оценки")
                val empty=stockStatement(model,request.copy(first="2026-04-01",last="2026-04-01",site="h",siteName="Второй склад"))
                check(empty.table("Остатки").rows.isEmpty() && empty.table("Итоги").rows[1][2]=="0.00")
                check(empty.table("Выбытия запасов").rows.single()[2]=="Нет полной оценки")
            }
            check(db.exportAll()==original)
        }
    }

    @Test fun cashStatementShowsBothCurrenciesWithoutDoublingTaggedFees()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            val day="2026-03-14"
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            j.commit(Draft(kind=0,wallet="card",day=day,amount="20",label="Обед"))
            j.commit(Draft(kind=2,wallet="card",target="cash",day=day,amount="8300",received="100",
                fee="15",business=true,tags="Заказ, Юг"))
            val original=db.exportAll()
            val filter=CashSelection(purpose=CashPurpose.BUSINESS,tag=MovementTag("Юг"))
            val request=CashExport(day,day,methods.first(),filter,"","Метка","По названию","hidden-client")
            val book=j.ledger()
            val both=cashStatement(book,request)
            check(both.table("Итоги").rows.drop(1).map {it[2]}==listOf("15.00","0.00","8300.00","8300.00"))
            check(both.table("По группам").rows.take(2).map {it[1]}==listOf("Расходы · Заказ","Расходы · Юг"))
            check(both.table("Движения по счетам").rows.size==3)
            check("Обед" !in both.toString() && "hidden-client" !in both.toString())
            val card=request.copy(filter=filter.copy(account="card"),accountName="Карта · RUB")
            val report=cashStatement(book,card)
            check(report.table("Остатки по счетам").rows.map {it[2]}==listOf("10000.00","1665.00"))
            check(report.table("Движения по счетам").rows.map {it[2]}==listOf("-8300.00","-15.00"))
            check(report.table("Итоги").rows.last()[2]=="0.00")
            val bytes=Exchange.write(report,true)
            check(Exchange.checkReport(bytes,report).contains(card.heading))
            check(runCatching {Exchange.checkReport(bytes,both)}.exceptionOrNull() is ImportIssue)
            check(runCatching {Exchange.read(bytes)}.exceptionOrNull() is ImportIssue)
            check(runCatching {cashStatement(book,card.copy(accountName="Другой счёт"))}.exceptionOrNull() is ImportIssue)
            val none=cashStatement(book,card.copy(filter=card.filter.copy(tag=MovementTag("Неизвестно"))))
            check(none.sheets.map {it.name}==listOf("Итоги","Остатки по счетам"))
            check(none.table("Остатки по счетам")==report.table("Остатки по счетам"))
            check(db.exportAll()==original)
        }
    }

    @Test fun cashStatementKeepsMissingBasisDistinctFromZero() {
        val day="2026-03-14"
        val account=Wallet("old","Архив","EUR",10000L,day,business=true,archived=true)
        val expense=Posted(Revision("a","d",1,day,0,"Кофе",false,false,"Тест",1L,tags="Без меток"),
            "old",-1000L,null,null)
        val book=Ledger(listOf(account),listOf(expense),null)
        val request=CashExport(day,day,methods.first(),CashSelection(tag=MovementTag("Без меток")),"","День","По сумме")
        val report=cashStatement(book,request)
        check(report.table("Итоги").rows[1][2]=="Нет полной оценки")
        check(report.table("Итоги").rows[2][2]=="0.00")
        check(report.table("Остатки по счетам").rows.last()[1]!!.contains("90,00 EUR"))
        val without=cashStatement(book,request.copy(filter=CashSelection(tag=MovementTag(""))))
        check(without.table("Итоги").rows[1][2]=="0.00")
    }

    @Test fun cashBranchIncludesDescendantsOnceAndTracksMovesWithoutChangingHistory()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            val day="2026-03-14"
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            val car=Category("car",0,"Авто")
            val repair=Category("repair",0,"Сервис","car")
            val oil=Category("oil",0,"Масло","repair")
            val store=Category("store",0,"Покупки")
            for(node in listOf(car,repair,oil,store,Category("refund",1,"Авто"))) j.saveCategory(node)
            fun payment(id:String,value:String,kind:Int=0,business:Boolean=true)=Draft(
                kind=kind,day=day,wallet="card",categoryId=id,amount=value,business=business,tags="Север, Заказ")
            j.commit(payment("car","40"))
            j.commit(payment("repair","60",business=false))
            j.commit(payment("oil","300"))
            j.commit(payment("refund","100",kind=1))
            j.commit(Draft(kind=2,day=day,wallet="card",target="cash",amount="83",received="1",fee="2",business=true))
            val posted=j.ledger()
            val branch=CashBranch("car",0,"Авто")
            val chosen=CashSelection(branch=branch)
            val before=chosen.applyTo(posted.walletPeriods(day..day),"Категория")
            check(before.branches.containsAll(listOf(branch,CashBranch("refund",1,"Авто"),CashBranch("oil",0,"Авто → Сервис → Масло"))))
            check(before.sections.keys==setOf(0) && before.sections.getValue(0).sumKnown()==40000L)
            check(before.groups.getValue(0).size==3)
            check(before.balances.single {it.wallet.id=="card"}.end.quantity==961500L)
            val request=CashExport(day,day,methods.first(),chosen.copy(purpose=CashPurpose.BUSINESS,
                tag=MovementTag("север")),"","Категория","По сумме")
            val report=cashStatement(posted,request)
            check(report.table("Итоги").rows[1][2]=="340.00")
            check(report.table("Итоги").rows.first()[1]!!.contains("Расходы · Авто"))
            check(report.table("По группам").rows.first()[1]=="Расходы · Авто → Сервис → Масло")
            val bytes=Exchange.write(report,true)
            check(Exchange.checkReport(bytes,report).contains(request.heading))
            j.saveCategory(oil.copy(name="Смазка",parent="store",hidden=true))
            val after=j.ledger()
            check(after.rows==posted.rows)
            val now=cashStatement(after,request)
            check(now.table("Итоги").rows[1][2]=="40.00")
            check(runCatching {Exchange.checkReport(bytes,now)}.exceptionOrNull() is ImportIssue)
            val moved=cashStatement(after,request.copy(filter=chosen.copy(branch=CashBranch("store",0,"Покупки"))))
            check(moved.table("По группам").rows.single()[1]=="Расходы · Покупки → Смазка")
            j.saveCategory(car.copy(name="Машина"))
            check(runCatching {cashStatement(j.ledger(),request)}.exceptionOrNull() is ImportIssue)
        }
    }

    @Test fun tagTotalsSeparateMissingFromLiteralAndMatchTheCaseInsensitiveFilter() {
        val day="2026-03-14"
        val wallet=Wallet("card","Карта","RUB",10000L,day)
        val lines=listOf("","Без меток","Дача","дача","«Без меток»").mapIndexed {i,tags->
            CashLine(0,wallet,"Быт",tags,Figure(day,"Запись",100L,"doc"+i))
        }
        val groups=groupCashLines(lines,"Метка").getValue(0).toMap()
        check(groups.getValue("Без меток").single().document=="doc0")
        check(groups.getValue("«Без меток»").single().document=="doc1")
        check(groups.getValue("««Без меток»»").single().document=="doc4")
        check(groups.getValue("Дача").sumKnown()==200L && groups.size==4)
    }

    @Test fun reportShortcutsCoverLeapDaysAndYearBoundaries() {
        fun period(preset:ReportPreset,at:String)=preset.dates(java.time.LocalDate.parse(at))
        check(period(ReportPreset.WEEK,"2027-01-01")==("2026-12-26".."2027-01-01"))
        check(period(ReportPreset.TODAY,"2027-01-01")==("2027-01-01".."2027-01-01"))
        check(period(ReportPreset.YESTERDAY,"2027-01-01")==("2026-12-31".."2026-12-31"))
        check(period(ReportPreset.LAST_MONTH,"2027-01-01")==("2026-12-01".."2026-12-31"))
        check(period(ReportPreset.LAST_MONTH,"2024-03-31")==("2024-02-01".."2024-02-29"))
        check(period(ReportPreset.MONTH,"2024-02-29")==("2024-02-01".."2024-02-29"))
        check(period(ReportPreset.YEAR,"2024-02-29")==("2024-01-01".."2024-02-29"))
        check(period(ReportPreset.LAST_YEAR,"2025-12-31")==("2024-01-01".."2024-12-31"))
    }

    @Test fun decemberExpenseCanBeInOpeningBalanceOrInTheSevenDayBreakdown()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val day=java.time.LocalDate.parse("2027-01-01")
            check(j.commit(Draft(kind=0,wallet="card",day="2026-12-31",amount="125,50",label="Пример")))
            val ledger=j.ledger()
            fun account(preset:ReportPreset)=ledger.walletPeriods(preset.dates(day)).single {it.wallet.id=="card"}
            val annual=account(ReportPreset.YEAR)
            val week=account(ReportPreset.WEEK)
            check(annual.end==week.end && annual.start==annual.end)
            check(week.start.quantity-week.end.quantity==12550L)
            check(week.explain("2026-12-26").size==annual.explain("2027-01-01").size+1)
        }
    }

    @Test fun revenueCheckSplitsAReceiptAcrossMonthsClientsAndFreight()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val jan="2024-01-25"
            val feb="2024-02-29"
            val march="2024-03-07"
            db.journal().setup(Profile(),legacyWallets[0])
            for(who in listOf("a","b")) db.tradeDao().saveParty(Party(who,"Клиент "+who,customer=true))
            val sales=Sales(db)
            val early=sales.receipt("a",SettlementInput("",jan,100000L,"card"),emptyMap())
            val first=Deal("visit","a",feb,service="Консультация",compensation=10000L,freight=15000L)
            val second=Deal("setup","a",feb,service="Установка")
            sales.create(first,listOf(Sold(first.id,"work","1","500","услуга")))
            sales.create(second,listOf(Sold(second.id,"work","1","900","услуга")))
            sales.assign(early,mapOf(first.id to 60000L,second.id to 30000L))
            sales.deliver(Handover("one",first.id,feb),emptyMap())
            sales.deliver(Handover("two",second.id,feb),emptyMap())
            val partial=sales.receipt("a",SettlementInput("",feb,20000L,"card"),mapOf(second.id to 20000L))
            val outside=sales.receipt("b",SettlementInput("",feb,7500L,"card"),emptyMap())
            val last=sales.receipt("a",SettlementInput("",march,40000L,"card"),mapOf(second.id to 40000L))
            val a=db.analytics()
            fun checkPeriod(start:String,end:String,id:String=""):RevenueCheck {
                val rows=a.report(start,end,methods.first(),id).revenue
                val result=a.sales.revenueCheck(start..end,id,rows)
                check(result.reconciled && result.result==rows.sumKnown())
                check(result.received.sumKnown()==a.clientsFor(start..end,id,"Клиент",rows).flatMap {it.received}.sumKnown())
                return result
            }
            val pre=checkPeriod(jan,jan)
            check(pre.result==0L && pre.deferred.single().value==100000L && pre.earlier.isEmpty())
            val cut=checkPeriod(feb,feb,"a")
            check(cut.received.single().document==partial && cut.deferred.single().value==20000L)
            check(cut.earlier.single().document==early && cut.earlier.single().value==60000L)
            check(cut.result==60000L && cut.deferred.single().origin==ReportOrigin.MONEY)
            val all=checkPeriod(feb,feb)
            check(all.result==cut.result && all.received.sumKnown()==27500L)
            check(all.deferred.map {it.document}.toSet()==setOf(partial,outside))
            val final=checkPeriod(march,march)
            check(final.earlier.associate {it.document to it.value}==mapOf(early to 30000L,partial to 20000L))
            check(final.received.single().document==last && final.deferred.isEmpty() && final.result==90000L)
            val full=checkPeriod(jan,march,"a")
            check(full.deferred.single().value==10000L && full.earlier.isEmpty() && full.result==150000L)
            check(checkPeriod("2024-04-01","2024-04-30").result==0L)
            // Equal total is insufficient if a receipt is assigned to the wrong sale.
            val bad=a.report(jan,march,methods.first()).revenue.map {it.copy(value=75000L)}
            val invalid=a.sales.revenueCheck(jan..march,"a",bad)
            check(invalid.result==bad.sumKnown() && !invalid.reconciled)
        }
    }

    @Test fun revenueWorkbookKeepsSharesTiedToDealsAndHidesUnrelatedAmounts()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            for(id in listOf("own","elsewhere")) db.tradeDao().saveParty(Party(id,"Клиент "+id,customer=true))
            val jan="2024-01-31"
            val feb="2024-02-29"
            val march="2024-03-01"
            val sales=Sales(db)
            val advance=sales.receipt("own",SettlementInput("",jan,45678L,"card"),emptyMap())
            val other=sales.receipt("elsewhere",SettlementInput("",feb,50000L,"card"),emptyMap())
            val later=sales.receipt("own",SettlementInput("",march,77000L,"card"),emptyMap())
            for(id in listOf("first","second")) {
                val d=Deal(id,"own",feb,service="Личное описание")
                sales.create(d,listOf(Sold(id,"service","1","200","услуга")))
                sales.deliver(Handover("ship"+id,id,feb),emptyMap())
            }
            sales.assign(advance,mapOf("first" to 20000L,"second" to 5000L))
            val finish=sales.receipt("own",SettlementInput("",feb,16500L,"card"),mapOf("second" to 15000L))
            val a=db.analytics()
            val request=RevenueExport(feb,feb,methods.first(),"own","Клиент own")
            val report=request.snapshot(a)
            val summary=report.table("Итоги").rows
            check(summary.drop(1).map {it[2]}==listOf("165.00","15.00","250.00","400.00","400.00"))
            check(report.table("Платежи периода").rows.single()[3]==finish)
            check(report.table("Вне выручки").rows.single()[2]=="15.00")
            check(report.table("Из прежних оплат").rows.single().takeLast(2)==listOf("250.00",advance))
            val parts=report.table("Доли по сделкам").rows
            check(parts.size==3 && parts.count {it[3]==advance}==2)
            check(parts.filter {it[3]==advance}.map {it[2]}.toSet()==setOf("200.00","50.00"))
            check(parts.last()[3]==finish && parts.last()[2]=="150.00")
            val text=report.sheets.flatMap {it.rows}.toString()
            check(listOf(other,later,"elsewhere","456,78","456.78","Личное описание").none {it in text})
            val bytes=Exchange.write(report,true)
            check(Exchange.checkReport(bytes,report).contains("Клиент own"))
            val combined=request.copy(returnClient="",clientName="").snapshot(a)
            check(combined.table("Платежи периода").rows.size==2)
            check(runCatching {Exchange.checkReport(bytes,combined)}.exceptionOrNull() is ImportIssue)
            check(runCatching {request.copy(clientName="Другое имя").snapshot(a)}.exceptionOrNull() is ImportIssue)
            val empty=request.copy(first="2024-04-01",last="2024-04-30").snapshot(a)
            check(empty.sheets.size==1 && empty.table("Итоги").rows.drop(1).all {it[2]=="0.00"})
            check(request.snapshot(db.analytics()).sheets==report.sheets)
        }
    }

    @Test fun separateCustomerRevenueSampleMatchesSourcePayments()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val report=customerPaymentsExample(db)
            val parts=report.table("Доли по сделкам").rows
            check(parts.map {it.first()}==listOf("2024-01-10","2024-02-04"))
            check(report.table("Признанные сделки").rows.single()==listOf("2024-02-04","Первый клиент","900.00","sale-one"))
            check(parts.first()[3]==report.table("Из прежних оплат").rows.single()[3])
            check(parts.last()[3]==report.table("Вне выручки").rows.single()[3])
            check(parts.last()[3]==report.table("Платежи периода").rows.single()[3])
            val text=report.sheets.flatMap {it.rows}.toString()
            check(listOf("Второй клиент","Служебная заметка","456,78","456.78","307,25","307.25").none {it in text})
            check(Exchange.checkReport(Exchange.write(report,true),report).contains("Первый клиент"))
        }
    }

    @Test fun profitSampleReconcilesConfirmedLossInNextMonthAndTaxOnlyOnce()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            splitLossExample(db)
            val book=profitExample(db)
            val lines=book.table("По документам").rows
            check(lines.single {it[1].orEmpty().startsWith("Полные потери")}[0]=="2026-04-04")
            check(lines.map {it[2]}==listOf("2500.00","200.00","-400.00","-100.00","-300.00","-57.00","-150.00","50.00"))
            check(Exchange.checkReport(Exchange.write(book,true),book).contains("Прибыль по статьям"))
        }
    }

    @Test fun profitComponentsRebuildPaidServiceAcrossPeriodsWithoutLeakingPersonalIncome()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            addProfitEntries(db)
            val first="2026-03-31"
            val last="2026-04-30"
            val before=db.exportAll()
            val a=db.analytics()
            for(method in methods) {
                val unpaid=a.profitBridge(first,method,"",a.report(first,first,method))
                check(unpaid.parts.all {it.rows.isEmpty()} && unpaid.reconciled)
                val report=a.report(last,last,method)
                val actual=a.profitBridge(last,method,"",report)
                check(actual.complete && actual.reconciled && actual.adjustments==1)
                check(actual.parts.map {it.amount}==listOf(250000L,20000L,0L,-40000L,-10000L,-30000L,0L,-15000L,5000L))
                check(actual.results.map {it.second}==listOf(270000L,220000L,190000L,175000L,180000L))
                check(actual.parts.flatMap {it.rows}.all {it.day==last})
                check(!a.profitBridge(last,method,"",report.copy(earned=report.earned.map {it.copy(value=1L)})).reconciled)
            }
            val request=ProfitExport(last,last,methods.first(),"","")
            val all=request.snapshot(a)
            check(all.table("Итоги").rows.last()[2]=="1800.00")
            check(all.table("Статьи").rows[3][2]=="-400.00")
            val bytes=Exchange.write(all,true)
            check(Exchange.checkReport(bytes,all).contains("Прибыль по статьям"))
            val one=request.copy(returnClient="client",clientName="Покупатель").snapshot(a)
            check(one.table("Итоги").rows.last()[2]=="2200.00")
            val exported=one.sheets.flatMap {it.rows}.toString()
            check(listOf("Описание визита","Аренда","Подарок","Начисления ИП","Сбор","1750.00").none {it in exported})
            check(runCatching {Exchange.checkReport(bytes,one)}.isFailure)
            check(db.exportAll().sheets==before.sheets)
        }
    }

    @Test fun profitBridgeRetainsUnknownStockCostAndSeparatesBuyerPaidFreight()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val day="2026-03-01"
            db.journal().setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("client","Клиент",customer=true))
            val catalog=db.catalogDao()
            catalog.seed()
            catalog.createVariant(Variant("v","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            db.stockDao().savePlace(Place("s","Склад"))
            val roll=db.stockDao().receive("start","v","s",day,"",START_STOCK,listOf(Intake("10"))).single()
            val sales=Sales(db)
            sales.create(Deal("goods","client",day,freight=9500L,clientPays=true),listOf(Sold("goods","v","10","295","кг")))
            sales.deliver(Handover("out","goods",day,"s"),mapOf(roll to "10"))
            sales.receipt("client",SettlementInput("",day,295000,"card"),mapOf("goods" to 295000L))
            val model=db.analytics()
            for(method in methods) {
                val result=model.report(day,day,method)
                val bridge=model.profitBridge(day,method,"",result)
                check(!bridge.complete && bridge.reconciled && result.net==null)
                check(bridge.parts.single {it.title=="Доставка покупателю за счёт ИП"}.rows.isEmpty())
                val file=ProfitExport(day,day,method,"","").snapshot(model)
                check(file.table("Итоги").rows[1][2]=="2950.00")
                check(file.table("Итоги").rows.last()[2]=="Нет полной оценки")
                check(Exchange.checkReport(Exchange.write(file,true),file).contains(method))
            }
        }
    }

    @Test fun stockFileKeepsIdenticalRollsDistinctAndDetectsChangedIdAndPrice()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val catalog=db.catalogDao()
            catalog.seed()
            catalog.createVariant(Variant("stock","film",1,"Рукав","245,75","кг"),
                mapOf("material" to "ПВД","width" to "18","gauge" to "75"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Полка"))
            val day="2026-03-01"
            val end="2026-03-31"
            val ids=dao.receive("rolls","stock","s",day,"",START_STOCK,
                listOf(Intake("4"),Intake("4"),Intake("4")))
            dao.issue("sold","s",end,SHIP,mapOf(ids.last() to "4"))
            val future=dao.receive("future","stock","s","2026-04-01","",START_STOCK,listOf(Intake("4")))
            val live=db.exportAll()
            val request=StockExport(day,end,methods.first(),"s","Полка","По названию")
            val report=request.snapshot(db.analytics())
            val sheet=report.table(STOCK_PIECES)
            check(sheet.rows.map {it[4]}==ids.take(2) && future.single() !in report.toString())
            check(sheet.rows.all {it[2]=="4" && it[5]==null && it[6]==null && it[7]=="245.75" && it[10]=="4"})
            check(Exchange.reportNumber(sheet,7,"245.123456")=="245.123456")
            check(Exchange.reportNumber(sheet,7,"1234567890.123456")==null)
            check(Exchange.reportNumber(sheet,4,"123")==null)
            check(Exchange.checkReport(Exchange.write(report,true),report).contains(request.heading))
            for((column,value,cell) in listOf(Triple(4,ids[1],"E2"),Triple(7,"245.74","H2"))) {
                val changed=report.copy(sheets=report.sheets.map {t->
                    if(t.name!=STOCK_PIECES) t else t.copy(rows=t.rows.mapIndexed {index,row->
                        if(index!=0) row else row.mapIndexed {i,old->if(i==column) value else old}
                    })
                })
                val issue=runCatching {Exchange.checkReport(Exchange.write(changed,true),report)}.exceptionOrNull()
                check(issue is ImportIssue && "$STOCK_PIECES · $cell" in issue.detail)
            }
            check(db.exportAll()==live)
        }
    }

    @Test fun physicalStockSampleMatchesPriceUnitsAndIndependentCost()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val report=stockPiecesExample(db)
            val rows=report.table(STOCK_PIECES).rows.associateBy {it[2]}
            check(rows.keys==setOf("2.5","4"))
            check(rows.getValue("2.5")[6]!!.toBigDecimal().label()=="50")
            check(rows.getValue("4")[5]!!.toBigDecimal().label()=="80")
            Exchange.checkReport(Exchange.write(report,true),report)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun confirmedOpeningRepricingFlowsToReportAndWorkbookWithoutTransferIncome()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val j=db.journal()
            val usd=legacyWallets[1].copy(opening=10000,openingRub=830000)
            j.setup(Profile(),legacyWallets[0],usd)
            j.addWallet(Wallet("eur","Евро","EUR",0,"2026-01-01"))
            val day="2026-03-02"
            j.commit(Draft(kind=2,wallet="cash",target="eur",amount="50",received="40",fee="1",business=true,day=day))
            val review=requireNotNull(j.reviewWalletChange("cash",usd.name,false,860000))
            val method=methods.first()
            check(db.analytics().report(day,day,method).net == -8300L)
            check(j.reviewWalletChange("cash",usd.name,false,860000,review)==null)
            val after=db.analytics()
            val movements=after.book.cashLines(day..day)
            check(movements.map {it.signed().value}==listOf(-430000L,430000L,-8600L))
            check(after.report(day,day,method).net == -8600L)
            val report=statementRows(after,day,day,method)
            check(report.table("Движения").rows.map {it[2]}==listOf("-4300.00","4300.00","-86.00"))
            Exchange.checkReport(Exchange.write(report,true),report)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        } finally {db.close()}
    }

    @Test fun buyerStatementIncludesOnlyApprovedFiguresAndAnonymousReferences()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val revenueSample=customerPaymentsExample(db)
            val before=db.exportAll()
            val state=db.salesState()
            val report=state.buyerStatement("2024-02-01","2024-02-29","one","Первый клиент")
            check(report.table("Итоги").rows.drop(1).map {it[2]}==
                listOf("700.00","256.78","0.00","750.00","700.00","0.00","306.78"))
            check(report.table("Распределение платежей").rows.single().last()=="П2 · С1")
            val bytes=Exchange.write(report,true)
            Exchange.checkReport(bytes,report)
            check(runCatching {Exchange.checkReport(bytes,revenueSample)}.exceptionOrNull() is ImportIssue)
            check(runCatching {Exchange.read(bytes)}.exceptionOrNull() is ImportIssue)
            val xml=java.util.zip.ZipInputStream(bytes.inputStream()).use {zip->
                buildString {
                    while(zip.nextEntry!=null) append(zip.readBytes().decodeToString())
                }
            }
            for(token in listOf("Первый клиент","Второй клиент","Служебная заметка","sale-one","307.25",
                "456.78","Прибыль","Себестоимость","handed")+state.receipts.keys) check(token !in xml) {token}
            check(db.exportAll().sheets==before.sheets)
        }
    }

    @Test fun buyerStatementKeepsDebtAndAdvanceSeparateAcrossCutoffs()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            for(id in listOf("A","B")) db.tradeDao().saveParty(Party(id,"Одинаковое имя",customer=true))
            val sales=Sales(db)
            val payment=sales.receipt("A",SettlementInput("","2026-01-30",100000L,"card"),emptyMap())
            val first=Deal("secret-id","A","2026-02-01",service="Выезд",direct=32789L,freight=17000L,compensation=10000L)
            val next=Deal("later","A","2026-03-01",service="Монтаж")
            sales.create(first,listOf(Sold(first.id,"work","1","900","услуга")))
            sales.create(next,listOf(Sold(next.id,"work","1","400","услуга")))
            sales.assign(payment,mapOf(first.id to 60000L,next.id to 40000L))
            sales.receipt("B",SettlementInput("","2026-02-08",56789L,"card"),emptyMap())
            sales.receipt("A",SettlementInput("","2026-04-10",40000L,"card"),mapOf(first.id to 40000L))
            val data=db.salesState()
            val feb=data.buyerStatement("2026-02-01","2026-02-28","A","Одинаковое имя")
            check(feb.table("Итоги").rows.drop(1).map {it[2]}==
                listOf("0.00","1000.00","1000.00","0.00","600.00","400.00","400.00"))
            check(feb.table("На конец").rows.size==2)
            check(feb.table("Сделки периода").rows.single()[1]!!.contains(rubles(10000L)))
            check(listOf("secret-id","Монтаж","Выезд","327.89","170.00","567.89","Одинаковое имя").none {it in feb.toString()})
            val mar=data.buyerStatement("2026-03-01","2026-03-31","A","Одинаковое имя")
            check(mar.table("Итоги").rows.drop(1).map {it[2]}==
                listOf("400.00","400.00","400.00","0.00","400.00","400.00","0.00"))
            check(mar.table("Распределение платежей").rows.single()[0]=="2026-03-01")
            val other=data.buyerStatement("2026-02-01","2026-02-28","B","Одинаковое имя")
            check(other.table("Итоги").rows.last()[2]=="567.89")
            check(runCatching {Exchange.checkReport(Exchange.write(feb,true),other)}.exceptionOrNull() is ImportIssue)
        }
    }

    @Test fun buyerStatementRejectsBlankStaleOrUnknownSelection()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            customerPaymentsExample(db)
            val state=db.salesState()
            for((id,name) in listOf("" to "","one" to "","one" to "Второй клиент","missing" to "Первый клиент")) {
                check(runCatching {state.buyerStatement("2024-01-01","2024-02-29",id,name)}.exceptionOrNull() is ImportIssue)
            }
            check(runCatching {state.buyerStatement("2024-02-01","2024-01-01","one","Первый клиент")}.exceptionOrNull() is ImportIssue)
            val empty=state.buyerStatement("2023-12-01","2023-12-31","one","Первый клиент")
            check(empty.sheets.single().rows.drop(1).all {it[2]=="0.00"})
        }
    }

    @Test fun changedPaymentInvalidatesBuyerCopyAndRemainsConsistentAfterRestore()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        fun fresh()=Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build()
        fun statement(s:SalesState)=s.buyerStatement("2024-02-01","2024-02-29","one","Первый клиент")
        val (revised,snapshot)=fresh().withDatabase {db->
            customerPaymentsExample(db)
            val state=db.salesState()
            val bytes=Exchange.write(statement(state),true)
            val doc=state.receipts.keys.single {state.cash.getValue(it).revision.day=="2024-02-04"}
            Sales(db).correctReceipt(doc,1,"2024-03-01",75000L,mapOf("sale-one" to 70000L),"Изменение даты")
            val report=statement(db.salesState())
            check(runCatching {Exchange.checkReport(bytes,report)}.exceptionOrNull() is ImportIssue)
            check(report.table("Итоги").rows.takeLast(2).map {it[2]}==listOf("700.00","256.78"))
            report to Exchange.read(Exchange.write(db.exportAll()))
        }
        fresh().withDatabase {db->
            db.replace(db.inspect(snapshot))
            val after=statement(db.salesState())
            check(after.sheets==revised.sheets)
            Exchange.checkReport(Exchange.write(after,true),revised)
            check(after.size()==revised.size())
        }
    }
}
