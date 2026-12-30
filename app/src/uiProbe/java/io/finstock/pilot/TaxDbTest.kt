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
    @Test fun retainProfileHistoryAndRejectInvalidAssignmentBeforeWriting()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val target=fresh()
        try {
            db.journal().setup(Profile(),legacyWallets[0])
            val tax=TaxBook(db)
            val a=TaxScope("retail",1,true,regimes[0],"Продажи","2026-01-01","2026-12-31","Тест")
            val b=a.copy(id="care",regime=regimes[1],direction="Услуги")
            val c=a.copy(id="home",business=false,regime=regimes[3],direction="Вклады")
            for(x in listOf(a,b,c)) tax.saveScope(x)
            check(runCatching {tax.saveScope(a.copy(id="a2",direction="продажи",start=a.end))}.isFailure)
            check(runCatching {tax.saveScope(a.copy(version=3))}.isFailure)
            val h=TaxBill("a",1,true,regimes[0],"Период",a.start,"2026-03-31","2026-04-15","Продажи",1200000,source="Пример",confirmed=true)
            check(runCatching {tax.record(h,emptyList(),b)}.isFailure)
            check(runCatching {tax.record(h.copy(start="2025-12-31"),emptyList(),a)}.isFailure)
            check(runCatching {tax.record(h,emptyList(),c)}.isFailure)
            tax.record(h,emptyList(),a)
            val revised=a.copy(version=2,end="2026-10-31",source="Новый документ")
            tax.saveScope(revised)
            val model=db.analytics()
            check(model.tax.book===model.book && model.tax.stale(h))
            check(model.report(h.start,h.end,methods.first()).adjustments==1)
            val updated=h.copy(version=2,reason="Сверено")
            check(runCatching {tax.record(updated,emptyList(),a)}.isFailure)
            tax.record(updated,emptyList(),revised)
            val file=db.exportAll()
            target.replace(target.inspect(Exchange.read(Exchange.write(file))))
            val state=target.taxes()
            check(state.currentScopes.size==3 && state.history.size==2 && !state.stale(updated))
            check(state.scope(h)==a && state.scope(updated)==revised && state.book.live.isEmpty())
            val invalid=file.copy(sheets=file.sheets.map {t->
                if(t.name!="TaxBinding") t else t.copy(rows=t.rows.map {row->
                    row.toMutableList().apply {set(t.columns.indexOf("scope"),"home")}
                })
            })
            check(runCatching {target.inspect(invalid)}.exceptionOrNull() is ImportIssue)
            check(target.exportAll()==file)
        } finally {db.close();target.close()}
    }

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
            val current=income.copy(version=2,revision=2,amount=150000L,reason="Новая выписка")
            val replacement=h.copy(version=2,adjustment=850L,reason="Уточнение")
            val change=listOf(expense.copy(version=2),current)
            val trial=revised.preview(replacement,change)
            check(trial.income==150000L && trial.excluded==90000L && trial.unresolved.isEmpty())
            check(revised.preview(replacement,listOf(current.copy(amount=150001L))).unresolved==setOf(cash.document))
            check(revised.preview(replacement.copy(start="2026-03-02"),change).unresolved.size==2)
            check(revised.history.none {it.version==2})
            t.record(replacement,change)
            j.commit(j.ledger().live.single {it.revision.document==cash.document}.edit().copy(amount="1600"))
            val again=db.taxes()
            check(again.stale(replacement) && again.due(replacement)==850L)
            check(again.sources(h).contains(income) && again.history.single {it.id==h.id && it.version==1}.total==1000L)
            check(again.latest.single {it.id==h.id}.reason=="Уточнение")
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }
}
