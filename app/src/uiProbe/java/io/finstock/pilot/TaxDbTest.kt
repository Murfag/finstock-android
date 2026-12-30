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
class TaxDbTest {
    @Test fun taxesAreNotDoubleExpenses()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0].copy(opening=2000000))
            val day="2026-03-01"
            val tax=TaxBook(db)
            val h=TaxBill("a",1,true,regimes[0],"ИП","2026-01-01","2026-03-31","2026-04-15","Продажи",1200000,source="Пример")
            tax.record(h,emptyList())
            val second=h.copy(version=2,adjustment=1150000L,reason="Уточнение")
            tax.record(second,emptyList())
            tax.record(h.copy(id="p",regime=regimes[1],name="Патент"),emptyList())
            tax.record(h.copy(id="b",regime=regimes[3],business=false,name="Вклады"),emptyList())
            val first=SettlementInput("",day,300000,"card")
            tax.pay(first,mapOf("a" to 300000L))
            tax.pay(first.copy(amount=200000L),mapOf("a" to 200000L))
            val state=db.taxes()
            check(state.due(second)==650000L && state.book.balances.getValue("card")==1500000L)
            check(state.history.size==4 && state.latest.size==3 && state.latest.filter {it.business}.sumOf {it.total}==2350000L)
            check(runCatching {tax.pay(first,mapOf("a" to 100000L,"b" to 200000L))}.isFailure)
            check(runCatching {j.commit(state.book.live.first().edit(),true)}.isFailure)
            check(runCatching {tax.pay(first.copy(existing=state.book.live.last().revision.document),mapOf("a" to 300000L))}.isFailure)
            tax.pay(first.copy(amount=700000),mapOf("a" to 700000L))
            check(db.taxes().due(second)==-50000L)
        } finally {db.close()}
    }

    @Test fun personalWalletDualUseAndChangedSourceRequireReview()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val day="2026-03-01"
            val j=db.journal()
            j.setup(Profile(),Wallet("card","Личная","RUB",1000000,day,false))
            val cost=Draft(kind=0,wallet="card",day=day,business=true,amount="900",label="Доставка")
            val cash=Draft(kind=1,wallet="card",day=day,business=true,amount="1200",label="Зачисление")
            j.commit(cost)
            j.commit(cash)
            val h=TaxBill("a",1,true,regimes[0],"Пример",day,day,"2026-03-15","Товары",1000,source="По документу")
            val expense=TaxBasis("a",1,cost.document,1,90000,false,"Вне расчёта")
            val income=TaxBasis("a",1,cash.document,1,120000,true,"По выписке")
            val t=TaxBook(db)
            t.record(h,listOf(expense,income))
            val next=h.copy(id="b",regime=regimes[1],due="2026-04-04")
            t.record(next,listOf(income.copy(bill="b")))
            val state=db.taxes()
            val summary=state.summary(h)
            check(summary.expenses==0L && summary.excluded==90000L && summary.income==120000L)
            check(summary.overlaps==setOf(cash.document) && summary.unresolved.isEmpty())
            check(state.deadlines("2026-03-15").map {it.first}==listOf("Сегодня","2026-04"))
            check(state.deadlines("2026-03-16").first().first=="Срок прошёл")
            check(db.analytics().report(day,day,methods.first()).common.single().value==90000L)
            val old=j.ledger().live.single {it.revision.document==cash.document}
            j.commit(old.edit().copy(amount="1500"))
            val revised=db.taxes()
            check(revised.stale(h) && revised.summary(h).unresolved==setOf(cash.document))
            check(revised.summary(h).income==0L && revised.sources(h).contains(income))
        }
    }
}
