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
}
