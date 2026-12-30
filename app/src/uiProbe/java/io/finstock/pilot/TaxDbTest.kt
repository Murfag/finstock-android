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
    @Test fun paymentBeforeRecognitionIsAnAdvanceAndLaterPaymentsDoNotLeakBack()=runBlocking {
        val context=RuntimeEnvironment.getApplication()
        Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val taxes=TaxBook(db)
            val bill=TaxBill("t",1,true,regimes[0],"Обязательство","2026-01-01","2026-03-31",
                "2026-04-10","Пример",50000L,source="Пример")
            taxes.record(bill,emptyList())
            taxes.pay(SettlementInput("","2026-02-28",12000L,"card"),mapOf("t" to 12000L))
            taxes.pay(SettlementInput("","2026-04-12",39000L,"card"),mapOf("t" to 39000L))
            val state=db.taxes()
            check(state.positions("2026-01-01","2026-02-27").isEmpty())
            val pre=state.positions("2026-02-01","2026-02-28").single()
            check(pre.opening==0L && pre.advance && pre.closing== -12000L && !pre.overdue)
            val march=state.positions("2026-03-01","2026-03-31").single()
            check(march.opening== -12000L && march.charge==50000L && march.paid==0L && march.closing==38000L)
            check(!state.positions("2026-04-01","2026-04-10").single().overdue)
            val late=state.positions("2026-04-01","2026-04-11").single()
            check(late.overdue && late.needsReview && late.figure().value==38000L)
            check(state.reviewFor(late.figure(),late.through).remaining.toLong()==38000L)
            val paid=state.positions("2026-04-01","2026-04-12").single()
            check(!paid.advance && !paid.overdue && paid.closing== -1000L)
            check(paid.lines("2026-04-01").map {it.value}==listOf(38000L,-39000L,-1000L))
            val controls=db.controlTotals().single {it.startsWith("Обязательство · ИП")}
            check("Переплата 10,00 ₽" in controls && "требует сверки" in controls)
            val before=db.exportAll()
            val probe=db.checkProfile(context,"2026-03-01","2026-04-11","FIFO")
            check(probe.alternativesMs.keys==methods.take(2).toSet() && db.exportAll()==before)
        }
    }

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

    @Test fun splitPaymentSeparatesProfilesAndKeepsOverpaymentOutOfOtherDebts()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        val db=Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build()
        val restored=Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0].copy(opening=2000000L))
            val tax=TaxBook(db)
            val a=TaxBill("a",1,true,regimes[0],"Первое","2026-01-01","2026-03-31","2026-04-15",
                "Тест",1200000L,source="Пример",confirmed=true)
            val patent=a.copy(id="p",name="Второе",regime=regimes[1],amount=300000L,due="2026-05-01")
            val local=a.copy(id="l",business=false,regime=regimes[3],name="Личное",amount=49000L,confirmed=false)
            for(b in listOf(a,patent,local)) tax.record(b,emptyList())
            tax.record(a.copy(version=2,adjustment=1150000L,reason="Сверка"),emptyList())
            val first=SettlementInput("","2026-04-01",850000L,"card")
            tax.pay(first,mapOf("a" to 500000L,"p" to 350000L))
            val state=db.taxes()
            check(state.cash.size==1 && state.book.balances.getValue("card")==1150000L)
            val before=state.calendar("2026-04-15",true,"")
            check(before.balance.toLong()==650000L && before.overpaid.toLong()==50000L)
            check(before.overdue.signum()==0 && before.next=="2026-04-15")
            check(state.calendar("2026-04-16",true,"2026-04").overdue.toLong()==650000L)
            check(state.calendar("2026-04-16",false,"").balance.toLong()==49000L)
            check(state.calendar("2026-04-16",null,"").unverified==1)
            val summary=db.analytics().report(a.start,a.end,methods.first())
            check(summary.before==0L && summary.net==-1450000L)
            tax.pay(first.copy(day="2026-04-16",amount=650000L),mapOf("a" to 650000L))
            val snapshot=Exchange.read(Exchange.write(db.exportAll()))
            restored.replace(restored.inspectFile(ctx,snapshot))
            val loaded=restored.taxes()
            val after=loaded.calendar("2026-04-17",true,"")
            check(after.balance.signum()==0 && after.next==null && after.overpaid.toLong()==50000L)
            val march=restored.analytics().report(a.start,a.end,methods.first())
            val charge=march.taxes.single {it.document=="a"}
            val firstReview=loaded.reviewFor(charge,a.end)
            check(firstReview.versions.map {it.total}==listOf(1150000L,1200000L))
            check(firstReview.paid.isEmpty() && firstReview.remaining.toLong()==1150000L)
            val split=loaded.businessPayments("2026-04-01".."2026-04-01")
            check(split.size==2 && split.sumKnown()==850000L && split.map {it.document}.distinct().size==1)
            check(loaded.reviewFor(split.first {it.taxBill=="a"},"2026-04-15").remaining.toLong()==650000L)
            check(loaded.reviewFor(split.first {it.taxBill=="p"},"2026-04-15").remaining.toLong()== -50000L)
            check(loaded.reviewFor(charge,"2026-04-16").remaining.signum()==0)
            check(loaded.chargeComponents(march.taxes).sumKnown()==1450000L)
            val marchBook=statementRows(restored.analytics(),a.start,a.end,methods.first())
            check(marchBook.sheets.none {it.name=="Платежи по налогам ИП"})
            val parts=marchBook.table("Состав начислений ИП").rows
            check(parts.filter {it[3]=="a"}.map {it[2]}==listOf("12000.00","-500.00"))
            check(parts.none {it[3]=="l"})
            val april=statementRows(restored.analytics(),"2026-04-01","2026-04-30",methods.first())
            val closing=april.table("Сверка налогов ИП").rows.filter {it[1]!!.startsWith("На конец")}
            check(closing.associate {it[3] to it[2]}==mapOf("a" to "0.00","p" to "-500.00"))
            check(loaded.positions("2026-04-01","2026-04-15").map {it.closing}==listOf(650000L,-50000L))
            check(april.table("Платежи по налогам ИП").rows.map {it[2]}==listOf("5000.00","3500.00","6500.00"))
            check(april.table("Налоги").rows.isEmpty())
            check(loaded.book.balances.getValue("card")==500000L)
            check(restored.analytics().report(a.start,"2026-04-30",methods.first()).net==-1450000L)
            check(taxBalanceLabel(0L)=="Оплачено")
        } finally {db.close();restored.close()}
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
            val row=db.analytics().report(day,day,methods.first()).taxes.single {it.document=="a"}
            val details=again.reviewFor(row,day)
            check(details.changed && details.basis?.unresolved==setOf(cash.document))
            check(details.basis?.excluded==90000L && details.versions.size==2)
            check(again.stale(replacement) && again.due(replacement)==850L)
            check(again.sources(h).contains(income) && again.history.single {it.id==h.id && it.version==1}.total==1000L)
            check(again.latest.single {it.id==h.id}.reason=="Уточнение")
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }
}
