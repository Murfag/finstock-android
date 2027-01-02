package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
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
class LedgerTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private inline fun <T> PilotDb.use(block: (PilotDb) -> T): T = try { block(this) } finally { close() }
    private fun open(name: String) = Room.databaseBuilder(context, PilotDb::class.java, name)
        .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE).build()
    private suspend fun Journal.start() = setup(Profile(), legacyWallets[0], legacyWallets[1])
    private fun exchange() = Draft(kind=2, wallet="card", target="cash", amount="8300",received="100")
    private val start = mapOf("card" to 1000000L,"cash" to 0L)

    @Test fun tagsSpanBranchesAndRespectDatesWalletAndDirection()=runBlocking {
        open("tags").use {db->
            val dao=db.journal()
            dao.start()
            for((i,group) in listOf("Питание","Одежда","Здоровье").withIndex()) {
                dao.saveCategory(Category("root$i",0,group))
                dao.saveCategory(Category("leaf$i",0,listOf("Хлеб","Обувь","Аптека")[i],"root$i"))
                dao.commit(Draft(wallet="card",kind=0,categoryId="leaf$i",amount=listOf("45","510","200")[i],
                    tags=listOf("Тест, Друг","тест","Дом; ТЕСТ")[i],day="2026-01-0"+(i+1)))
            }
            dao.commit(Draft(wallet="card",kind=0,categoryId="leaf0",amount="30",tags="тесты",day="2026-01-02"))
            dao.commit(Draft(wallet="card",kind=1,label="Доход",amount="800",tags="тест",day="2026-01-03"))
            val ledger=dao.ledger()
            val m=MoneyFilter(kind=0,tags=" тест ",wallet="card")
            check(m.select(ledger).map {it.amount}==listOf(-20000L,-51000L,-4500L))
            check(m.copy(byAmount=true,ascending=true).select(ledger).map {it.amount}==listOf(-4500L,-20000L,-51000L))
            check(m.copy(min=4500,max=20000,ascending=true).select(ledger).map {it.amount}==listOf(-4500L,-20000L))
            check(m.copy(since="2026-01-02",until="2026-01-02").select(ledger).single().amount==-51000L)
            check(m.copy(wallet="cash").select(ledger).isEmpty())
            check(m.copy(category="root2").select(ledger).single().revision.categoryId=="leaf2")
            check(totals(ledger.wallets,m.copy(kind=null).select(ledger))["RUB"]==CashSummary(80000L,75500L))
        }
    }

    @Test fun independentWalletTypesAndCrossCurrencyFee()=runBlocking {
        open("units").use {db->
            val dao=db.journal()
            dao.start()
            for((i,type) in walletTypes.withIndex())
                dao.addWallet(Wallet("w$i","Тест $type","RUB",100L+i,"2026-01-01",business=i==2,type=type))
            dao.addWallet(Wallet("eur","Евро","EUR",0,"2026-01-01"))
            dao.commit(exchange().copy(day="2026-01-02"))
            val eur=Draft(kind=2,wallet="cash",target="eur",amount="50",received="40",fee="1",day="2026-01-03")
            dao.commit(eur)
            val result=dao.ledger()
            walletTypes.indices.forEach {check(result.balances["w$it"]==100L+it)}
            check(result.balances["cash"]==4900L && result.balances["eur"]==4000L)
            check(result.valuation.state["eur"]==CurrencyState(4000L,415000L))
            check(result.valuation.costs.getValue(eur.document).fee==8300L)
            check(MoneyFilter(wallet="eur",min=4000,max=4000).select(result).single().wallet=="cash")
            check(MoneyFilter(wallet="eur",min=5000).select(result).isEmpty())
            check(totals(result.wallets,result.live)["USD"]==CashSummary(0L,100L))
            val incoming=MoneyFilter(wallet="eur").select(result)
            check(totals(result.wallets,incoming,"eur")==mapOf("EUR" to CashSummary()))
            check(totals(result.wallets,MoneyFilter(wallet="cash").select(result),"cash")==
                mapOf("USD" to CashSummary(0,100)))
        }
    }

    @Test fun upgradeV1AndCompareCleanInstall() = runBlocking {
        context.openOrCreateDatabase("old",0,null).use { sql ->
            sql.execSQL("CREATE TABLE Entry(id TEXT NOT NULL PRIMARY KEY,day TEXT NOT NULL,category TEXT NOT NULL,rub INTEGER NOT NULL,usd INTEGER NOT NULL,kind INTEGER NOT NULL)")
            sql.execSQL("INSERT INTO Entry VALUES('a','2026-01-03','Пример',-12550,0,0),('b','2026-01-04','Карта → Наличные',-830000,10000,2)")
            sql.version=1
        }
        val rows=listOf(Entry("a","2026-01-03","Пример",-12550,0,0),Entry("b","2026-01-04","Карта → Наличные",-830000,10000,2))
        val expected=open("fresh").use { db ->
            db.journal().run { start();restoreEmpty(rows);ledger().balances }
        }
        repeat(2) {
            open("old").use { db ->
                val dao=db.journal()
                check(dao.snapshot()==rows && !dao.restoreEmpty(rows))
                check(dao.ledger().balances==expected && expected==mapOf("card" to 157450L,"cash" to 10000L))
                check(dao.history("b").single().revision.source=="Обновление M00")
            }
        }
    }

    @Test fun duplicateTapStaleEditVoidAndLinks() = runBlocking {
        open("duplicates").use { db ->
            val dao=db.journal()
            dao.start()
            val draft=exchange()
            dao.saveDraft(draft)
            val replies=List(2) { async(Dispatchers.IO) { dao.commit(draft) } }.awaitAll()
            check(replies.count { it } == 1 && dao.draft()==null)
            check(runCatching { dao.commit(draft.copy(amount="8000")) }.isFailure)
            val edit=dao.history(draft.document).single().edit().copy(amount="8200")
            check(dao.commit(edit))
            check(runCatching { dao.commit(edit.copy(action="stale")) }.isFailure)
            val reverse=dao.history(draft.document).first().edit()
            check(dao.commit(reverse,true))
            check(!dao.commit(reverse,true))
            check(dao.ledger().balances==start && dao.history(draft.document).size==3)
            val a=exchange()
            val b=exchange()
            dao.commit(a)
            dao.commit(b)
            dao.link(a.document,b.document)
            val blocked=dao.history(a.document).first().edit()
            check(runCatching { dao.commit(blocked,true) }.isFailure)
            check(dao.history(a.document).size==1)
        }
    }

    @Test fun failedSecondLegAndInterruptedTransactionLeaveNoDocument() = runBlocking {
        val input=exchange()
        open("crash").use { db ->
            val dao=db.journal()
            dao.start()
            dao.saveDraft(input)
            db.openHelper.writableDatabase.execSQL("""CREATE TRIGGER reject_leg BEFORE INSERT ON Movement
                WHEN NEW.leg=1 BEGIN SELECT RAISE(ABORT,'Injected failure'); END""")
            check(runCatching { dao.commit(input) }.isFailure)
            check(dao.ledger().balances==start && dao.draft()==input)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_leg")
            val result=runCatching {
                db.withTransaction {
                    check(dao.commit(input))
                    throw CancellationException("before commit")
                }
            }
            check(result.exceptionOrNull() is CancellationException)
        }
        open("crash").use { db ->
            val dao=db.journal()
            check(dao.draft()==input && dao.ledger().balances==start)
            for (table in listOf("Document","Movement","Revision")) {
                db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use {
                    check(it.moveToFirst() && it.getInt(0)==0)
                }
            }
            check(dao.commit(input))
            check(dao.ledger().balances==mapOf("card" to 170000L,"cash" to 10000L))
        }
    }

    @Test fun sqlitePageLimitDoesNotLosePriorData() = runBlocking {
        val name = "limited"
        val draft = exchange()
        open(name).use { db ->
            val dao=db.journal()
            dao.start()
            dao.commit(exchange())
            dao.saveDraft(draft)
            val sql=db.openHelper.writableDatabase
            val pages=sql.query("PRAGMA page_count").use { it.moveToFirst();it.getInt(0) }
            sql.query("PRAGMA max_page_count=$pages").use { check(it.moveToFirst() && it.getInt(0)==pages) }
            var diskFull=false
            val result=runCatching {
                db.withTransaction {
                    check(dao.commit(draft))
                    try {
                        sql.execSQL("INSERT INTO Outbound VALUES('test',hex(zeroblob(131072)),0,0)")
                    } catch (failure: android.database.sqlite.SQLiteFullException) {
                        diskFull=true
                        throw failure
                    }
                }
            }
            check(diskFull && result.isFailure)
        }
        open(name).use { db ->
            val dao=db.journal()
            check(dao.ledger().live.size==1 && dao.draft()==draft)
            check(dao.ledger().balances==mapOf("card" to 170000L,"cash" to 10000L))
        }
    }

    @Test fun restoringAnOlderSnapshotCannotEraseNewerIncome() = runBlocking {
        open("conflict").use { db ->
            val dao=db.journal()
            dao.start()
            val old=listOf(Entry("expense","2026-12-30","Другое",-12550,0,0))
            check(dao.restoreEmpty(old))
            check(dao.ledger().balances.getValue("card")==987450L)
            val added=Draft(kind=1,wallet="card",amount="800",label="Зарплата")
            check(dao.commit(added))
            val current=dao.ledger()
            check(current.balances.getValue("card")==1067450L)
            check(runCatching { dao.restoreEmpty(old) }.exceptionOrNull() is IllegalStateException)
            check(dao.ledger()==current && dao.snapshot().size==2)
            check(dao.history(added.document).single().amount==80000L)
        }
    }

    @Test fun pinCooldownChangeAndRecovery() {
        var clock=100L
        val access=Access(context) { clock }
        val recovery=access.newRecovery()
        val ok=Access.Result.Granted
        check(access.enter("","134591",false,recovery)==ok)
        repeat(5) { check(access.enter("110000")==Access.Result.Invalid) }
        check(Access(context) { clock }.enter("134591") is Access.Result.Delay)
        clock+=30000
        check(access.enter("134591","653232")==ok)
        check(access.enter("134591")==Access.Result.Invalid)
        check(access.enter("653232")==ok)
        check(access.enter(recovery,"908172",true,access.newRecovery())==ok)
        check(access.enter(recovery,"000000",true,access.newRecovery())==Access.Result.Invalid)
        check(access.enter("908172")==ok)
    }

    @Test fun categoriesAndWalletsRetainHistory() = runBlocking {
        open("tree").use { db ->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0].copy(opening=2000000),legacyWallets[1].copy(business=true))
            val parent=Category("car",0,"Автомобиль")
            val service=Category("repair",0,"Обслуживание","car")
            val oil=Category("oil",0,"Масло","repair")
            val income=Category("pay",1,"Оплата")
            for(c in listOf(parent,service,oil,income)) dao.saveCategory(c)
            check(runCatching { dao.saveCategory(parent.copy(parent="oil")) }.isFailure)
            check(runCatching { dao.saveCategory(oil.copy(parent="pay")) }.isFailure)
            val personal=Draft(kind=0,wallet="card",categoryId="oil",amount="800",tags="Дача,Папа,дача",note="Metro")
            val raw=Draft(kind=0,wallet="card",label="Материалы",amount="6000",business=true)
            dao.commit(personal)
            dao.commit(raw)
            val ledger=dao.ledger()
            check(ledger.balances["card"]==1320000L)
            val selected=MoneyFilter(category="car",tags="дача,Папа",text="metro",business=false).select(ledger)
            check(selected.single().revision.tags=="Дача,Папа")
            check(totals(ledger.wallets,MoneyFilter(business=false).select(ledger))["RUB"]==CashSummary(0,80000))
            dao.saveCategory(oil.copy(parent="car",hidden=true,name="Замена масла"))
            check(MoneyFilter(category="repair").select(dao.ledger()).isEmpty())
            check(MoneyFilter(category="car").select(dao.ledger()).size==1)
            check(runCatching { dao.commit(Draft(wallet="card",kind=0,amount="3",categoryId="oil")) }.isFailure)
            dao.changeWallet("card","Новая карта",true)
            check(runCatching { dao.changeWallet("cash","Валюта",true) }.isFailure)
            check(runCatching { dao.commit(Draft(wallet="card",kind=0,amount="3",label="A")) }.isFailure)
            check(dao.ledger().live.size==2)
            dao.commit(selected.single().edit(),true)
            check(dao.ledger().balances["card"]==1400000L)
            dao.changeWallet("card","Карта",false)
        }
    }

    @Test fun weightedFxFeesRepricingAndUnknownBasis() = runBlocking {
        open("currency").use { db ->
            val dao=db.journal()
            dao.start()
            val buy=exchange().copy(rate="83",received="",fee="15")
            dao.commit(buy)
            val first=Draft(kind=0,wallet="cash",amount="10",label="Обед")
            dao.commit(first)
            check(dao.ledger().valuation.state["cash"]==CurrencyState(9000,747000))
            dao.commit(exchange().copy(amount="930",received="10"))
            check(dao.ledger().valuation.state["cash"]==CurrencyState(10000,840000))
            val second=Draft(kind=0,wallet="cash",amount="10",label="Такси")
            dao.commit(second)
            val ledger=dao.ledger()
            check(ledger.valuation.costs[first.document]?.rub==83000L)
            check(ledger.valuation.costs[second.document]?.rub==84000L)
            check(ledger.balances==mapOf("card" to 75500L,"cash" to 9000L))
            check(totals(ledger.wallets,ledger.live)["RUB"]==CashSummary(0,1500))
            check(runCatching { dao.snapshot() }.isFailure)
            val correction=dao.history(buy.document).first().edit().copy(amount="8200",rate="82")
            dao.commit(correction)
            check(dao.ledger().valuation.costs[first.document]?.rub==82000L)
            dao.commit(dao.history(buy.document).first().edit(),true)
            check(dao.ledger().balances["card"]==907000L)
            check(dao.ledger().valuation.costs[first.document]?.rub==null)
            val euro=Wallet("eur","Дорожные","EUR",10000,"2001-01-01")
            dao.addWallet(euro)
            check(dao.ledger().valuation.state["eur"]?.rub==null)
            val preview=requireNotNull(dao.reviewWalletChange("eur","Евро",false,1000000))
            check(dao.ledger().valuation.state["eur"]?.rub==null)
            check(dao.reviewWalletChange("eur","Евро",false,1000000,preview)==null)
            check(dao.ledger().valuation.state["eur"]?.rub==1000000L)
        }
    }

    @Test fun existingPaymentCannotBeAllocatedTwice() = runBlocking {
        open("links").use { db ->
            val dao=db.journal()
            dao.start()
            val (a,b,c)=List(3) { exchange().also { dao.commit(it) }.document }
            dao.link(a,b)
            check(runCatching { dao.link(c,b) }.isFailure)
            check(runCatching { dao.link(b,a) }.isFailure)
            check(dao.ledger().live.size==3 && dao.links(b).size==1)
        }
    }
    @Test fun warningAndGoalLinksAreRecomputed() = runBlocking {
        open("plans").use { db ->
            val dao=db.journal()
            val deposit=Wallet("safe","Сбережения","RUB",0,"2020-01-01")
            dao.setup(Profile(),legacyWallets[0].copy(opening=9000000),deposit)
            val group=Category("food",0,"Еда")
            val food=Category("market",0,"Магазин","food")
            dao.saveCategory(group);dao.saveCategory(food)
            val limit=SpendingLimit("month","Продукты","2026-03-01","2026-03-31","RUB",1500000,"food",false)
            dao.saveLimit(limit)
            val a=Draft(kind=0,wallet="card",categoryId="market",day="2026-03-03",amount="14000")
            val b=Draft(kind=0,wallet="card",categoryId="market",day="2026-03-04",amount="1800")
            check(limitWarnings(a,dao.ledger()).isEmpty())
            dao.commit(a)
            check(limitWarnings(b,dao.ledger()).single().endsWith("800,00 RUB"))
            dao.commit(b)
            check(limit.spent(dao.ledger())==1580000L && limit.items(dao.ledger()).size==2)
            dao.commit(dao.history(b.document).first().edit().copy(day="2026-04-04"))
            check(limit.spent(dao.ledger())==1400000L)
            val goal=Goal("g","Запас","2026-03","RUB",4000000)
            dao.saveGoal(goal)
            dao.contribute("manual","g","2026-03-10",2000000,null)
            val move=Draft(kind=2,wallet="card",target="safe",day="2026-03-23",amount="15000")
            dao.commit(move)
            val before=dao.ledger().balances
            dao.contribute("linked","g","",0,move.document)
            check(runCatching { dao.contribute("dup","g","",0,move.document) }.isFailure)
            suspend fun left()=dao.ledger().let { book->goal.amount-book.plans.progress(goal,book).sumOf { it.second } }
            check(left()==500000L && dao.ledger().balances==before)
            dao.commit(dao.history(move.document).first().edit().copy(amount="23000"))
            check(left()==-300000L)
            val changed=dao.ledger().balances
            dao.removeContribution("linked")
            check(dao.ledger().balances==changed && left()==2000000L)
        }
    }
    @Test fun editRateRangeKeepsHistoryAndCannotChangeConfirmedPeriods()=runBlocking {
        open("rates").use {db->
            val dao=db.journal()
            val deposit=Wallet("safe","Сбережения","RUB",3650000,"2026-01-30")
            dao.setup(Profile(),legacyWallets[0],deposit)
            val base=Contract("safe",1,SAVINGS,"card","2026-01-30","2026-02-02",
                terms="30.01.2026 31.01.2026 10\n01.02.2026 02.02.2026 20",calendar=365)
            dao.saveContract(base)
            val edit=RateEdit("2026-01-31","2026-02-01","15","Уточнение договора")
            val quote=base.quoteRate(dao.ledger(),edit)
            check(quote.before.map {it.expected}==listOf(2000L,4000L))
            check(quote.after.map {it.expected}==listOf(2500L,3500L))
            check(quote.next.rates().map {it.percent}==listOf("10","15","20"))
            check(runCatching {dao.applyRate(quote.copy(next=quote.next.copy(daily=true)))}.isFailure)
            check(dao.ledger().contracts==listOf(base))
            dao.applyRate(quote)
            check(runCatching {dao.applyRate(quote)}.isFailure)
            check(dao.ledger().contracts==listOf(quote.next,base) && dao.ledger().live.isEmpty())
            dao.settle("safe",2,"2026-01-31","2026-01-31",2500L,0,"")
            check(runCatching {quote.next.quoteRate(dao.ledger(),edit)}.isFailure)
            val future=quote.next.quoteRate(dao.ledger(),edit.copy(start="2026-02-01",percent="25"))
            check(future.after.map {it.expected}==listOf(2500L,4500L))
            dao.applyRate(future)
            check(dao.ledger().live.single().amount==2500L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun cancelledAndFutureCreditsDoNotLockInterestForecast()=runBlocking {
        open("reforecast").use {db->
            val dao=db.journal()
            val start="2026-01-30"
            val end="2026-01-31"
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Вклад","RUB",3650000,start))
            val c=Contract("s",1,DEPOSIT,"card",start,end,
                terms="30.01.2026 31.01.2026 10",calendar=365,capitalise=true)
            dao.saveContract(c)
            dao.settle("s",1,end,end,2000,0,"")
            // A transfer is recorded later but effective on the first day.
            dao.commit(Draft(kind=2,wallet="card",target="s",day=start,amount="3650"))
            val active=dao.ledger()
            val closed=c.projection(active).single()
            check(closed.expected==2000L && closed.actual==2000L && closed.recalculated==2200L)
            check(c.depositView(active,start)==DepositView(1100,0,2200,4015000,4017200))
            check(c.depositView(active,end).atEnd==4017000L)
            dao.commit(requireNotNull(active.payment("s",end)).edit(),true)
            val cancelled=dao.ledger()
            check(cancelled.settlements.single().forecast==2000L && cancelled.payment("s",end)==null)
            check(c.projection(cancelled).single()==ModelPeriod(end,2200L,null,null))
            val quote=c.quoteRate(cancelled,RateEdit(start,end,"20","Исправление ставки"))
            check(quote.after.single().expected==4400L)
            dao.applyRate(quote)
            check(runCatching {dao.settle("s",2,end,end,2000,0,"")}.isFailure)
            dao.settle("s",2,end,end,4400,0,"")
            val result=dao.ledger()
            check(result.settlements.single().forecast==4400L && result.balances["s"]==4019400L)
            check(result.live.size==2 && quote.next.projection(result).single().actual==4400L)
        }
    }

    @Test fun depositForecastIsNotIncomeAndSettlementIsUnique() = runBlocking {
        open("bank").use { db ->
            val dao=db.journal()
            val deposit=Wallet("safe","Депозит","RUB",3650000,"2026-01-30")
            dao.setup(Profile(),legacyWallets[0],deposit)
            val terms=Contract("safe",1,DEPOSIT,"card","2026-01-30","2026-02-02",
                terms="30.01.2026 31.01.2026 10\n01.02.2026 02.02.2026 20",calendar=365,capitalise=true)
            dao.saveContract(terms)
            check(terms.projection(dao.ledger()).map { it.expected }==listOf(2000L,4002L))
            check(dao.ledger().live.isEmpty())
            suspend fun pay()=dao.settle("safe",1,"2026-01-31","2026-01-31",1980,0,"Сверено")
            pay()
            check(runCatching { pay() }.isFailure)
            val ledger=dao.ledger()
            check(ledger.balances["safe"]==3651980L && ledger.live.size==1)
            check(terms.projection(ledger).first().actual==1980L)
            check(terms.projection(ledger).last().expected==4002L)
            check(runCatching { dao.saveContract(terms.copy(version=2,terms=terms.terms+"\n01.02.2026 02.02.2026 30")) }.isFailure)
            dao.saveContract(terms.copy(version=2,comment="Проверено"))
            check(dao.ledger().contracts.size==2)
        }
    }

    @Test fun splitInstalmentSeparatesChargesAndPreservesGapAfterLatePaymentAndRestore()=runBlocking {
        open("loan-parts").use {db->
            val dao=db.journal()
            val date="2024-02-29"
            val later="2024-03-02"
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-03-31",
                "29.02.2024 1500 50\n31.03.2024 500 10")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-200000,c.start,type=LOAN),
                Wallet("bank","Банк","RUB",250000,c.start))
            dao.saveContract(c)
            suspend fun state()=c.loanSchedule(dao.ledger()).first()
            suspend fun post(row:InstallmentReview,day:String,amount:Long,fee:Long,note:String) {
                dao.settle(c.wallet,c.version,row.key(amount),day,amount,fee,note,reviewedLoan=row)
            }
            val empty=state()
            check(empty.key(60000)==date+"/1" && empty.key(150000)==date)
            check(runCatching {post(empty,date,60000,5000,"")}.isFailure)
            check(runCatching {post(empty,date,150001,5000,"Лишнее")}.isFailure)
            post(empty,date,60000,2000,"Часть")
            check(runCatching {post(empty,date,60000,2000,"Повтор")}.isFailure)
            val half=state()
            check(half.principalLeft==90000L && half.chargeSuggestion==3000L && half.deadlineGap==90000L)
            check(half.key(90000)==date+"/2")
            check(dao.ledger().balances["loan"]== -140000L)
            check(runCatching {post(half,later,90001,3000,"Лишнее")}.isFailure)
            post(half,later,90000,3000,"Доплата")
            val full=state()
            check(full.principalLeft==0L && full.chargeSuggestion==0L && full.deadlineGap==90000L)
            check(full.payments.size==2 && full.charges==5000L.toBigInteger())
            check(dao.ledger().balances==mapOf("loan" to -50000L,"bank" to 95000L))
            check(totals(dao.wallets(),dao.ledger().live)["RUB"]==CashSummary(0,5000))
            check(c.loanSchedule(dao.ledger()).last().principalLeft==50000L)
            check(runCatching {post(full,later,1L,0L,"Третий")}.isFailure)
            val copy=Exchange.read(Exchange.write(db.exportAll()))
            check(db.inspect(copy).same)
            open("loan-recovered").use {other->
                other.replace(other.inspect(copy))
                val restored=other.journal().ledger()
                val line=c.loanSchedule(restored).first()
                check(line.principalLeft==0L && line.deadlineGap==90000L && line.payments.size==2)
                check(restored.balances==dao.ledger().balances)
            }
            for(bad in listOf(date,date+"/01",date+"/3",date+"/0")) {
                val damaged=copy.copy(sheets=copy.sheets.map {t->
                    if(t.name!="Settlement") t else t.copy(rows=t.rows.map {row->
                        val pos=t.columns.indexOf("period")
                        if(row[pos]!=date+"/1") row else row.toMutableList().apply {set(pos,bad)}
                    })
                })
                check(runCatching {db.inspect(damaged)}.exceptionOrNull() is ImportIssue)
            }
            check(db.inspect(copy).same)
            check(dao.commit(full.payments.first().edit(),true))
            val left=state()
            check(left.principalLeft==60000L && left.deadlineGap==150000L && left.chargeSuggestion==2000L)
            check(left.key(60000)==date+"/3")
            post(left,later,60000,2000,"Взамен отменённого")
            check(state().principalLeft==0L && state().payments.size==2)
            dao.saveContract(c.copy(version=2,comment="Новые условия"))
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun bankLoanCalendarKeepsCurrenciesAndUnknownTermsSeparateAndUsesLatestVersion() {
        val start="2024-01-01"
        val before="2024-02-01"
        val rub=Wallet("r","Первый","RUB",-10000,start,type=LOAN)
        val usd=Wallet("u","Второй","USD",-5000,start,type=LOAN)
        val extra=Wallet("other","Без графика","RUB",0,start,type=LOAN)
        val old=Contract("r",1,LOAN,"source",start,"2024-05-31","31.05.2024 100 10")
        val current=old.copy(version=2,terms="01.02.2024 60 4\n31.05.2024 40 2")
        val second=old.copy(wallet="u",other="dollars",terms="31.01.2024 50 2")
        val empty=old.copy(wallet="other",terms="")
        val wallets=listOf(rub,usd,extra,rub.copy(id="archived",archived=true),rub.copy(id="later"),
            Wallet("source","Банк","RUB",0,start),Wallet("dollars","Наличные","USD",0,start))
        val history=listOf(current,second,empty,old,old.copy(wallet="archived"),
            old.copy(wallet="later",start="2024-04-01"))
        val book=Ledger(wallets,emptyList(),null,contracts=history)
        val rows=book.bankLoans(before)
        check(rows.map {it.wallet.currency}==listOf("USD","RUB","RUB"))
        check(rows.map {it.contract}==listOf(second,current,empty))
        check(rows[0].cutoff!!.overdue==5000L.toBigInteger())
        check(rows[1].cutoff!!.dueToday==6000L.toBigInteger() && rows.last().cutoff==null)
        check(rows[1].cutoff!!.plannedInterest==600L.toBigInteger())
        check(rows[1].cutoff!!.rows==current.loanCutoff(book,before).rows)
        val schedule=book.loanTables(before).single()
        check(schedule.name==BANK_SCHEDULE && schedule.rows.size==4)
        val unknown=schedule.rows.last()
        check(unknown[2]==null && unknown[1]=="Нужны данные договора" && loanPrintLabel(BANK_SCHEDULE,unknown).contains("Без графика"))
        check(book.bankLoans("2023-12-31").isEmpty())
    }

    @Test fun bankLoanCalendarReconcilesLatePaymentExcessAndCancellationWithoutOffsettingNextDate()=runBlocking {
        open("calendar-revision").use {db->
            val dao=db.journal()
            val due="2024-02-29"
            val paid="2024-03-01"
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-03-31",
                "29.02.2024 1500 50\n31.03.2024 500 10")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-200000,c.start,type=LOAN),
                Wallet("bank","Банк","RUB",250000,c.start))
            dao.saveContract(c)
            dao.settle("loan",1,due,paid,150000,5000,"")
            val change=c.copy(version=2,terms="29.02.2024 1400 40\n31.03.2024 500 10")
            dao.saveContract(change)
            val book=dao.ledger()
            val earlier=requireNotNull(book.bankLoans(due).single().cutoff)
            check(earlier.dueToday==140000L.toBigInteger() && earlier.earliestOpen?.plan?.date==due)
            val now=requireNotNull(book.bankLoans(paid).single().cutoff)
            check(now.excess==10000L.toBigInteger() && now.outstanding==50000L.toBigInteger())
            check(now.earliestOpen?.plan?.date==c.end && now.missed.single().completed==paid)
            val line=book.loanTables(paid).first().rows.first()
            check(line[7]=="40.00" && line[9]=="50.00" && line[10]=="1400.00")
            check(line[11]==paid && line[12]=="100.00" && line[13]=="2")
            check(dao.commit(now.rows.first().payments.single().edit(),true))
            val after=dao.ledger()
            check(after.loanTables(paid).single().rows.first()[2]=="1400.00")
            check(after.bankLoans(paid).single().cutoff!!.fees.signum()==0)
        }
    }

    @Test fun unlinkedLoanCreditTracksCorrectionLinkRemovalAndCancellationWithoutReposting()=runBlocking {
        open("loan-unlinked").use {db->
            val dao=db.journal()
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-02-29","29.02.2024 1500 50")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-150000,c.start,type=LOAN),
                Wallet("bank","Карта","RUB",250000,c.start))
            dao.saveContract(c)
            val tx=Draft(kind=2,wallet="bank",target="loan",day=c.start,amount="600",fee="20")
            check(dao.commit(tx))
            suspend fun report(day:String)=c.loanCutoff(dao.ledger(),day)
            check(report(c.start).unlinked.single().credit==60000L)
            val paid="2024-03-01"
            check(dao.commit(dao.history(tx.document).first().edit().copy(day=paid,amount="590",received="590",fee="12")))
            check(report(c.end).unlinked.isEmpty())
            val before=report(paid)
            check(before.unlinked.single().entry.fee==1200L && before.overdue.toLong()==150000L)
            val balances=dao.ledger().balances
            dao.matchLoanTransfer(dao.loanTransfers(c,c.end).single(),"Сверено")
            val linked=report(paid)
            check(linked.unlinked.isEmpty() && linked.paid.toLong()==59000L && linked.overdue.toLong()==91000L)
            check(linked.missed.single().gapAtDue==150000L && linked.fees.toLong()==1200L)
            dao.matchLoanTransfer(dao.loanTransfers(c,c.end).single())
            check(report(paid).unlinked==before.unlinked && dao.ledger().balances==balances)
            check(dao.commit(dao.history(tx.document).first().edit(),cancel=true))
            check(report(paid).unlinked.isEmpty() && report(paid).outstanding.toLong()==150000L)
        }
    }

    @Test fun unlinkedLoanReportsRespectStartCurrencyAndMissingTermsAcrossAccounts() {
        val start="2025-01-01"
        val cutoff="2025-02-01"
        val source=Wallet("source","Источник","RUB",500000,start,archived=true)
        val usd=Wallet("usd","Валютный","USD",-30000,start,type=LOAN)
        val rub=Wallet("rub","Рублёвый","RUB",-200000,start,type=LOAN)
        val bank=Wallet("bank","Банк","USD",0,start)
        val c=Contract("usd",1,LOAN,"bank","2025-01-15","2025-03-31","31.03.2025 300 10")
        val blank=c.copy(wallet="rub",other="source",terms="")
        fun transfer(id:String,date:String,target:String,credit:Long)=Posted(
            Revision(id,id,1,date,2,"",false,false,"Вручную",0L),source.id,-8300L,target,credit,25L)
        val rows=listOf(transfer("early",start,"usd",100L),transfer("ok",c.start,"usd",100L),
            transfer("other",cutoff,"rub",8300L),transfer("late","2025-02-02","usd",100L))
        val book=Ledger(listOf(source,usd,rub,bank),rows,null,contracts=listOf(blank,c))
        val loans=book.bankLoans(cutoff).associateBy {it.wallet.id}
        val dollar=loans.getValue("usd")
        check(dollar.unlinked==c.loanCutoff(book,cutoff).unlinked)
        check(dollar.unlinked.single().credit==100L && dollar.unlinked.single().source==source)
        check(loans.getValue("rub").cutoff==null && loans.getValue("rub").unlinked.single().credit==8300L)
        val outside=book.loanTables(cutoff).single {it.name==BANK_UNLINKED}
        check(outside.rows.map {it[8]}==listOf("ok","other"))
        check(outside.rows.first().slice(2..7)==listOf("1.00","USD","Валютный","Источник","0.25","RUB"))
        check(book.bankLoans(start).isEmpty())
    }

    @Test fun loanCutoffCountsOnlyLinkedPrincipalAndSkipsPrepaidNextDate()=runBlocking {
        open("loan-prepaid").use {db->
            val dao=db.journal()
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-03-31",
                "29.02.2024 1500 50\n31.03.2024 500 10")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-200000,c.start,type=LOAN),
                Wallet("bank","Банк","RUB",250000,c.start))
            dao.saveContract(c)
            val due="2024-02-29"
            check(dao.commit(Draft(kind=2,wallet="bank",target="loan",day=c.start,amount="1500",fee="50")))
            val before=dao.ledger()
            check(c.loanCutoff(before,c.start).paid.signum()==0)
            dao.matchLoanTransfer(dao.loanTransfers(c,due).single())
            val after=dao.ledger()
            val report=c.loanCutoff(after,c.start)
            check(before.balances==after.balances)
            check(report.paid==150000L.toBigInteger() && report.fees==5000L.toBigInteger())
            check(report.upcoming==50000L.toBigInteger() && report.next?.plan?.date==c.end)
            check(report.rows.first().completed==c.start && report.rows.first().gapAtDue==null)
            check(c.loanCutoff(after,due).missed.isEmpty())
            dao.matchLoanTransfer(dao.loanTransfers(c,due).single())
            check(c.loanCutoff(dao.ledger(),c.start).rows==c.loanCutoff(before,c.start).rows)
        }
    }

    @Test fun loanCutoffDistinguishesDueDayArrearsLateCompletionAndCancelledMoney()=runBlocking {
        open("loan-cutoff").use {db->
            val dao=db.journal()
            val due="2024-02-29"
            val later="2024-03-02"
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-03-31",
                "29.02.2024 1500 50\n31.03.2024 500 10")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-200000,c.start,type=LOAN),
                Wallet("bank","Банк","RUB",250000,c.start))
            dao.saveContract(c)
            suspend fun part(day:String,amount:Long,charge:Long) {
                val state=c.loanSchedule(dao.ledger()).first()
                dao.settle(c.wallet,1,state.key(amount),day,amount,charge,"Часть",reviewedLoan=state)
            }
            part(later,90000,3000)
            part(due,40000,1000)
            part(due,20000,1000)
            val book=dao.ledger()
            check(runCatching {c.loanCutoff(book,"2024-01-31")}.isFailure)
            val early=c.loanCutoff(book,"2024-02-28")
            check(early.later==3 && early.paid.signum()==0 && early.missed.isEmpty())
            check(early.rows.all {it.gapAtDue==null && it.completed==null})
            val today=c.loanCutoff(book,due)
            check(today.dueToday==90000L.toBigInteger() && today.overdue.signum()==0)
            check(today.upcoming==50000L.toBigInteger() && today.next?.plan?.date==c.end)
            check(today.paid==60000L.toBigInteger() && today.fees==2000L.toBigInteger())
            check(today.later==1 && today.missed.single().gapAtDue==90000L)
            val overdue=c.loanCutoff(book,"2024-03-01")
            check(overdue.overdue==90000L.toBigInteger() && overdue.dueToday.signum()==0)
            check(overdue.outstanding==140000L.toBigInteger())
            val closed=c.loanCutoff(book,later)
            check(closed.missed.single().completed==later && closed.missed.single().gapAtDue==90000L)
            check(closed.later==0 && closed.fees==5000L.toBigInteger() && closed.overdue.signum()==0)
            check(closed.outstanding==50000L.toBigInteger())
            val change=c.copy(version=2,terms="29.02.2024 1300 50\n31.03.2024 500 10")
            dao.saveContract(change)
            val revised=change.loanCutoff(dao.ledger(),later)
            check(revised.excess==20000L.toBigInteger() && revised.outstanding==50000L.toBigInteger())
            check(dao.commit(closed.rows.first().payments.last().edit(),true))
            val cancelled=change.loanCutoff(dao.ledger(),later)
            check(cancelled.missed.single().completed==null && cancelled.later==0)
            check(cancelled.overdue==70000L.toBigInteger() && cancelled.outstanding==120000L.toBigInteger())
            val code=JournalBackup.recoveryCode()
            val file=FullBackup.open(FullBackup.seal(db.exportAll(),code),code)
            open("loan-cutoff-copy").use {copy->
                copy.replace(copy.inspect(file))
                val restored=change.loanCutoff(copy.journal().ledger(),later)
                fun normalized(report:LoanCutoff)=report.rows.map {line->
                    line.copy(payments=line.payments.map {it.copy(creation=0)})
                }
                check(normalized(restored)==normalized(cancelled))
            }
        }
    }

    @Test fun restoreCannotHideLiveLoanPaymentByDroppingItsDueDate()=runBlocking {
        open("loan-current").use {db->
            val dao=db.journal()
            val due="2024-02-29"
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-03-31",
                "29.02.2024 1500 50\n31.03.2024 500 10")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-200000,c.start,type=LOAN),
                Wallet("bank","Банк","RUB",250000,c.start))
            dao.saveContract(c)
            dao.settle(c.wallet,1,due,due,150000,5000,"")
            val changed=c.copy(version=2,terms="31.03.2024 500 10")
            check(runCatching {dao.saveContract(changed)}.isFailure)
            dao.saveContract(c.copy(version=2,comment="Вторая версия"))
            val file=Exchange.read(Exchange.write(db.exportAll()))
            val bad=file.copy(sheets=file.sheets.map {t->
                if(t.name!="Contract") t else t.copy(rows=t.rows.map {row->
                    if(row[t.columns.indexOf("version")]!="2") row else
                        row.toMutableList().apply {set(t.columns.indexOf("terms"),changed.terms)}
                })
            })
            check(bad!=file)
            open("loan-current-check").use {target->
                val original=target.exportAll()
                val issue=runCatching {target.inspect(bad)}.exceptionOrNull()
                check(issue is ImportIssue && "Settlement" in issue.detail && "29.02.2024" in issue.detail)
                check(target.exportAll().sheets==original.sheets)
                target.replace(target.inspect(file))
                check(c.loanCutoff(target.journal().ledger(),due).dueToday.signum()==0)
            }
            val payment=c.loanSchedule(dao.ledger()).first().payments.single()
            check(dao.commit(payment.edit(),true))
            dao.saveContract(changed.copy(version=3))
            val released=Exchange.read(Exchange.write(db.exportAll()))
            check(db.inspect(released).same)
        }
    }

    @Test fun loanJournalEditShowsDeadlineAndRejectsStalePaymentOrContract()=runBlocking {
        open("loan-edit-review").use {db->
            val dao=db.journal()
            val due="2024-02-29"
            val c=Contract("loan",1,LOAN,"bank","2024-02-01",due,"29.02.2024 1500 50")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-150000,c.start,type=LOAN),
                Wallet("bank","Банк","RUB",250000,c.start))
            dao.saveContract(c)
            val transfer=Draft(kind=2,wallet="bank",target="loan",day=due,amount="600",fee="20")
            dao.commit(transfer)
            val id=transfer.document
            suspend fun review()=requireNotNull(dao.ledger().paymentReview(id)) as LoanPaymentReview
            check(dao.ledger().paymentReview(id)==null)
            dao.matchLoanTransfer(dao.loanTransfers(c,due).single(),"Платёж")
            val original=review()
            val change=original.original.edit().copy(day="2024-03-02",amount="400+100",fee="10",note="Уточнение")
            check(runCatching {original.impact(change.copy(note=""),false)}.exceptionOrNull() is MissingPaymentReason)
            check(runCatching {original.impact(change.copy(day="2024-01-31"),false)}.exceptionOrNull() is BeforeAgreement)
            val lines=original.impact(change,false)
            check(lines[1].endsWith("900,00 → 1000,00 RUB"))
            check(lines[2].endsWith("900,00 → 1500,00 RUB"))
            check(lines[3].endsWith("20,00 → 10,00 RUB"))
            dao.settle("loan",1,original.row.key(90000),due,90000,3000,"Доплата",reviewedLoan=original.row)
            val full=dao.ledger()
            check(runCatching {dao.commitTransferChange(change,false,original)}.isFailure)
            check(runCatching {dao.commitTransferChange(change,false,null)}.isFailure)
            check(dao.ledger()==full)
            val fresh=review()
            val preview=fresh.impact(change,false)
            check(preview[1].endsWith("0,00 → 100,00 RUB"))
            check(preview[2].endsWith("0,00 → 600,00 RUB"))
            check(fresh.impact(change.copy(amount="700"),false).any {it.startsWith("Сверх графика · 100,00 RUB")})
            check(dao.commitTransferChange(change,false,fresh))
            val adjusted=review()
            check(adjusted.row.principalLeft==10000L && adjusted.row.deadlineGap==60000L)
            val onTime=c.loanCutoff(dao.ledger(),due)
            check(onTime.later==1 && onTime.dueToday==60000L.toBigInteger())
            check(c.loanCutoff(dao.ledger(),change.day).overdue==10000L.toBigInteger())
            check(adjusted.row.charges.toLong()==4000L)
            val cancel=adjusted.original.edit()
            val removal=adjusted.impact(cancel,true)
            check(removal[1].endsWith("100,00 → 600,00 RUB"))
            check(removal[2].endsWith("600,00 → 600,00 RUB"))
            check(removal[3].endsWith("40,00 → 30,00 RUB"))
            dao.saveContract(c.copy(version=2,terms="29.02.2024 1600 50"))
            val before=dao.ledger()
            check(runCatching {dao.commitTransferChange(cancel,true,adjusted)}.isFailure)
            check(dao.ledger()==before)
            val latest=review()
            check(latest.impact(cancel,true)[1].endsWith("200,00 → 700,00 RUB"))
            check(dao.commitTransferChange(cancel,true,latest))
            check(dao.ledger().paymentReview(id)==null)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun removingLoanMatchInvalidatesJournalConfirmationWithoutEditingMoney()=runBlocking {
        open("loan-confirmation").use {db->
            val dao=db.journal()
            val c=Contract("loan",1,LOAN,"bank","2026-01-01","2026-01-31","31.01.2026 100 8")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-10000,c.start),
                Wallet("bank","Банк","RUB",50000,c.start))
            dao.saveContract(c)
            val draft=Draft(kind=2,wallet="bank",target="loan",day=c.end,amount="100",fee="8")
            dao.commit(draft)
            val original=dao.ledger()
            val edit=original.live.single().edit().copy(amount="90",note="Правка")
            dao.matchLoanTransfer(dao.loanTransfers(c,c.end).single())
            val linked=dao.ledger()
            check(runCatching {dao.commitTransferChange(edit,false,null)}.isFailure)
            val checked=requireNotNull(linked.paymentReview(draft.document))
            dao.matchLoanTransfer(dao.loanTransfers(c,c.end).single())
            check(runCatching {dao.commitTransferChange(edit,false,checked)}.isFailure)
            check(dao.ledger()==original)
            check(dao.commitTransferChange(edit,false,null))
            check(dao.ledger().balances.getValue("loan")== -1000L)
        }
    }

    @Test fun matchLoanJournalTransferPreservesBalancesDeadlineAndPortableSchedule()=runBlocking {
        open("loan-attach").use {db->
            val dao=db.journal()
            val due="2024-02-29"
            val late="2024-03-02"
            val c=Contract("loan",1,LOAN,"bank","2024-02-01","2024-03-31",
                "29.02.2024 1500 50\n31.03.2024 500 10")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-200000,c.start,type=LOAN),
                Wallet("bank","Банк","RUB",250000,c.start))
            dao.saveContract(c)
            suspend fun state()=c.loanSchedule(dao.ledger()).first()
            val debit=Draft(kind=2,wallet="bank",target="loan",day=due,amount="600",fee="20")
            check(dao.commit(debit))
            val money=dao.ledger()
            val choice=dao.loanTransfers(c,due).single()
            check(choice.fits && choice.needsReason && choice.linked==null)
            check(choice.preview().principalLeft==90000L && choice.preview().deadlineGap==90000L)
            check(runCatching {dao.matchLoanTransfer(choice)}.isFailure)
            check(dao.ledger()==money)
            dao.matchLoanTransfer(choice,"Часть по выписке")
            check(dao.ledger().balances==money.balances && dao.ledger().rows==money.rows)
            check(dao.loanTransfers(c,c.end).isEmpty())
            check(runCatching {dao.matchLoanTransfer(choice,"Ещё раз")}.isFailure)
            val stale=dao.loanTransfers(c,due).single()
            val row=state()
            dao.settle("loan",1,row.key(90000),late,90000,3000,"Доплата",reviewedLoan=row)
            val closed=dao.ledger()
            check(state().principalLeft==0L && state().deadlineGap==90000L)
            check(closed.balances==mapOf("loan" to -50000L,"bank" to 95000L))
            check(runCatching {dao.matchLoanTransfer(stale)}.isFailure)
            check(dao.ledger()==closed)
            val detach=dao.loanTransfers(c,due).single()
            check(detach.linked!=null && detach.preview().principalLeft==60000L)
            dao.matchLoanTransfer(detach)
            val unlinked=dao.ledger()
            check(unlinked.balances==closed.balances && unlinked.rows==closed.rows)
            check(unlinked.settlements.single().period==due+"/1")
            check(state().principalLeft==60000L && state().deadlineGap==150000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            dao.matchLoanTransfer(dao.loanTransfers(c,due).single(),"По первой строке")
            val snapshot=Exchange.read(Exchange.write(db.exportAll()))
            val expected=state()
            check(expected.usedSlots==2 && expected.payments.size==2)
            check(expected.principalLeft==0L && expected.deadlineGap==90000L && expected.charges.toLong()==5000L)
            open("loan-attach-copy").use {copy->
                copy.replace(copy.inspect(snapshot))
                val restored=copy.journal().ledger()
                check(restored.balances==closed.balances)
                val line=c.loanSchedule(restored).first()
                check(line.principalLeft==0L && line.deadlineGap==90000L && line.usedSlots==2)
                check(copy.journal().loanTransfers(c,due).single().linked?.period==due+"/2")
            }
        }
    }

    @Test fun loanDuplicateReviewAndMatchFailWhenJournalOrContractChanges()=runBlocking {
        open("loan-review").use {db->
            val dao=db.journal()
            val c=Contract("loan",1,LOAN,"bank","2026-01-01","2026-01-31","31.01.2026 100 8")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-10000,c.start),
                Wallet("bank","Банк","RUB",50000,c.start))
            dao.saveContract(c)
            val original=Draft(kind=2,wallet="bank",target="loan",day=c.end,amount="100",fee="8")
            dao.commit(original)
            val before=dao.ledger()
            val row=c.loanSchedule(before).single()
            val candidate=dao.loanTransfers(c,c.end).single()
            check(!candidate.needsReason && candidate.preview().principalLeft==0L)
            val seen=before.similarCardCredits(c,c.end,10000)
            check(seen.single().link==null)
            check(runCatching {
                dao.settle(c.wallet,1,c.end,c.end,10000,800,"",reviewedLoan=row)
            }.exceptionOrNull() is CardCreditsChanged)
            check(dao.ledger()==before)
            dao.commit(candidate.entry.edit().copy(fee="7",note="Уточнение"))
            val edited=dao.ledger()
            check(runCatching {dao.matchLoanTransfer(candidate)}.isFailure)
            check(runCatching {
                dao.settle(c.wallet,1,c.end,c.end,10000,800,"",reviewedCredits=seen,reviewedLoan=row)
            }.exceptionOrNull() is CardCreditsChanged)
            check(dao.ledger()==edited)
            val stale=dao.loanTransfers(c,c.end).single()
            val revised=c.copy(version=2,comment="Новая редакция")
            dao.saveContract(revised)
            check(runCatching {dao.matchLoanTransfer(stale,"Уточнение")}.isFailure)
            val fresh=dao.loanTransfers(revised,c.end).single()
            check(fresh.needsReason)
            dao.matchLoanTransfer(fresh,"Уточнение")
            val live=dao.ledger()
            check(live.settlements.single().actual==800L)
            check(revised.loanSchedule(live).single().charges.toLong()==700L)
            check(live.balances==edited.balances && db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            dao.commit(fresh.entry.edit(),true)
            check(dao.loanTransfers(revised,c.end).isEmpty())
            check(revised.loanSchedule(dao.ledger()).single().principalLeft==10000L)
        }
    }

    @Test fun detachingTransferPreservesCancelledSlotsAndFullPaymentKey()=runBlocking {
        open("loan-detach").use {db->
            val dao=db.journal()
            val c=Contract("loan",1,LOAN,"bank","2026-01-01","2026-01-31","31.01.2026 100 8")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-10000,c.start),
                Wallet("bank","Банк","RUB",50000,c.start))
            dao.saveContract(c)
            suspend fun row()=c.loanSchedule(dao.ledger()).single()
            fun transfer(value:String)=Draft(kind=2,wallet="bank",target="loan",day=c.end,amount=value)
            dao.commit(transfer("30"))
            dao.matchLoanTransfer(dao.loanTransfers(c,c.end).single(),"Часть")
            dao.commit(transfer("100"))
            val over=dao.loanTransfers(c,c.end).single {it.linked==null}
            check(!over.fits && runCatching {dao.matchLoanTransfer(over,"Сверх")}.isFailure)
            dao.commit(over.entry.edit().copy(amount="70",received="70",note="Уточнение"))
            dao.matchLoanTransfer(dao.loanTransfers(c,c.end).single {it.linked==null},"По выписке")
            val paid=dao.loanTransfers(c,c.end).single {it.amount==7000L}
            dao.commit(paid.entry.edit(),true)
            val left=row()
            dao.settle(c.wallet,1,left.key(7000),c.end,7000,800,"Доплата",reviewedLoan=left)
            val before=dao.ledger()
            dao.matchLoanTransfer(dao.loanTransfers(c,c.end).single())
            val after=dao.ledger()
            check(after.balances==before.balances && after.rows==before.rows)
            check(after.settlements.map {it.period}.toSet()==setOf(c.end,c.end+"/2"))
            check(row().usedSlots==2 && row().principalLeft==3000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun correctingLegacyLoanPaymentReopensRowAndRejectsStaleTopUp()=runBlocking {
        open("loan-reprice").use {db->
            val dao=db.journal()
            val c=Contract("loan",1,LOAN,"bank","2026-01-01","2026-01-31","31.01.2026 100 8")
            dao.setup(Profile(),Wallet("loan","Кредит","RUB",-10000,c.start),
                Wallet("bank","Банк","RUB",50000,c.start))
            dao.saveContract(c)
            dao.settle(c.wallet,1,c.end,c.end,10000,800,"")
            suspend fun state()=c.loanSchedule(dao.ledger()).single()
            suspend fun change(value:String) {
                val p=state().payments.single()
                check(dao.commit(p.edit().copy(amount=value,received=value,note="Сверка")))
            }
            check(state().principalLeft==0L)
            change("60")
            val first=state()
            check(first.principalLeft==4000L && first.chargeSuggestion==0L)
            change("50")
            val old=db.exportAll()
            check(runCatching {
                dao.settle(c.wallet,1,first.key(4000),c.end,4000,0,"Доплата",reviewedLoan=first)
            }.isFailure)
            check(db.exportAll()==old)
            val fresh=state()
            val similar=dao.ledger().similarCardCredits(c,c.end,5000)
            check(similar.single().link!=null)
            check(runCatching {
                dao.settle(c.wallet,1,fresh.key(5000),c.end,5000,0,"Доплата",reviewedLoan=fresh)
            }.exceptionOrNull() is CardCreditsChanged)
            dao.settle(c.wallet,1,fresh.key(5000),c.end,5000,0,"Доплата",reviewedCredits=similar,reviewedLoan=fresh)
            check(state().principalLeft==0L && state().deadlineGap==0L)
            check(dao.ledger().balances["loan"]==0L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun cardToCardAndLoanOnlyChargeInterest() = runBlocking {
        open("credit").use { db ->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0].copy(opening=-500000),
                Wallet("card2","Вторая","RUB",0,"2024-01-01"))
            val credit=Contract("card",1,CREDIT,"card2","2026-01-01","2026-01-31",minimumDue=500000)
            dao.saveContract(credit)
            dao.settle("card",1,"2026-01-31","2026-02-02",500000,0,"")
            check(dao.ledger().balances==mapOf("card" to 0L,"card2" to -500000L))
            check(totals(dao.wallets(),dao.ledger().live)["RUB"]==CashSummary())
            dao.addWallet(Wallet("loan","Долг","RUB",-150000,"2025-01-01"))
            dao.saveContract(Contract("loan",1,LOAN,"card","2026-02-01","2026-02-28","20.02.2026 1500 50"))
            dao.settle("loan",1,"2026-02-20","2026-02-20",150000,5000,"")
            check(dao.ledger().balances["loan"]==0L)
            check(totals(dao.wallets(),dao.ledger().live)["RUB"]==CashSummary(0,5000))
        }
    }
    @Test fun twoCardsPartialPaymentsDeadlinesAndReversal()=runBlocking {
        open("partial-credit").use {db->
            val dao=db.journal()
            val one=Wallet("a","Первая","RUB",-1200000,"2026-01-01",type=CREDIT)
            val other=Wallet("b","Вторая","RUB",0,"2026-01-01",type=CREDIT)
            dao.setup(Profile(),one,other)
            val c=Contract("a",1,CREDIT,"b","2026-01-01","2026-01-31",minimumDue=500000,
                due="2026-02-05",graceAmount=1200000,graceDate="2026-02-15")
            dao.saveContract(c)
            val key=c.cardProgress(dao.ledger()).next
            dao.settle("a",1,key,c.due,300000,1000,"Частично")
            check(runCatching {dao.settle("a",1,key,c.due,300000,1000,"Повтор")}.isFailure)
            val afterFirst=c.cardProgress(dao.ledger())
            check(afterFirst.left(c.minimumDue,c.due)==200000L && afterFirst.left(c.graceAmount,c.graceDate)==900000L)
            dao.settle("a",1,afterFirst.next,"2026-02-06",200000,0,"")
            val next=c.cardProgress(dao.ledger())
            check(next.paid()==500000L && next.left(c.minimumDue,c.due)==200000L)
            dao.settle("a",1,next.next,c.graceDate,700000,0,"Доплата")
            val paid=dao.ledger()
            val view=c.cardProgress(paid)
            check(view.left(c.graceAmount,c.graceDate)==0L && view.left(c.minimumDue,c.due)==200000L)
            check(paid.balances==mapOf("a" to 0L,"b" to -1201000L))
            check(totals(paid.wallets,paid.live)["RUB"]==CashSummary(0L,1000L))
            dao.commit(requireNotNull(paid.payment("a",key)).edit(),true)
            val undone=c.cardProgress(dao.ledger())
            check(undone.paid()==900000L && undone.next!=key && undone.left(c.graceAmount,c.graceDate)==300000L)
            check(undone.left(c.minimumDue,"")==null)
            val feb=c.copy(version=2,start="2026-02-01",end="2026-02-28",due="2026-03-05",graceDate="2026-03-15")
            dao.saveContract(feb)
            check(feb.cardProgress(dao.ledger()).rows.isEmpty())
            check(c.cardProgress(dao.ledger()).paid()==900000L)
        }
    }

    @Test fun statementTimingUsesTheLinkedAgreementAndRealPostingDay()=runBlocking {
        open("timing").use {db->
            val dao=db.journal()
            val old="2024-01-01"
            dao.setup(Profile(),Wallet("a","Карта","RUB",-50000,old),Wallet("b","Деньги","RUB",100000,old))
            val jan=Contract("a",1,CREDIT,"b","2024-01-10","2024-01-31",minimumDue=50000,
                due="2024-02-05",graceAmount=50000,graceDate="2024-02-15")
            dao.saveContract(jan)
            check(jan.timing(jan.end,jan.due).isEmpty())
            check(jan.timing(jan.end,jan.graceDate).size==1)
            check(jan.timing(jan.end,"2024-02-16").size==2)
            dao.settle("a",1,jan.end,"2024-02-06",50000,0,"")
            check(jan.cardProgress(dao.ledger()).left(50000,jan.due)==50000L)
            val feb=jan.copy(version=2,start="2024-02-01",end="2024-02-29",due="2024-03-05",graceDate="2024-03-15")
            dao.saveContract(feb)
            val snapshot=dao.ledger()
            val edit=requireNotNull(snapshot.payment("a",jan.end)).edit()
            check(runCatching {dao.commit(edit.copy(day="2024-01-09"))}.exceptionOrNull() is BeforeAgreement)
            check(dao.ledger()==snapshot)
            check(dao.commit(edit.copy(day="2024-01-30")))
            val corrected=dao.ledger()
            check(corrected.balances==snapshot.balances && corrected.live.size==1)
            check(jan.cardProgress(corrected).left(50000,jan.due)==0L && feb.cardProgress(corrected).paid()==0L)
            dao.addWallet(Wallet("d","Вклад","RUB",3650000,old))
            val deposit=Contract("d",1,DEPOSIT,"b","2024-02-28","2024-02-29",
                terms="28.02.2024 29.02.2024 10",calendar=365,capitalise=true)
            dao.saveContract(deposit)
            val before=dao.ledger()
            check(runCatching {dao.settle("d",1,deposit.end,"2024-02-27",2000,0,"")}.exceptionOrNull() is BeforeAgreement)
            check(dao.ledger()==before)
            check(deposit.timing(deposit.end,"2024-03-01")==listOf("Позже конца периода на 1 день"))
            dao.settle("d",1,deposit.end,"2024-03-01",2000,0,"")
            val paid=dao.ledger()
            check(deposit.depositView(paid,deposit.end).confirmed==0L)
            check(deposit.projection(paid).single().paidDay=="2024-03-01")
            check(paid.balances["d"]==3652000L)
            val loan=Contract("l",1,LOAN,"b","2024-02-01","2024-03-31",terms="01.03.2024 200 5")
            dao.addWallet(Wallet("l","Кредит","RUB",-20000,old))
            dao.saveContract(loan)
            check(runCatching {dao.settle("l",1,"2024-03-01","2024-01-31",20000,500,"")}.exceptionOrNull() is BeforeAgreement)
            check(loan.timing("2024-03-01","2024-02-28")==listOf("Раньше даты по графику на 2 дня"))
            dao.settle("l",1,"2024-03-01","2024-02-28",20000,500,"")
            check(dao.ledger().balances["l"]==0L)
        }
    }

    @Test fun externalInterestMustArriveByClosingDayAndQuoteCannotDrift()=runBlocking {
        open("close-date").use {db->
            val dao=db.journal()
            val c=Contract("s",1,DEPOSIT,"card","2026-01-30","2026-01-31","30.01.2026 31.01.2026 10",calendar=365)
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Вклад","RUB",3650000,c.start))
            dao.saveContract(c)
            val initial=c.closure(dao.ledger(),c.end)
            check(!initial.ready && initial.unsettled.single().expected==2000L)
            val later="2026-02-01"
            dao.settle("s",1,c.end,later,2000,0,"")
            val pending=dao.ledger()
            check(pending.live.single().wallet=="card")
            val early=c.closure(pending,c.end)
            check(!early.ready && early.later==later && early.amount==3650000L)
            check(runCatching {dao.closeDeposit("s",1,c.end)}.isFailure && dao.ledger()==pending)
            val quote=c.closure(pending,later)
            check(quote.ready && quote.later==null)
            check(dao.commit(Draft(kind=2,wallet="card",target="s",day=later,amount="1")))
            val changed=dao.ledger()
            check(runCatching {dao.closeDeposit("s",1,later,quote)}.isFailure && dao.ledger()==changed)
            val refreshed=c.closure(changed,later)
            check(refreshed.ready && refreshed.amount==3650100L)
            dao.closeDeposit("s",1,later,refreshed)
            val ledger=dao.ledger()
            check(ledger.payment("s","CLOSE")!!.received==3650100L)
            check(ledger.balances["s"]==0L && ledger.balances["card"]==4652000L)
        }
    }

    @Test fun closeReturnsPrincipalOnceAndRestoresOnReversal() = runBlocking {
        open("close").use { db ->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Депозит","RUB",3650000,"2026-01-30"))
            val c=Contract("s",1,DEPOSIT,"card","2026-01-30","2026-01-31","30.01.2026 31.01.2026 10",calendar=365)
            dao.saveContract(c)
            check(runCatching { dao.closeDeposit("s",1,"2026-01-31") }.isFailure)
            dao.settle("s",1,"2026-01-31","2026-01-31",2000,0,"")
            dao.closeDeposit("s",1,"2026-01-31")
            val ledger=dao.ledger()
            check(ledger.balances["s"]==0L && ledger.balances["card"]==4652000L)
            check(ledger.wallets.last().archived)
            check(totals(ledger.wallets,ledger.live)["RUB"]==CashSummary(2000L,0))
            check(runCatching { dao.closeDeposit("s",1,"2026-01-31") }.isFailure)
            dao.commit(ledger.payment("s","CLOSE")!!.edit(),true)
            check(!dao.ledger().wallets.last().archived && dao.ledger().balances["s"]==3650000L)
        }
    }
    @Test fun depositAsOfAndConfirmedEarlyTermination()=runBlocking {
        open("early").use {db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Депозит","RUB",3650000,"2026-01-01"))
            val c=Contract("s",1,DEPOSIT,"card","2026-01-01","2026-01-31","01.01.2026 31.01.2026 10",calendar=365,capitalise=true)
            dao.saveContract(c)
            val day="2026-01-03"
            val later=Draft(kind=2,wallet="card",target="s",day="2026-01-05",amount="500")
            dao.commit(later)
            val before=dao.ledger()
            check(c.depositView(before,day)==DepositView(3000,0,31000,3650000,3681000))
            check(runCatching {c.termination(day,"01.01.2026 03.01.2026 1","")}.isFailure)
            val revised=c.termination(day,"01.01.2026 03.01.2026 1","Перерасчёт по выписке")
            check(runCatching {dao.terminateDeposit(revised,275)}.isFailure)
            check(dao.ledger()==before)
            dao.commit(before.live.single().edit(),true)
            check(runCatching {dao.terminateDeposit(revised,0)}.isFailure)
            dao.terminateDeposit(revised,275)
            val after=dao.ledger()
            check(after.wallets.last().archived && after.balances==mapOf("s" to 0L,"card" to 4650275L))
            check(after.contracts==listOf(revised,c))
            check(after.settlements.single {it.period==day}.forecast==300L)
            check(totals(after.wallets,after.live)["RUB"]==CashSummary(275,0))
            check(runCatching {dao.terminateDeposit(revised,275)}.isFailure)
            check(dao.ledger()==after)
        }
    }

    @Test fun zeroInterestTerminationDoesNotFabricateIncome()=runBlocking {
        open("early-zero").use {db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Депозит","RUB",500000,"2026-01-01"))
            val c=Contract("s",1,DEPOSIT,"card","2026-01-01","2026-01-31","01.01.2026 31.01.2026 10")
            dao.saveContract(c)
            dao.terminateDeposit(c.termination("2026-01-04","01.01.2026 04.01.2026 0","Без процентов"),0)
            val after=dao.ledger()
            check(after.live.single().revision.kind==2 && after.balances["card"]==1500000L)
            check(after.settlements.single().period=="CLOSE" && after.wallets.last().archived)
        }
    }

    @Test fun transferTraceFollowsPostingOrderCorrectionsAndFeeReversal()=runBlocking {
        open("trace-fx").use {db->
            val dao=db.journal()
            dao.start()
            val buy=exchange().copy(day="2026-03-01",received="",rate="83",fee="5")
            dao.commit(buy)
            val spend=Draft(kind=0,wallet="cash",amount="10",label="Кафе",day=buy.day)
            dao.commit(spend)
            val cash=dao.ledger()
            val trace=requireNotNull(cash.explainMovement(buy.document))
            check(trace.source.before==CurrencyState(1000000,1000000))
            check(trace.source.after==CurrencyState(169500,169500))
            check(trace.target?.after==CurrencyState(10000,830000))
            check(trace.cost.fee==500L)
            check(cash.explainMovement(spend.document)?.source?.after==CurrencyState(9000,747000))
            val row=dao.history(buy.document).first()
            val rates=row.rateLines(legacyWallets[0],legacyWallets[1])
            check(rates.first().endsWith("1 USD = 83 RUB"))
            check(rates.last()=="1 RUB ≈ 0,0120481928 USD")
            val corrected=row.edit().copy(rate="82",amount="8200")
            check(cash.impact(corrected,false).any {"830,00 ₽ → 820,00 ₽" in it})
            dao.commit(corrected)
            val revised=dao.ledger()
            check(revised.explainMovement(spend.document)?.source?.after==CurrencyState(9000,738000))
            val latest=dao.history(buy.document).first()
            val changes=revised.transferReversal(latest)
            check("Карта · 1795,00 → 10000,00 RUB" in changes)
            check("Наличные · 90,00 → -10,00 USD" in changes)
            check(changes.last().endsWith("5,00 RUB"))
            dao.commit(latest.edit(),cancel=true)
            val undone=dao.ledger()
            check(undone.explainMovement(buy.document)==null)
            check(undone.balances==mapOf("card" to 1000000L,"cash" to -1000L))
            check(requireNotNull(undone.explainMovement(spend.document)).cost.rub==null)
        }
    }

    @Test fun enteredAmountsGiveBothRatesAndSeparateForeignFee()=runBlocking {
        open("trace-reverse").use {db->
            val dao=db.journal()
            dao.start()
            dao.commit(exchange())
            val sale=Draft(kind=2,wallet="cash",target="card",amount="10",received="850",fee="1")
            dao.commit(sale)
            val line=dao.history(sale.document).first()
            val rates=line.rateLines(legacyWallets[1],legacyWallets[0])
            check(rates.size==2 && rates.last()=="1 USD ≈ 85 RUB")
            val ledger=dao.ledger()
            val trace=requireNotNull(ledger.explainMovement(sale.document))
            check(trace.cost.rub==83000L && trace.cost.fee==8300L)
            check(trace.source.after==CurrencyState(8900,738700))
            check(trace.target?.after==CurrencyState(255000,255000))
            check("Наличные · 89,00 → 100,00 USD" in ledger.transferReversal(line))
        }
    }

    @Test fun statementCreditDaysGroupByPostingDayAndReopenAfterCancellation()=runBlocking {
        val c=Contract("cc",1,CREDIT,"bank","2024-01-01","2024-01-31",
            minimumDue=35000,due="2024-02-28",graceAmount=90000,graceDate="2024-03-01")
        open("credit-days").use {db->
            val dao=db.journal()
            dao.setup(Profile(),Wallet("cc","Карта","RUB",-100000,c.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",150000,c.start))
            dao.saveContract(c)
            dao.settle("cc",1,c.end,c.graceDate,50000,109,"Первый ввод")
            dao.settle("cc",1,c.end+"/2",c.due,10000,100,"За февраль")
            dao.settle("cc",1,c.end+"/3",c.graceDate,30000,250,"Второй перевод")
            val book=dao.ledger()
            val first=CreditDay(c.due,10000,10000,false,false)
            val early=book.cardCalendar("2024-02-29").single()
            check(early.days==listOf(first) && early.mandatory.gap==25000L)
            val settled=book.cardCalendar("2024-03-12").single()
            check(settled.days==listOf(first,CreditDay(c.graceDate,80000,90000,true,true)))
            check(settled.mandatory.completion(c.graceDate)=="Сумма набрана 01.03.2024 · позже срока на 2 дн.")
            check(settled.grace.completion(c.graceDate)=="Сумма набрана 01.03.2024 · в день срока")
            check(book==dao.ledger())
            dao.commit(requireNotNull(book.payment("cc",c.end+"/3")).edit(),true)
            val corrected=dao.ledger().cardCalendar(c.graceDate).single()
            check(corrected.days.last()==CreditDay(c.graceDate,50000,60000,true,false))
            check(corrected.grace.gap==30000L && corrected.mandatory.gap==25000L)
        }
    }

    @Test fun statementCompletionKeepsUnknownZeroAndEarlyTargetsDistinct() {
        val t=StatementTarget(10000L,"2024-03-01",0L,null)
        check(t.completion("2024-02-29")=="Сумма набрана 29.02.2024 · до срока")
        check(t.copy(due="").completion("2024-02-29")=="Сумма набрана 29.02.2024")
        check(t.copy(amount=null).completion(null)==null)
        check(t.copy(amount=0).completion(null)=="Платёж не требуется по указанной сумме")
        check(t.copy(remaining=100L).completion(null)==null)
    }

    @Test fun cardCalendarSeparatesLateMoneyAndUnknownTermsAcrossWallets()=runBlocking {
        val jan=Contract("a",1,CREDIT,"bank","2024-01-01","2024-01-31",
            minimumDue=30000,due="2024-02-04",graceAmount=70000,graceDate="2024-02-12")
        val b=jan.copy(wallet="b",due="",minimumDue=50000,graceAmount=null,graceDate="")
        val next=jan.copy(version=2,start="2024-03-01",end="2024-03-31",
            due="2024-04-05",graceDate="2024-04-15")
        open("card-cutoff").use {db->
            val dao=db.journal()
            dao.setup(Profile(),Wallet("a","Первая","RUB",-100000,jan.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",500000,jan.start))
            dao.addWallet(Wallet("b","Вторая","RUB",-100000,jan.start,type=CREDIT))
            dao.saveContract(jan)
            dao.saveContract(b)
            dao.settle("a",1,jan.end,jan.due,10000,250,"Часть")
            dao.settle("b",1,b.end,jan.due,50000,0,"")
            dao.saveContract(next)
            val revised=jan.copy(version=3,minimumDue=40000)
            dao.saveContract(revised)
            dao.settle("a",3,jan.end+"/2","2024-02-06",30000,350,"")
            dao.settle("a",3,jan.end+"/3",jan.graceDate,35000,0,"С запасом")
            check(dao.commit(Draft(kind=2,wallet="bank",target="a",amount="1",day=jan.due)))
            val book=dao.ledger()
            check(book.cardCalendar("2023-12-31").isEmpty())
            val before=book.cardCalendar("2024-02-03").first()
            check(before.terms==revised && before.credited==0L && before.mandatory.gap==null)
            val rows=book.cardCalendar(jan.due)
            check(rows.size==2 && rows.first().mandatory==StatementTarget(40000,jan.due,30000,30000))
            val other=rows.last()
            check(other.terms==b && other.credited==50000L && other.needsReview)
            check(other.mandatory.remaining==0L && other.mandatory.gap==null)
            check(other.grace.remaining==null && other.grace.gap==null)
            val late=book.cardCalendar("2024-02-06").first()
            check(late.credited==40000L && late.firstOpenDate==jan.graceDate)
            check(late.mandatory.remaining==0L && late.mandatory.gap==30000L)
            check(late.grace.remaining==30000L && late.grace.gap==null)
            val paid=book.cardCalendar(jan.graceDate).last()
            check(!paid.needsReview && paid.credited==75000L && paid.grace.gap==0L)
            check(paid.missedDeadline && !before.missedDeadline)
            check(paid.creditedAt(paid.mandatory,jan.graceDate)==10000L)
            check(paid.creditedAt(paid.grace,jan.graceDate)==75000L)
            check(late.creditedAt(late.grace,"2024-02-06")==null)
            check(balanceCheck(10000L,"99,99","RUB")=="В источнике меньше на 0,01 RUB")
            check(balanceCheck(10000L,"100.00","RUB")=="Совпадает")
            check(checkedAmount("1.111")==null && checkedAmount("-2")==null && checkedAmount("0")==0L)
            check(book.cardCalendar(next.start).size==3 && book==dao.ledger())
            dao.commit(requireNotNull(book.payment("a",jan.end+"/3")).edit(),true)
            val after=dao.ledger().cardCalendar(jan.graceDate).first()
            check(after.grace.gap==30000L && after.credited==40000L)
        }
    }

    @Test fun lateCardPaymentsUseTheSelectedStatementAndItsLatestRevision()=runBlocking {
        val name="statement-history"
        val since="2024-01-01"
        val jan=Contract("credit",1,CREDIT,"bank",since,"2024-01-31",minimumDue=50000,
            due="2024-02-05",graceAmount=80000,graceDate="2024-02-15")
        val feb=jan.copy(version=2,other="cash",start="2024-02-01",end="2024-02-29",
            due="2024-03-05",graceDate="2024-03-15")
        val revised=jan.copy(version=3,minimumDue=60000)
        open(name).use {db->
            val dao=db.journal()
            dao.setup(Profile(),Wallet("credit","Кредитная","RUB",-120000,since,type=CREDIT),
                Wallet("bank","Счёт","RUB",100000,since))
            dao.addWallet(Wallet("cash","Наличные","RUB",90000,since))
            dao.saveContract(jan)
            dao.settle(jan.wallet,1,jan.end,jan.due,20000,0,"Часть")
            dao.saveContract(feb)
            val next=jan.cardProgress(dao.ledger()).next
            dao.saveContract(revised)
            val before=dao.ledger()
            check(before.cardStatements(jan.wallet)==listOf(feb,revised))
            check(runCatching {dao.settle(jan.wallet,1,next,jan.graceDate,40000,0,"Старая версия")}.isFailure)
            check(runCatching {dao.settle(jan.wallet,2,next,jan.graceDate,40000,0,"Другой месяц")}.isFailure)
            check(dao.ledger()==before)
            dao.settle(jan.wallet,3,next,jan.graceDate,40000,150,"")
            check(runCatching {dao.settle(jan.wallet,3,next,jan.graceDate,40000,150,"Повтор")}.isFailure)
            dao.settle(feb.wallet,2,feb.end,feb.due,50000,0,"")
        }
        open(name).use {db->
            val dao=db.journal()
            val restored=dao.ledger()
            val first=revised.cardProgress(restored)
            check(first.paid()==60000L && first.left(revised.minimumDue,revised.due)==40000L)
            check(first.left(revised.graceAmount,revised.graceDate)==20000L)
            check(feb.cardProgress(restored).paid()==50000L)
            check(restored.balances==mapOf("credit" to -10000L,"bank" to 39850L,"cash" to 40000L))
            check(restored.settlements.single {it.period==jan.end+"/2"}.version==3)
            dao.commit(requireNotNull(restored.payment(jan.wallet,jan.end+"/2")).edit(),true)
            val undone=dao.ledger()
            check(revised.cardProgress(undone).paid()==20000L && revised.cardProgress(undone).next==jan.end+"/3")
            check(feb.cardProgress(undone).paid()==50000L && undone.balances["bank"]==80000L)
        }
    }

    @Test fun pendingCardCreditAppearsOnceAcrossStatementsAndTracksReassignment()=runBlocking {
        open("pending-periods").use {db->
            val dao=db.journal()
            val jan=Contract("cc",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=50000,
                due="2024-02-05",graceAmount=80000,graceDate="2024-02-20")
            val feb=jan.copy(version=2,start="2024-02-01",end="2024-02-29",due="2024-03-05",graceDate="2024-03-20")
            dao.setup(Profile(),Wallet("cc","Первая","RUB",-100000,"2023-12-01",type=CREDIT),
                Wallet("bank","Вторая","RUB",100000,"2023-12-01",type=CREDIT))
            dao.saveContract(jan)
            dao.saveContract(feb)
            val day="2024-02-06"
            val tx=Draft(kind=2,wallet="bank",target="cc",day=day,amount="300",fee="2,50")
            check(dao.commit(tx))
            val initial=dao.ledger()
            val view=initial.cardOverview(day)
            check(view.periods.size==2 && view.periods.all {it.credited==0L})
            val card=view.pending.single()
            check(card.start==jan.start && card.total=="300,00" && card.entries.single().entry.fee==250L)
            check(initial.cardOverview(jan.due).pending.isEmpty())
            dao.matchCardTransfer(dao.cardTransfers(jan).single(),"Платёж за январь")
            val old=dao.ledger().cardOverview(day)
            check(old.pending.isEmpty() && old.periods.single {it.terms==jan}.mandatory.gap==50000L)
            check(old.periods.single {it.terms==jan}.mandatory.remaining==20000L)
            check(old.periods.single {it.terms==feb}.credited==0L)
            dao.matchCardTransfer(dao.cardTransfers(jan).single())
            check(dao.ledger().cardOverview(day).pending==view.pending)
            dao.matchCardTransfer(dao.cardTransfers(feb).single(),"Платёж за февраль")
            val saved=dao.ledger()
            val assigned=saved.cardOverview(day)
            check(assigned.pending.isEmpty() && assigned.periods.single {it.terms==feb}.credited==30000L)
            check(assigned.periods.single {it.terms==jan}.credited==0L)
            check(initial.balances==saved.balances && initial.rows==saved.rows)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun pendingCardWindowKeepsEqualPaymentsDistinctAndDropsVoidedOrMovedTransfers()=runBlocking {
        open("pending-duplicates").use {db->
            val dao=db.journal()
            val c=Contract("cc",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=50000,due="2024-02-05")
            dao.setup(Profile(),Wallet("cc","Карта","RUB",-100000,"2023-12-01",type=CREDIT),
                Wallet("bank","Источник","RUB",200000,"2023-12-01"))
            dao.saveContract(c)
            fun payment(day:String)=Draft(kind=2,wallet="bank",target="cc",day=day,amount="125,25",fee="1")
            val a=payment(c.start)
            val b=payment(c.start)
            for(tx in listOf(a,b,payment("2023-12-31"),payment("2024-02-06"),
                Draft(kind=2,wallet="cc",target="bank",day=c.start,amount="20"))) check(dao.commit(tx))
            val both=dao.ledger().cardOverview(c.due)
            check(both.pending.single().total=="250,50")
            check(both.pending.single().entries.map {it.entry.revision.document}==listOf(a.document,b.document).sorted())
            check(dao.commit(dao.history(b.document).first().edit().copy(day="2024-02-07",fee="1,50")))
            check(dao.ledger().cardOverview(c.due).pending.single().entries.single().entry.revision.document==a.document)
            check(dao.commit(dao.history(a.document).first().edit(),cancel=true))
            val updated=dao.ledger()
            check(updated.cardOverview(c.due).pending.isEmpty())
            val later=updated.cardOverview("2024-02-07").pending.single()
            check(later.total=="250,50" && later.entries.first().entry.revision.version==2)
            check(later.entries.first().entry.fee==150L)
            check(updated.copy(wallets=updated.wallets.map {if(it.id=="cc") it.copy(archived=true) else it})
                .cardOverview(c.due).periods.isEmpty())
        }
    }

    @Test fun linkExistingTransferToOneStatementAndUndoWithoutMovingMoney()=runBlocking {
        val jan=Contract("card",1,CREDIT,"bank","2024-01-01","2024-01-31",
            minimumDue=50000,due="2024-02-05",graceAmount=80000,graceDate="2024-02-20")
        val feb=jan.copy(version=2,start="2024-02-01",end="2024-02-29",due="2024-03-05",graceDate="2024-03-20")
        val payment=Draft(kind=2,wallet="bank",target="card",day="2024-02-06",amount="300",fee="2,50")
        open("already-paid").use {db->
            val dao=db.journal()
            dao.setup(Profile(),Wallet("card","Карта","RUB",-100000,"2023-12-01",type=CREDIT),
                Wallet("bank","Счёт","RUB",100000,"2023-12-01"))
            dao.saveContract(jan)
            dao.saveContract(feb)
            dao.commit(payment)
            dao.commit(Draft(kind=2,wallet="bank",target="card",day="2023-12-31",amount="5"))
            dao.commit(Draft(kind=2,wallet="card",target="bank",day="2024-02-02",amount="15"))
            val before=dao.ledger()
            val choice=dao.cardTransfers(jan).single()
            val competing=dao.cardTransfers(feb).single()
            check(choice.needsReason && choice.amount==30000L && choice.paidAfter==30000L)
            check(choice.deadlineChanges().map {it.before to it.after}==
                listOf(50000L to 50000L,80000L to 50000L))
            check(runCatching {dao.matchCardTransfer(choice)}.isFailure && dao.ledger()==before)
            dao.matchCardTransfer(choice,"Часть суммы")
            check(dao.ledger().copy(settlements=emptyList())==before)
            check(dao.ledger().balances==before.balances && dao.cardTransfers(feb).isEmpty())
            for(stale in listOf(choice,competing)) check(runCatching {dao.matchCardTransfer(stale,"Дубль")}.isFailure)
            val late=jan.cardProgress(dao.ledger())
            check(late.left(jan.minimumDue,jan.due)==50000L && late.left(jan.graceAmount,jan.graceDate)==50000L)
            val remove=dao.cardTransfers(jan).single()
            val paid=remove.entry
            dao.commit(paid.edit().copy(day="2024-02-04",amount="320",received="320",note="По выписке"))
            check(runCatching {dao.matchCardTransfer(remove)}.isFailure)
            val updated=dao.ledger()
            check(jan.cardProgress(updated).left(jan.minimumDue,jan.due)==18000L)
            check(updated.balances.getValue("bank")==68750L && updated.balances.getValue("card")==-69000L)
            check(updated.payment("card",jan.end)?.fee==250L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
        open("already-paid").use {db->
            val dao=db.journal()
            val before=dao.ledger()
            val undo=dao.cardTransfers(jan).single()
            check(undo.linked!=null && undo.paidAfter==0L)
            check(undo.deadlineChanges().map {it.before to it.after}==
                listOf(18000L to 50000L,48000L to 80000L))
            dao.matchCardTransfer(undo)
            check(dao.ledger()==before.copy(settlements=emptyList()))
            check(runCatching {dao.matchCardTransfer(undo)}.isFailure)
            dao.matchCardTransfer(dao.cardTransfers(feb).single(),"Уточнили месяц")
            check(jan.cardProgress(dao.ledger()).paid()==0L && feb.cardProgress(dao.ledger()).paid()==32000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
            dao.commit(dao.history(payment.document).first().edit(),true)
            check(feb.cardProgress(dao.ledger()).paid()==0L && dao.cardTransfers(feb).isEmpty())
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun correctedPaymentAndReversalCompareTheSameStatementInsideRoom()=runBlocking {
        open("card-review-edit").use {db->
            val dao=db.journal()
            val terms=Contract("card",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=10000,
                due="2024-02-05",graceAmount=15000,graceDate="2024-02-10")
            dao.setup(Profile(),Wallet("card","Карта","RUB",-50000,terms.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",50000,terms.start))
            dao.saveContract(terms)
            dao.settle("card",1,terms.end,terms.due,4000,300,"Часть")
            val id=dao.ledger().live.single().revision.document
            suspend fun review()=requireNotNull(dao.ledger().cardReview(id))
            val old=review()
            val edit=old.original.edit().copy(day="2024-02-06",amount="30+20",fee="2",note="Поправка")
            check(runCatching {old.impact(edit.copy(note=""),false)}.exceptionOrNull() is MissingPaymentReason)
            val lines=old.impact(edit,false)
            check(lines.contains("Списание с комиссией · 43,00 → 52,00 RUB"))
            check(lines[2].endsWith("60,00 → 100,00 RUB") && lines[3].endsWith("110,00 → 100,00 RUB"))
            dao.settle("card",1,old.progress.next,terms.due,6000,0,"")
            val before=dao.ledger()
            check(runCatching {dao.commitTransferChange(edit,false,old)}.isFailure && dao.ledger()==before)
            check(runCatching {dao.commitTransferChange(edit,false,null)}.isFailure && dao.ledger()==before)
            val fresh=review()
            check(fresh.impact(edit,false)[2].endsWith("0,00 → 40,00 RUB"))
            check(dao.commitTransferChange(edit,false,fresh))
            val corrected=review()
            val cancel=corrected.original.edit()
            check(corrected.impact(cancel,true)[3].endsWith("40,00 → 90,00 RUB"))
            dao.saveContract(terms.copy(version=2,graceDate=""))
            val revised=dao.ledger()
            check(runCatching {dao.commitTransferChange(cancel,true,corrected)}.isFailure && dao.ledger()==revised)
            val current=review()
            check(current.impact(cancel,true)[3]=="Для льготы · нет суммы или срока")
            check(dao.commitTransferChange(cancel,true,current))
            val after=dao.ledger()
            check(after.cardReview(id)==null && terms.cardProgress(after).paid()==6000L)
            check(after.balances==mapOf("bank" to 44000L,"card" to -44000L))
        }
    }

    @Test fun newCardPaymentChecksBothDatesFeeAndChangedCreditBeforeSaving()=runBlocking {
        open("direct-card-review").use {db->
            val dao=db.journal()
            val terms=Contract("card",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=10000,
                due="2024-02-05",graceAmount=15000,graceDate="2024-02-10")
            dao.setup(Profile(),Wallet("card","Карта","RUB",-50000,terms.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",50000,terms.start))
            dao.saveContract(terms)
            dao.settle("card",1,terms.end,terms.due,4000,0,"Часть")
            val original=terms.cardProgress(dao.ledger())
            val late=CardPayment(terms,original,terms.graceDate,6000,300)
            check(late.paidAfter==10000L && late.debit==6300L && late.accepts(""))
            check(late.changes.map {it.before to it.after}==listOf(6000L to 6000L,11000L to 5000L))
            check(late.copy(day=terms.due).changes.first().after==0L)
            val partial=late.copy(amount=1000)
            check(!partial.accepts(" ") && partial.accepts("Часть") && !partial.accepts("я".repeat(257)))
            val prior=original.rows.single()
            dao.commit(prior.edit().copy(day="2024-02-06",note="Уточнили дату"))
            val before=dao.ledger()
            val adjusted=terms.cardProgress(before)
            check(adjusted.next==original.next && adjusted.paid()==original.paid())
            suspend fun post(progress:CardProgress)=dao.settle("card",1,progress.next,late.day,late.amount,late.fee,"",progress)
            check(runCatching {post(original)}.isFailure && dao.ledger()==before)
            val fresh=late.copy(progress=adjusted)
            check(fresh.changes.first().after==10000L)
            post(adjusted)
            val after=dao.ledger()
            check(after.balances==mapOf("card" to -40000L,"bank" to 39700L))
            val row=after.cardCalendar(terms.graceDate).single()
            check(row.mandatory.gap==fresh.changes.first().after && row.grace.gap==fresh.changes.last().after)
            check(runCatching {post(adjusted)}.isFailure && dao.ledger()==after)
        }
    }

    @Test fun directCardPreviewPreservesMissingTermsAndOverpaymentAtDeadline() {
        val terms=Contract("card",1,CREDIT,"bank","2024-01-01","2024-01-31",graceAmount=8000)
        val payment=CardPayment(terms,CardProgress(terms.end,emptyList()),"2024-02-03",9000,0)
        check(payment.accepts("") && payment.changes.all {it.before==null && it.after==null})
        val dated=payment.copy(terms=terms.copy(graceDate=payment.day,minimumDue=0,due=payment.day))
        check(dated.changes.all {it.after==0L} && dated.needsReason)
        check(runCatching {payment.copy(amount=Long.MAX_VALUE,fee=1)}.isFailure)
        check(runCatching {payment.copy(amount=0)}.isFailure)
        check(runCatching {payment.copy(day="2023-12-31")}.isFailure)
    }

    @Test fun deadlinePreviewUsesInclusiveDatesAndKeepsOtherPayments()=runBlocking {
        open("credit-deadlines").use {db->
            val dao=db.journal()
            val c=Contract("card",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=10000,
                due="2024-02-05",graceAmount=15000,graceDate="2024-02-10")
            dao.setup(Profile(),Wallet("card","Карта","RUB",-50000,c.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",50000,c.start))
            dao.saveContract(c)
            dao.settle("card",1,c.end,c.end,4000,0,"Часть")
            dao.commit(Draft(kind=2,wallet="bank",target="card",day=c.due,amount="90",fee="3"))
            dao.commit(Draft(kind=2,wallet="bank",target="card",day=c.graceDate,amount="20"))
            fun CardTransfer.gaps()=deadlineChanges().map {it.before to it.after}
            val first=dao.cardTransfers(c).single {it.entry.revision.day==c.due}
            check(first.gaps()==listOf(6000L to 0L,11000L to 2000L))
            dao.matchCardTransfer(first,"С запасом")
            val second=dao.cardTransfers(c).single {it.linked==null}
            check(second.gaps()==listOf(0L to 0L,2000L to 0L))
            dao.matchCardTransfer(second,"До льготной суммы")
            val remove=dao.cardTransfers(c).single {it.entry.revision.day==c.due}
            check(remove.gaps()==listOf(0L to 6000L,0L to 9000L))
            dao.matchCardTransfer(remove)
            val actual=c.cardProgress(dao.ledger())
            check(actual.left(c.minimumDue,c.due)==6000L && actual.left(c.graceAmount,c.graceDate)==9000L)
        }
    }

    @Test fun cardMatchRejectsChangedTermsAndNeverDetachesStatementCreatedPayments()=runBlocking {
        open("credit-terms").use {db->
            val dao=db.journal()
            val jan=Contract("card",1,CREDIT,"second","2024-01-01","2024-01-31",minimumDue=10000)
            dao.setup(Profile(),Wallet("card","Первая","RUB",-50000,jan.start,type=CREDIT),
                Wallet("second","Вторая","RUB",0,jan.start,type=CREDIT))
            dao.saveContract(jan)
            dao.commit(Draft(kind=2,wallet="second",target="card",day=jan.end,amount="100"))
            val original=dao.cardTransfers(jan).single()
            check(original.deadlineChanges().all {it.before==null && it.after==null})
            val revised=jan.copy(version=2,comment="Исправлено")
            dao.saveContract(revised)
            check(runCatching {dao.matchCardTransfer(original)}.isFailure)
            val stale=dao.cardTransfers(revised).single()
            // This scenario deliberately posts two distinct transfers for the
            // same amount on the same day. A duplicate requires a fresh decision.
            val before=dao.ledger()
            val matches=before.similarCardCredits(revised,jan.end,10000)
            check(matches.single().entry==original.entry && matches.single().link==null)
            check(runCatching {dao.settle("card",2,jan.end,jan.end,10000,0,"")}.exceptionOrNull() is CardCreditsChanged)
            check(dao.ledger()==before)
            dao.settle("card",2,jan.end,jan.end,10000,0,"",revised.cardProgress(before),matches)
            check(runCatching {dao.matchCardTransfer(stale)}.isFailure)
            val candidate=dao.cardTransfers(revised).single()
            check(candidate.linked==null && candidate.entry==original.entry)
            dao.matchCardTransfer(candidate,"Доплата")
            dao.matchCardTransfer(dao.cardTransfers(revised).single())
            check(dao.ledger().settlements.single().period==jan.end)
            check(dao.ledger().balances==mapOf("card" to -30000L,"second" to -20000L))
        }
    }

    @Test fun statementCorrectionRechecksPaymentsAndRepricesNeitherFeesNorOtherMonths()=runBlocking {
        open("revise-older-card").use {db->
            val dao=db.journal()
            val jan=Contract("card",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=10000L,
                due="2024-02-05",graceAmount=15000L,graceDate="2024-02-10")
            dao.setup(Profile(),Wallet("card","Карта","RUB",-50000,jan.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",50000,jan.start))
            dao.saveContract(jan)
            dao.settle("card",1,jan.end,"2024-02-06",4000,300,"Часть")
            val feb=jan.copy(version=2,start="2024-02-01",end="2024-02-29",due="2024-03-05",graceDate="2024-03-10")
            dao.saveContract(feb)
            val next=jan.copy(version=3,due="2024-02-06",graceAmount=18000L,graceDate="")
            val first=dao.ledger().statementRevision(next)
            val preview=first.comparison("RUB")
            check(preview[1].endsWith("не хватает 100,00 RUB"))
            check(preview[2].endsWith("не хватает 60,00 RUB"))
            check(preview[4].endsWith("не хватает 110,00 RUB"))
            check(preview[5].endsWith("недоплата неизвестна"))
            dao.settle("card",1,first.progress.next,jan.due,6000,0,"")
            val before=dao.ledger()
            check(runCatching {dao.reviseStatement(first)}.exceptionOrNull() is StaleStatement)
            check(dao.ledger()==before)
            val checked=before.statementRevision(next)
            check(checked.comparison("RUB")[2].endsWith("не хватает 0,00 RUB"))
            dao.reviseStatement(checked)
            val saved=dao.ledger()
            check(saved.cardStatements("card")==listOf(feb,next))
            check(saved.balances==before.balances && saved.settlements==before.settlements && saved.live==before.live)
            check(next.cardProgress(saved).paid()==10000L && feb.cardProgress(saved).paid()==0L)
            check(runCatching {dao.reviseStatement(checked)}.exceptionOrNull() is StaleStatement)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun statementAndPostedDayCannotMovePastOneAnother()=runBlocking {
        open("move-payment-boundary").use {db->
            val dao=db.journal()
            val jan=Contract("card",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=10000L,
                due="2024-02-05",graceAmount=15000L,graceDate="2024-02-10")
            dao.setup(Profile(),Wallet("card","Карта","RUB",-50000,jan.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",50000,jan.start))
            dao.saveContract(jan)
            dao.settle("card",1,jan.end,"2024-01-12",10000,0,"")
            val before=dao.ledger()
            val invalid=jan.copy(version=2,start="2024-01-13")
            val review=before.statementRevision(invalid)
            check(review.tooEarly=="2024-01-12")
            check(runCatching {dao.reviseStatement(review)}.isFailure)
            check(runCatching {dao.saveContract(invalid)}.isFailure && dao.ledger()==before)
            val current=invalid.copy(start="2024-01-12")
            dao.reviseStatement(before.statementRevision(current))
            val active=dao.ledger()
            val payment=active.live.single()
            val draft=payment.edit().copy(day="2024-01-11")
            check(runCatching {dao.commit(draft)}.exceptionOrNull() is BeforeAgreement)
            check(dao.ledger()==active)
            check(dao.commit(payment.edit().copy(day="2024-01-13")))
            check(current.cardProgress(dao.ledger()).paid()==10000L)
        }
    }

    @Test fun depositDetailReplacesForecastOnlyAfterActualInterestArrives()=runBlocking {
        open("interest-steps").use {db->
            val j=db.journal()
            val deposit=Wallet("safe","Сбережения","RUB",3650000,"2026-01-30")
            j.setup(Profile(),legacyWallets[0],deposit)
            val c=Contract("safe",1,SAVINGS,"card","2026-01-30","2026-02-02",
                terms="30.01.2026 31.01.2026 10\n01.02.2026 02.02.2026 20",calendar=365,capitalise=true)
            j.saveContract(c)
            val plan=j.ledger()
            val original=c.projection(plan).last()
            val days=c.interestDays(plan,original)
            check(days.size==2 && days.first().date.toString()=="2026-02-01")
            check(days.first().projectedCredit==2000L && days.last().projectedCredit==0L)
            check(days.all {it.movement==0L && it.basis==3652000L} && days.last().cumulative==4002L)
            j.settle("safe",1,"2026-01-31","2026-02-01",1980L,0,"Уточнение")
            val paid=j.ledger()
            val now=c.projection(paid)
            check(runCatching {c.interestDays(paid,original)}.isFailure)
            val first=c.interestDays(paid,now.first())
            check(now.first().actual==1980L && first.last().cumulative==2000L)
            val actual=c.interestDays(paid,now.last())
            check(actual.map {it.movement}==listOf(0L,1980L) && actual.all {it.projectedCredit==0L})
            check(actual.map {it.basis}==listOf(3650000L,3651980L) && actual.last().cumulative==4001L)
            check(j.ledger()==paid)
        }
    }

    @Test fun similarCardCreditRequiresCurrentReviewEvenIfOnlyFeeChanged()=runBlocking {
        open("credit-overlap").use {db->
            val dao=db.journal()
            val terms=Contract("card",1,CREDIT,"bank","2024-01-01","2024-01-31",minimumDue=10000,
                due="2024-02-05",graceAmount=20000,graceDate="2024-02-10")
            dao.setup(Profile(),Wallet("card","Карта","RUB",-50000,terms.start,type=CREDIT),
                Wallet("bank","Счёт","RUB",50000,terms.start))
            dao.saveContract(terms)
            val reviewed=terms.cardProgress(dao.ledger())
            val earlier=Draft(kind=2,wallet="bank",target="card",day=terms.due,amount="100",fee="3")
            check(dao.commit(earlier))
            suspend fun settle(seen:List<SimilarCardCredit>) {
                dao.settle(terms.wallet,1,terms.end,terms.due,10000,0,"",reviewed,seen)
            }
            val initial=dao.ledger()
            val matches=initial.similarCardCredits(terms,terms.due,10000)
            check(matches.single().entry.fee==300L && matches.single().link==null)
            check(initial.similarCardCredits(terms,terms.graceDate,10000).isEmpty())
            check(initial.similarCardCredits(terms,terms.due,10300).isEmpty())
            check(runCatching {settle(emptyList())}.exceptionOrNull() is CardCreditsChanged)
            check(dao.ledger()==initial)
            check(dao.commit(matches.single().entry.edit().copy(fee="4")))
            val revised=dao.ledger()
            check(runCatching {settle(matches)}.exceptionOrNull() is CardCreditsChanged)
            check(dao.ledger()==revised)
            settle(revised.similarCardCredits(terms,terms.due,10000))
            val both=dao.ledger()
            check(both.live.size==2 && both.balances.getValue("bank")==29600L)
            val duplicates=both.similarCardCredits(terms,terms.due,10000)
            check(duplicates.size==2 && duplicates.single {it.link!=null}.link?.statementEnd==terms.end)
            check(terms.cardProgress(both).paid()==10000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun irregularPayoutsPreserveDatesDuringRateChangeSettlementAndExcel()=runBlocking {
        open("payout-calendar").use {db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],Wallet("safe","Вклад","RUB",3650000,"2026-02-01"))
            val from="2026-02-01"
            val to="2026-02-06"
            val dates=enteredPayouts("02.02.2026\n05.02.2026",from,to)
            val rates="01.02.2026 06.02.2026 10"
            val plan=Contract("safe",1,DEPOSIT,"card",from,to,payoutTerms(rates,dates),calendar=365,monthly=false)
            dao.saveContract(plan)
            val initial=dao.ledger()
            val periods=plan.projection(initial)
            check(periods.map {it.date}==listOf("2026-02-02","2026-02-05",to))
            check(periods.map {it.expected}==listOf(2000L,3000L,1000L))
            check(plan.interestDays(initial,periods[1]).map {it.date.dayOfMonth}==listOf(3,4,5))
            check(plan.until("2026-02-02").projection(initial).size==1)
            check(plan.depositView(initial,"2026-02-04").planned==4000L)
            val forecast=plan.copy(capitalise=true).projection(initial)
            check(forecast.map {it.expected}==listOf(2000L,3002L,1001L))
            dao.settle("safe",1,"2026-02-02","2026-02-02",2000L,0,"")
            check(runCatching {dao.saveContract(plan.copy(version=2,terms=rates))}.isFailure)
            val change=plan.quoteRate(dao.ledger(),RateEdit("2026-02-04",to,"20","Новая ставка"))
            check(change.next.payoutEnds()==dates)
            check(change.after.map {it.expected}==listOf(2000L,5000L,2000L))
            dao.applyRate(change)
            val revised=change.next.termination("2026-02-04","01.02.2026 04.02.2026 10","Пересчёт")
            check(revised.payoutEnds()==dates.take(1))
            check(revised.projection(dao.ledger()).map {it.date}==listOf("2026-02-02","2026-02-04"))
            check(change.next.termination(revised.end,revised.terms,revised.comment)==revised)
            check(dao.ledger().live.single().amount==2000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun invalidPayoutCalendarsCannotChangeDepositOrAccrueTwice()=runBlocking {
        open("invalid-payout-calendar").use {db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],Wallet("safe","Сбережения","RUB",3650000,"2026-02-01"))
            val start="2026-02-01"
            val end="2026-02-06"
            val rates="01.02.2026 06.02.2026 10"
            val plan=Contract("safe",1,SAVINGS,"card",start,end,rates,calendar=365,monthly=false)
            for(bad in listOf("31.01.2026","06.02.2026","07.02.2026","03.02.2026\n02.02.2026",
                "02.02.2026\n02.02.2026","30.02.2026","любой текст")) {
                check(runCatching {enteredPayouts(bad,start,end)}.isFailure)
                val text=rates+"\n"+bad.lines().joinToString("\n") {"Выплата "+it}
                check(runCatching {dao.saveContract(plan.copy(terms=text))}.isFailure)
            }
            val dates=enteredPayouts("01.02.2026",start,end)
            check(runCatching {dao.saveContract(plan.copy(monthly=true,terms=payoutTerms(rates,dates)))}.isFailure)
            check(runCatching {payoutTerms("",dates)}.isFailure)
            check(dao.ledger().contracts.isEmpty() && dao.ledger().live.isEmpty())
            check(plan.copy(terms=payoutTerms(rates,dates)).projection(dao.ledger()).map {it.expected}==listOf(1000L,5000L))
            check(plan.projection(dao.ledger()).single().expected==6000L)
        }
    }

    @Test fun paidPeriodCannotBeSplitOrExtendedWhileItsCreditIsActive()=runBlocking {
        open("fixed-window").use {db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],Wallet("safe","Вклад","RUB",3650000,"2026-02-01"))
            val rates="01.02.2026 06.02.2026 10"
            val plan=Contract("safe",1,DEPOSIT,"card","2026-02-01","2026-02-06",rates,calendar=365,monthly=false)
            dao.saveContract(plan)
            val split=plan.copy(version=2,terms=payoutTerms(rates,enteredPayouts("03.02.2026",plan.start,plan.end)))
            check(split.payoutConflict(dao.ledger())==null)
            dao.settle("safe",1,plan.end,"2026-02-07",6000,0,"По выписке")
            val before=dao.ledger()
            val warning=requireNotNull(split.payoutConflict(before))
            check("01.02.2026" in warning && "06.02.2026" in warning)
            check(runCatching {dao.saveContract(split)}.isFailure)
            check(before==dao.ledger() && before.live.single().amount==6000L)
            val legacy=before.copy(contracts=listOf(split,plan))
            check(split.payoutConflict(legacy)==warning && plan.payoutConflict(legacy)==null)
            check(runCatching {split.closure(legacy,plan.end)}.isFailure)
            dao.commit(requireNotNull(before.payment("safe",plan.end)).edit(),true)
            dao.saveContract(split)
            check(split.projection(dao.ledger()).map {it.expected}==listOf(3000L,3000L))
            dao.settle("safe",2,split.end,split.end,3000,0,"")
            val merged=plan.copy(version=3)
            check("04.02.2026" in requireNotNull(merged.payoutConflict(dao.ledger())))
            check(runCatching {dao.saveContract(merged)}.isFailure)
            check(dao.ledger().live.single().amount==3000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun calendarChangeMayPreservePaidMonthAndSplitOnlyFutureDays()=runBlocking {
        open("fixed-month").use {db->
            val dao=db.journal()
            dao.setup(Profile(),legacyWallets[0],Wallet("safe","Сбережения","RUB",3650000,"2026-01-30"))
            val rates="30.01.2026 04.02.2026 10"
            val plan=Contract("safe",1,SAVINGS,"card","2026-01-30","2026-02-04",rates,calendar=365)
            dao.saveContract(plan)
            dao.settle("safe",1,"2026-01-31","2026-02-01",2000,0,"")
            fun revised(input:String)=plan.copy(version=2,monthly=false,
                terms=payoutTerms(rates,enteredPayouts(input,plan.start,plan.end)))
            val bad=revised("30.01.2026\n31.01.2026\n02.02.2026")
            check(runCatching {dao.saveContract(bad)}.isFailure)
            val allowed=revised("31.01.2026\n02.02.2026")
            dao.saveContract(allowed)
            val updated=dao.ledger()
            check(allowed.payoutConflict(updated)==null)
            check(allowed.projection(updated).map {it.actual}==listOf(2000L,null,null))
            check(allowed.depositView(updated,"2026-02-02").remaining==4000L)
            check(updated.live.single().amount==2000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun depositCutoffSeparatesLatePaymentFromUnconfirmedAndFuturePeriods()=runBlocking {
        open("cutoff-late").use {db->
            val dao=db.journal()
            val c=Contract("s",1,SAVINGS,"card","2026-01-30","2026-02-01",
                "30.01.2026 01.02.2026 10",calendar=365)
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Накопления","RUB",3650000,c.start))
            dao.saveContract(c)
            val first="2026-01-31"
            val later="2026-02-02"
            dao.settle("s",1,c.end,later,980,0,"По выписке")
            val paid=dao.ledger()
            val jan=c.depositCutoff(paid,first)
            check(jan.planned==2000L && jan.received==0L && jan.due==2000L && jan.future==1000L)
            val atEnd=c.depositCutoff(paid,c.end)
            check(atEnd.due==3000L && atEnd.future==0L && atEnd.atEnd==3650000L)
            val after=c.depositCutoff(paid,later)
            check(after==DepositCutoff(3650000,3000,980,1000,2000,0,980,null))
            check(after.variance== -20L && after.outstanding==2000L)
            check(c.depositCutoff(paid,"2026-12-31")==after && paid.live.single().wallet=="card")
            check(runCatching {c.depositCutoff(paid,"2026-01-29")}.isFailure)
            check(dao.ledger()==paid)
            dao.commit(requireNotNull(paid.payment("s",c.end)).edit(),true)
            val reopened=c.depositCutoff(dao.ledger(),later)
            check(reopened.received==0L && reopened.afterTerm==0L && reopened.due==3000L && reopened.variance==0L)
        }
    }

    @Test fun interestHistoryRetainsClosedDepositAndDoesNotCountItsReturn()=runBlocking {
        open("interest-history").use {db->
            val dao=db.journal()
            val c=Contract("s",1,DEPOSIT,"card","2026-01-30","2026-01-31",
                "30.01.2026 31.01.2026 10",calendar=365,capitalise=true)
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Вклад","RUB",3650000,c.start))
            dao.saveContract(c)
            dao.settle("s",1,c.end,"2026-02-02",2050,0,"По выписке")
            val paid=dao.ledger()
            val quote=c.closure(paid,"2026-02-02")
            dao.closeDeposit("s",1,quote.day,quote)
            val book=dao.ledger()
            check(book.wallets.single {it.id=="s"}.archived)
            check(book.depositTable("2026-01-29")==null)
            val due=requireNotNull(book.depositTable(c.end)).rows.single()
            check(due[2]==null && due[7]=="20.00" && due[11]==null)
            val row=requireNotNull(book.depositTable(quote.day)).rows.single()
            check(row[2]=="20.50" && row[7]=="20.00" && row[8]=="0.50")
            check(row[11]==paid.live.single().revision.document && book.live.size==2)
            check(dao.ledger()==book)
        }
    }

    @Test fun missingRatesAndInvalidBalanceDoNotHideOtherInterestOrConfirmedMoney()=runBlocking {
        open("interest-unknown").use {db->
            val dao=db.journal()
            val c=Contract("s",1,SAVINGS,"card","2026-01-30","2026-01-31",
                "30.01.2026 31.01.2026 10",calendar=365)
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Накопления","RUB",3650000,c.start))
            dao.saveContract(c)
            dao.settle("s",1,c.end,c.end,1980,0,"По выписке")
            val original=dao.ledger()
            val book=original.copy(wallets=original.wallets.map {if(it.id=="s") it.copy(opening=-1) else it}+
                listOf(Wallet("u","Без ставки","USD",10000,c.start),Wallet("z","Ноль","USD",0,c.start)),
                contracts=original.contracts+listOf(c.copy(wallet="u",terms=""),c.copy(wallet="z")))
            val rows=requireNotNull(book.depositTable(c.end)).rows
            check(rows.size==4)
            val blank=rows.single {it[14]=="u"}
            check(blank[2]==null && blank[7]==null && blank[3]=="USD")
            check(rows.single {it[14]=="z"}[7]=="0.00")
            val late=rows.single {it[14]=="s" && it[2]!=null}
            check(late[2]=="19.80" && late[8]=="-0.20" && late[10]==null && late[11]!=null)
            check(dao.ledger()==original)
        }
    }

    @Test fun capitalisedLatePaymentNeverAddsFurtherDaysOrDoubleCountsTheBalance()=runBlocking {
        open("cutoff-capital").use {db->
            val dao=db.journal()
            val c=Contract("s",1,DEPOSIT,"card","2026-01-30","2026-01-31",
                "30.01.2026 31.01.2026 10",calendar=365,capitalise=true)
            dao.setup(Profile(),legacyWallets[0],Wallet("s","Вклад","RUB",3650000,c.start))
            dao.saveContract(c)
            dao.settle("s",1,c.end,"2026-02-02",2050,0,"По выписке")
            val paid=dao.ledger()
            val before=c.depositCutoff(paid,"2026-02-01")
            check(before.balance==3650000L && before.due==2000L && before.atEnd==null)
            val after=c.depositCutoff(paid,"2026-02-02")
            check(after==DepositCutoff(3652050,2000,2050,2000,0,0,2050,null))
            check(after.variance==50L && c.depositCutoff(paid,"2026-03-01")==after)
            check(c.depositView(paid,c.end).atEnd==3652000L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun openingBasisPreviewFollowsFeesAndSpendingAcrossWallets()=runBlocking {
        open("opening-chain").use {db->
            val j=db.journal()
            val usd=legacyWallets[1].copy(opening=10000,openingRub=830000)
            j.setup(Profile(),legacyWallets[0],usd)
            j.addWallet(Wallet("eur","Евро","EUR",0,"2026-01-01"))
            val purchase=exchange().copy(amount="9300",day="2026-03-01")
            val transfer=Draft(kind=2,wallet="cash",target="eur",amount="40",received="32",fee="1",day="2026-03-02")
            val expense=Draft(kind=0,wallet="eur",amount="8",day="2026-03-02",label="Дорога")
            for(row in listOf(purchase,transfer,expense)) check(j.commit(row))
            val before=j.ledger()
            val seen=requireNotNull(j.reviewWalletChange("cash","Касса",false,850000,expected=usd))
            check(j.ledger()==before)
            check(seen.actions==listOf(expense.action,transfer.action))
            check(seen.lines.any {"Комиссия" in it && "88,00 ₽ → 89,00 ₽" in it})
            check(seen.lines.any {"Дорога" in it && "880,00 ₽ → 890,00 ₽" in it})
            check(seen.lines.count {"На конец журнала" in it}==2)
            check(j.reviewWalletChange("cash","Касса",false,850000,seen,usd)==null)
            val after=j.ledger()
            check(after.balances==before.balances && after.rows==before.rows)
            check(after.valuation.state["cash"]==CurrencyState(15900,1415100))
            check(after.valuation.state["eur"]==CurrencyState(2400,267000))
            check(after.wallets.single {it.id=="cash"}.name=="Касса")
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun staleOpeningReviewRejectsSameAmountRevisionAndWalletChanges()=runBlocking {
        open("opening-stale").use {db->
            val j=db.journal()
            val usd=legacyWallets[1].copy(opening=10000,openingRub=800000)
            j.setup(Profile(),legacyWallets[0],usd)
            val spend=Draft(kind=0,wallet="cash",amount="10",label="Обед")
            j.commit(spend)
            val first=requireNotNull(j.reviewWalletChange("cash","Архив",true,810000))
            val edit=j.history(spend.document).first().edit().copy(note="Уточнение")
            j.commit(edit)
            check(runCatching {j.reviewWalletChange("cash","Архив",true,810000,first)}.exceptionOrNull() is OpeningReviewChanged)
            val next=requireNotNull(j.reviewWalletChange("cash","Архив",true,810000))
            check(first.lines==next.lines && first.actions!=next.actions)
            check(runCatching {j.reviewWalletChange("cash","Архив",true,820000,next)}.exceptionOrNull() is OpeningReviewChanged)
            check(runCatching {j.reviewWalletChange("cash","Архив",false,810000,next)}.exceptionOrNull() is OpeningReviewChanged)
            check(j.wallets().single {it.id=="cash"}==usd)
            j.changeWallet("cash","Новое имя",false)
            check(runCatching {j.reviewWalletChange("cash","Архив",true,810000,next,usd)}.exceptionOrNull() is OpeningReviewChanged)
            check(j.wallets().single {it.id=="cash"}==usd.copy(name="Новое имя"))
        }
    }

    @Test fun unknownOpeningCostRemainsUnknownUntilApprovedAndStopsAtZero()=runBlocking {
        open("opening-reset").use {db->
            val j=db.journal()
            val usd=legacyWallets[1].copy(opening=300)
            j.setup(Profile(),legacyWallets[0],usd)
            val a=Draft(kind=0,wallet="cash",amount="1",label="Первый",day="2026-02-01")
            val b=a.copy(action="other",document="other",amount="2",label="Второй")
            val buy=exchange().copy(day="2026-02-02")
            val later=Draft(kind=0,wallet="cash",amount="5",label="Следующий",day="2026-02-03")
            for(row in listOf(a,b,buy,later)) j.commit(row)
            val preview=requireNotNull(j.reviewWalletChange("cash",usd.name,false,25001))
            check(preview.actions==listOf(b.action,a.action))
            check(preview.lines.any {"Первый" in it && "неизвестно → 83,34 ₽" in it})
            check(preview.lines.none {"Следующий" in it || "На конец журнала" in it})
            val old=j.ledger().valuation.costs
            check(old.getValue(a.document).rub==null)
            check(j.reviewWalletChange("cash",usd.name,false,25001,preview)==null)
            val now=j.ledger().valuation.costs
            check(now.getValue(b.document).rub==16667L)
            check(now[later.document]==old[later.document])
            check(j.reviewWalletChange("cash",usd.name,false,null)==null)
            check(j.wallets().single {it.id=="cash"}.openingRub==25001L)
        }
    }

    @Test fun openingRepricingSkipsCancelledOperationsAndNeverInventsCostForOverdraft()=runBlocking {
        open("opening-cancel").use {db->
            val j=db.journal()
            val usd=legacyWallets[1].copy(opening=200,openingRub=17000)
            j.setup(Profile(),legacyWallets[0],usd)
            val spend=Draft(kind=0,wallet="cash",amount="1",label="Отмена")
            j.commit(spend)
            j.commit(j.history(spend.document).single().edit(),true)
            val over=Draft(kind=0,wallet="cash",amount="3",label="Овердрафт")
            j.commit(over)
            val seen=requireNotNull(j.reviewWalletChange("cash",usd.name,false,17500))
            check(seen.actions.isEmpty() && seen.lines.none {"Отмена" in it})
            check(j.reviewWalletChange("cash",usd.name,false,17500,seen)==null)
            check(j.ledger().valuation.costs.getValue(over.document).rub==null)
            check(runCatching {j.reviewWalletChange("card","Карта",false,100)}.isFailure)
            check(runCatching {j.reviewWalletChange("cash","Наличные",false,0)}.isFailure)
        }
    }
}
