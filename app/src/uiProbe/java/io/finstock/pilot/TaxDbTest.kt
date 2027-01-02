package io.finstock.pilot

import androidx.room.Room
import java.time.LocalDate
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
    // Isolated controls only. Neither rates nor this registry are shipped.
    private val sampleScope=TaxScope("profile",1,true,regimes.first(),"Пример","2025-01-01","2025-12-31","Учебный профиль")
    private fun exampleRule(id:String,month:Int):AnnualRule {
        val from=LocalDate.of(2026,month,1)
        return AnnualRule(id,2025,sampleScope.direction,sampleScope.source,
            "https://www.nalog.gov.ru/rn77/taxation/taxes/usn/","Только тест","Без авансов",
            from.plusMonths(1).minusDays(1),1500,100,"test-only",listOf(
                RuleControl(100000,0,15000,RuleTrace(100000,15000,1000)),
                RuleControl(100000,99000,1000,RuleTrace(1000,200,1000))),from)
    }

    private suspend fun withDatedRecords(test:suspend (PilotDb,PilotDb,RuleBook,TaxBill,TaxBill)->Unit) {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val copy=fresh()
        try {
            val scope=sampleScope
            val rules=RuleBook(listOf(exampleRule("jan",1),exampleRule("feb",2)))
            var date=LocalDate.of(2026,1,15)
            val book=TaxBook(db,rules) {date}
            val day="2025-12-15"
            val j=db.journal()
            j.setup(Profile(),Wallet("card","Учебная карта","RUB",1000000,day,false))
            val cash=Draft(kind=1,wallet="card",day=day,business=true,amount="1000",label="Услуга")
            val cost=Draft(kind=0,wallet="card",day=day,business=true,amount="200",label="Сырьё")
            check(j.commit(cash) && j.commit(cost))
            book.saveScope(scope)
            val first=TaxBill("a",1,true,scope.regime,"Тест",scope.start,scope.end,"2026-04-01",
                scope.direction,12000L,source="Контроль",changed=date.toString(),rule="jan",
                adjustment=11000L,reason="Документ")
            val lines=listOf(TaxBasis("a",1,cash.document,1,100000,true,"Оплата"),
                TaxBasis("a",1,cost.document,1,20000,true,"Сырьё"))
            check(runCatching {TaxBook(db).record(first,lines,scope)}.isFailure)
            check(runCatching {book.record(first.copy(changed="2026-01-14"),lines,scope)}.isFailure)
            check(db.taxes().history.isEmpty())
            book.record(first,lines,scope)
            book.pay(SettlementInput("","2026-01-16",5000,"card"),mapOf(first.id to 5000L))
            check(db.taxes().due(first)==6000L)
            check(j.commit(j.history(cost.document).first().edit().copy(amount="990")))
            date=LocalDate.of(2026,2,15)
            val second=first.copy(version=2,rule="feb",changed=date.toString(),amount=1000L,
                adjustment=null,reason="Исправлен расход")
            val revised=listOf(lines.first().copy(version=2),lines.last().copy(version=2,revision=2,amount=99000L))
            check(runCatching {book.record(second.copy(rule="jan"),revised,scope)}.isFailure)
            check(runCatching {book.record(second.copy(amount=200L),revised,scope)}.isFailure)
            check(runCatching {book.record(second,lines.map {it.copy(version=2)},scope)}.isFailure)
            val state=db.taxes()
            check(state.history.single()==first && state.stale(first))
            book.recordReviewed(second,revised,scope,null,state.revisionReview(second,revised))
            date=LocalDate.of(2026,3,1)
            check(rules.available(scope,second,db.taxes().summary(second),date)==null)
            test(db,copy,rules,first,second)
        } finally {copy.close();db.close()}
    }

    @Test fun partialDecisionsSeparateIncomeExpensesExclusionsAndOtherBillsAfterRestore()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val copy=fresh()
        try {
            val j=db.journal()
            val day="2025-03-19"
            j.setup(Profile(),Wallet("card","Личная","RUB",500000,day,false))
            val cost=Draft(kind=0,wallet="card",day=day,business=true,amount="900",label="Тара")
            val income=Draft(kind=1,wallet="card",day=day,business=true,amount="112,35",label="Выручка")
            val skipped=Draft(kind=0,wallet="card",day=day,business=true,amount="25",label="Доставка")
            val whole=Draft(kind=0,wallet="card",day=day,business=true,amount="7",label="Связь")
            for(row in listOf(cost,income,skipped,whole)) check(j.commit(row))
            val bill=TaxBill("a",1,true,regimes[0],"Учебное",day,day,day,"Торговля",1500L,source="Документ")
            val lines=listOf(TaxBasis("a",1,cost.document,1,50000,true,"Отнесено"),
                TaxBasis("a",1,income.document,1,10010,false,"Отдельная часть"),
                TaxBasis("a",1,whole.document,1,700,false,"Вся сумма"))
            val book=TaxBook(db)
            book.record(bill,lines)
            book.record(bill.copy(id="b"),listOf(lines.first().copy(bill="b",amount=30000)))
            val before=db.exportAll()
            copy.replace(copy.inspect(Exchange.read(Exchange.write(before))))
            for(target in listOf(db,copy)) {
                val s=target.taxes()
                val parts=s.partialEvidence(bill,s.sources(bill))
                check(parts.ids==setOf(cost.document,income.document))
                check(parts.income==1225L.toBigInteger() && parts.expenses==40000L.toBigInteger())
                check(parts.rows.single {it.source.revision.kind==0}.full==90000L)
                check(s.sharedEvidence(bill,lines).single().difference==(-10000L).toBigInteger())
                check(s.summary(bill).expenses==50000L && s.summary(bill).excluded==10710L)
                val rest=unselectedSources(s.sourceRows(day,day),true,lines.map {it.document}.toSet())
                check(rest.documents==setOf(skipped.document) && s.due(bill)==1500L)
                check(target.exportAll().sheets==before.sheets)
            }
        } finally {copy.close();db.close()}
    }

    @Test fun partialReviewSkipsObsoleteInvalidAndVoidedDecisionsUntilRechecked()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val day="2025-04-01"
            val tx=Draft(kind=0,wallet="card",day=day,business=true,amount="75",label="Тара")
            check(j.commit(tx))
            val h=TaxBill("a",1,true,regimes[0],"Контроль",day,day,day,"Услуги",1200L,source="Пример")
            val line=TaxBasis("a",1,tx.document,1,2000,true,"Часть")
            TaxBook(db).record(h,listOf(line))
            val first=db.taxes()
            fun parts(item:TaxBasis)=first.partialEvidence(h,listOf(item))
            check(parts(line).expenses.toLong()==5500L)
            check(parts(line.copy(amount=0,included=false)).expenses.toLong()==7500L)
            for(n in listOf(-1L,0L,7500L,7501L)) check(parts(line.copy(amount=n)).rows.isEmpty())
            check(first.partialEvidence(h.copy(start="2025-04-02",end="2025-04-02"),listOf(line)).rows.isEmpty())
            check(j.commit(j.history(tx.document).first().edit().copy(amount="85")))
            val next=db.taxes()
            check(next.partialEvidence(h,listOf(line)).rows.isEmpty() && next.stale(h))
            val revised=line.copy(revision=2,version=2)
            check(next.partialEvidence(h.copy(version=2),listOf(revised)).expenses.toLong()==6500L)
            check(j.commit(j.history(tx.document).first().edit(),cancel=true))
            check(db.taxes().partialEvidence(h.copy(version=2),listOf(revised)).rows.isEmpty())
        }
    }

    @Test fun firstConfirmedBillRejectsLateIncomeButIgnoresOtherPeriodsAndPurposes()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val day="2025-04-01"
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val bill=TaxBill("a",1,true,regimes[0],"Контроль",day,day,day,"Торговля",5000L,
                source="Документ",confirmed=true)
            val book=TaxBook(db)
            val initial=db.taxes().revisionReview(bill,emptyList())
            val late=Draft(kind=1,wallet="card",day=day,amount="200",business=true,label="Поступление")
            check(j.commit(late))
            val before=db.exportAll()
            check(runCatching {book.recordReviewed(bill,emptyList(),null,null,initial)}.exceptionOrNull() is AdjustmentChanged)
            check(db.exportAll().sheets==before.sheets && db.taxes().history.isEmpty())
            val fresh=db.taxes().revisionReview(bill,emptyList())
            check(fresh.unselectedVersions==mapOf(late.document to 1))
            check(j.commit(Draft(kind=0,wallet="card",day=day,amount="10",business=false,label="Личное")))
            check(j.commit(Draft(kind=1,wallet="card",day="2025-04-02",amount="10",business=true,label="Позже")))
            book.recordReviewed(bill,emptyList(),null,null,fresh)
            check(db.taxes().latest.single()==bill && db.taxes().due(bill)==5000L)
        }
    }

    @Test fun closedPeriodRechecksOmittedRevisionsEvenWhenTotalsMatch()=runBlocking {
        withDatedRecords {db,_,rules,_,second->
            val j=db.journal()
            val skipped=Draft(kind=0,wallet="card",day=second.end,amount="35",business=true,label="Склад")
            check(j.commit(skipped))
            val book=TaxBook(db,rules) {LocalDate.parse(second.changed)}
            val next=second.copy(version=3,reason="Проверка периода")
            val old=db.taxes()
            val lines=old.sources(second).map {it.copy(version=3)}
            val checked=old.revisionReview(next,lines)
            check(checked.unselectedVersions==mapOf(skipped.document to 1))
            check(j.commit(j.history(skipped.document).first().edit().copy(title="Уточнение")))
            val changed=db.taxes()
            val fresh=changed.revisionReview(next,lines)
            check(fresh.unselectedVersions==mapOf(skipped.document to 2))
            check(old.summary(second)==changed.summary(second))
            val before=db.exportAll()
            check(runCatching {book.recordReviewed(next,lines,old.scope(second),null,checked)}.exceptionOrNull() is AdjustmentChanged)
            check(db.exportAll().sheets==before.sheets)
            book.recordReviewed(next,lines,changed.scope(second),null,fresh)
            val saved=db.taxes()
            check(saved.latest.single()==next && saved.history.size==3 && saved.payments==old.payments)
            check(saved.due(next)== -4000L && saved.sources(next).none {it.document==skipped.document})
        }
    }

    @Test fun datedRuleRevisionReplaysAfterExpiryAndKeepsOnePayment()=runBlocking {
        withDatedRecords {db,copy,rules,first,second->
            val snapshot=db.exportAll()
            val code=JournalBackup.recoveryCode()
            val file=FullBackup.open(FullBackup.seal(snapshot,code),code)
            val preview=copy.inspectWithRules(file,rules)
            copy.replaceWithRules(preview,rules)
            for(target in listOf(db,copy)) {
                val state=target.taxes()
                val comparison=target.taxDao().compareEvidence(state,second,rules)
                val before=requireNotNull(comparison.before)
                check(before.bill==first && before.calculation==RuleTrace(80000,12000,1000))
                check(comparison.after.bill==second && comparison.after.calculation==RuleTrace(1000,200,1000))
                check(first.monthChanges(second).single().profitDelta==10000L)
                check(state.payments.single().amount==5000L && state.due(second)== -4000L)
                check(state.stale(first) && !state.stale(second))
            }
            check(copy.exportAll().sheets==snapshot.sheets)
        }
    }

    @Test fun importRejectsSwappedRuleDateAndRevalidatesPreviewOnApply()=runBlocking {
        withDatedRecords {db,copy,rules,_,_->
            val file=Exchange.read(Exchange.write(db.exportAll()))
            val original=copy.exportAll()
            val preview=copy.inspectWithRules(file,rules)
            check(runCatching {copy.inspect(file)}.exceptionOrNull() is ImportIssue)
            check(runCatching {copy.replace(preview)}.exceptionOrNull() is ImportIssue)
            check(copy.exportAll().sheets==original.sheets)
            for((field,value) in listOf("changed" to "2025-12-31","changed" to "2026-02-01","rule" to "feb")) {
                val bad=file.copy(sheets=file.sheets.map {t->
                    if(t.name!="TaxBill") t else t.copy(rows=t.rows.map {row->
                        if(row[t.columns.indexOf("rule")]!="jan") row else
                            row.toMutableList().apply {set(t.columns.indexOf(field),value)}
                    })
                })
                check(bad!=file)
                val problem=runCatching {copy.inspectWithRules(bad,rules)}.exceptionOrNull()
                check(problem is ImportIssue && "TaxBill" in problem.detail)
                check(copy.exportAll().sheets==original.sheets)
            }
            copy.replaceWithRules(preview,rules)
            check(copy.inspectWithRules(file,rules).same)
        }
    }

    @Test fun redistributePaymentOnceWithoutRepostingAndRestoreHistory()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val copy=fresh()
        try {
            val day="2026-03-31"
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val tax=TaxBook(db)
            val a=TaxBill("a",1,true,regimes.first(),"Первый",day,day,day,"",6000L,source="Документ")
            val b=a.copy(id="b",name="Второй",amount=4000L)
            tax.record(a,emptyList())
            tax.record(b,emptyList())
            val parts=mapOf("a" to 6000L,"b" to 4000L)
            tax.pay(SettlementInput("",day,10000L,"card"),parts)
            val initial=db.taxes()
            val tx=initial.book.live.single()
            val doc=tx.revision.document
            val move=initial.allocationReview(doc,mapOf("b" to 10000L),"Перенос")
            check(move.lines.map {it.dueAfter}==listOf(6000L,-6000L))
            db.reallocateTaxPayment(move)
            val moved=db.taxes()
            check(moved.payments.single()==TaxPayment(doc,"b",10000L))
            check(moved.due(a)==6000L && moved.due(b)== -6000L && j.journalTaxes(doc).locked)
            check(runCatching {db.reallocateTaxPayment(move)}.exceptionOrNull() is TaxPaymentChanged)
            db.reallocateTaxPayment(moved.allocationReview(doc,parts,"Возврат"))
            check(runCatching {db.reallocateTaxPayment(move)}.exceptionOrNull() is TaxPaymentChanged)
            val s=db.taxes()
            check(s.allocationChanges.size==4 && s.book.live.single()==tx && s.due(a)==0L && s.due(b)==0L)
            check(s.book.balances==initial.book.balances && j.history(doc).size==1)
            val snapshot=db.exportAll()
            val code=JournalBackup.recoveryCode()
            val file=FullBackup.open(FullBackup.seal(snapshot,code),code)
            check(file==snapshot)
            copy.replace(copy.inspect(file))
            check(copy.taxes().allocationChanges==s.allocationChanges)
            check(copy.inspect(Exchange.read(Exchange.write(snapshot))).same)
        } finally {db.close();copy.close()}
    }

    @Test fun paymentCorrectionChecksOwnerAmountAndConcurrentChanges()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val day="2026-03-31"
            db.journal().setup(Profile(),legacyWallets[0])
            val tax=TaxBook(db)
            val h=TaxBill("a",1,true,regimes.first(),"Первый",day,day,day,"",6000L,source="Справка")
            val b=h.copy(id="b",name="Второй")
            tax.record(h,emptyList())
            tax.record(b,emptyList())
            tax.record(h.copy(id="home",business=false,regime=regimes[3]),emptyList())
            tax.pay(SettlementInput("",day,6000L,"card"),mapOf("a" to 6000L))
            val state=db.taxes()
            val doc=state.payments.single().document
            val next=mapOf("b" to 6000L)
            fun invalid(parts:Map<String,Long>,reason:String="Сверка") {
                check(runCatching {state.allocationReview(doc,parts,reason)}.isFailure)
            }
            invalid(mapOf("a" to 6000L))
            invalid(mapOf("home" to 6000L))
            invalid(mapOf("b" to 5999L))
            invalid(mapOf("b" to 6001L))
            invalid(mapOf("b" to 6001L,"a" to -1L))
            invalid(mapOf("a" to Long.MAX_VALUE,"b" to 1L))
            invalid(next," ")
            invalid(next,"x".repeat(257))
            val seen=state.allocationReview(doc,next,"Сверка")
            tax.record(b.copy(version=2,amount=5900L,reason="Уточнение"),emptyList())
            check(runCatching {db.reallocateTaxPayment(seen)}.exceptionOrNull() is TaxPaymentChanged)
            val latest=db.taxes().allocationReview(doc,next,"Сверка")
            tax.pay(SettlementInput("",day,300L,"card"),mapOf("b" to 300L))
            val baseline=db.exportAll()
            check(runCatching {db.reallocateTaxPayment(latest)}.exceptionOrNull() is TaxPaymentChanged)
            check(db.exportAll()==baseline)
        } finally {db.close()}
    }

    @Test fun rejectBrokenAllocationHistoryBeforeReplacingDatabase()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val day="2026-03-31"
            db.journal().setup(Profile(),legacyWallets[0])
            val tax=TaxBook(db)
            val a=TaxBill("a",1,true,regimes.first(),"Первый",day,day,day,"",6000L,source="Справка")
            tax.record(a,emptyList())
            tax.record(a.copy(id="b"),emptyList())
            tax.pay(SettlementInput("",day,6000L,"card"),mapOf("a" to 6000L))
            val doc=db.taxes().payments.single().document
            db.reallocateTaxPayment(db.taxes().allocationReview(doc,mapOf("b" to 6000L),"Сверка"))
            db.reallocateTaxPayment(db.taxes().allocationReview(doc,mapOf("a" to 3000L,"b" to 3000L),"Уточнение"))
            val original=db.exportAll()
            suspend fun reject(column:String,change:(String,String,String)->String) {
                val file=original.copy(sheets=original.sheets.map {t->
                    if(t.name!="TaxAllocationChange") t else t.copy(rows=t.rows.map {r->
                        val i=t.columns.indexOf(column)
                        r.toMutableList().apply {set(i,change(r[1]!!,r[2]!!,r[i]!!))}
                    })
                })
                val error=runCatching {db.inspect(file)}.exceptionOrNull()
                check(error is ImportIssue && "TaxAllocationChange" in error.detail)
            }
            reject("version") {v,_,_->if(v=="2") "3" else v}
            reject("billVersion") {_,_,_->"9"}
            reject("reason") {_,_,_->" "}
            reject("changed") {_,_,_->"2026-02-31"}
            reject("nextAmount") {v,b,x->if(v=="1") x else if(b=="a") "2000" else "4000"}
            reject("priorAmount") {v,b,x->if(v=="1") x else if(b=="a") "6000" else "0"}
            reject("priorAmount") {_,_,_->"1"}
            check(db.exportAll()==original)
        } finally {db.close()}
    }

    @Test fun journalTaxWarningUsesCurrentDecisionsAndRejectsChangedPaymentsBeforeEdit()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val copy=fresh()
        try {
            val day="2026-03-31"
            val j=db.journal()
            val tax=TaxBook(db)
            j.setup(Profile(),legacyWallets[0])
            val cost=Draft(kind=0,day=day,wallet="card",amount="900",business=true,label="Доставка")
            j.commit(cost)
            val unlinked=j.journalTaxes(cost.document)
            val edit=j.history(cost.document).single().edit().copy(day="2026-04-01",amount="100+50")
            val h=TaxBill("a",1,true,regimes.first(),"Первый",day,day,day,"",6000L,source="Основание",confirmed=true)
            val other=h.copy(id="b",name="Второй")
            val a=TaxBasis("a",1,cost.document,1,40000L,true,"Доля")
            val b=a.copy(bill="b",amount=50000L,included=false,reason="Вне расчёта")
            tax.record(h,listOf(a))
            tax.record(other,listOf(b))
            check(runCatching {j.commitSourceChange(edit,false,unlinked)}.exceptionOrNull() is TaxJournalChanged)
            val two=j.journalTaxes(cost.document)
            check(two.links.map {it.selectedIncluded}==listOf(true,false) && !two.locked)
            val warnings=two.impact(edit,false,j.ledger())
            check(warnings.count {it.contains("вне периода")}==2)
            check(warnings.count {it.contains("меньше выбранной части")}==2)
            check(warnings.any {it.startsWith("Исключено")} && warnings.any {it.startsWith("Включено")})
            tax.record(other.copy(version=2,reason="Больше не относится"),emptyList())
            check(runCatching {j.commitSourceChange(edit,false,two)}.exceptionOrNull() is TaxJournalChanged)
            val one=j.journalTaxes(cost.document)
            check(one.links.single().bill.id==h.id)
            tax.pay(SettlementInput("",day,3000L,"card"),mapOf("a" to 3000L))
            val snapshot=db.exportAll()
            check(runCatching {j.commitSourceChange(edit,false,one)}.exceptionOrNull() is TaxJournalChanged)
            check(db.exportAll()==snapshot)
            val current=j.reviewSourceChange(edit,false)
            check(current.periods.single().bill.id=="b" && current.periods.single().after==null)
            check(current.links.single().paidTotal==3000L)
            check(j.commitSourceChange(edit,false,current))
            val state=db.taxes()
            check(state.stale(h) && !state.stale(state.latest.single {it.id=="b"}))
            check(state.summary(h).unresolved==setOf(cost.document) && state.paid("a")==3000L)
            check(state.due(h)==3000L && state.sources(h).single()==a)
            copy.replace(copy.inspect(Exchange.read(Exchange.write(db.exportAll()))))
            val after=copy.journal().journalTaxes(cost.document)
            check(after.links==current.links && after.periods.isEmpty() && after.details(2,false).any {it.contains("Требуется сверка")})
            val cancel=copy.journal().history(cost.document).first().edit()
            check(after.impact(cancel,true,copy.journal().ledger()).any {it.contains("После отмены")})
            check(copy.journal().commitSourceChange(cancel,true,after))
            check(copy.taxes().due(h)==3000L && copy.taxes().sources(h).single()==a)
            check(copy.inspect(Exchange.read(Exchange.write(copy.exportAll()))).same)
        } finally {copy.close();db.close()}
    }

    @Test fun journalShowsBothPaymentSharesAndBlocksStaleCancellation()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val day="2026-03-31"
            val j=db.journal()
            val tax=TaxBook(db)
            j.setup(Profile(),legacyWallets[0])
            val debit=Draft(kind=0,day=day,wallet="card",amount="100",business=true,label="Взносы")
            j.commit(debit)
            val h=TaxBill("a",1,true,regimes.first(),"Первый",day,day,day,"",6000L,source="Учебное")
            tax.record(h,listOf(TaxBasis("a",1,debit.document,1,10000L,false,"Не включать")))
            tax.record(h.copy(id="b",name="Второй",amount=4000L),emptyList())
            val before=j.journalTaxes(debit.document)
            val cancel=j.history(debit.document).single().edit()
            tax.pay(SettlementInput("",day,10000L,"card",existing=debit.document),mapOf("a" to 6000L,"b" to 4000L))
            val snapshot=db.exportAll()
            val linked=j.journalTaxes(debit.document)
            check(linked.locked && linked.links.map {it.allocated}==listOf(6000L,4000L))
            check(linked.links.map {it.selectedIncluded}==listOf(false,null))
            check(linked.details(1,false).count {it.contains("зачтено")}==2)
            check(runCatching {j.commitSourceChange(cancel,true,before)}.exceptionOrNull() is TaxJournalChanged)
            check(runCatching {j.commitSourceChange(cancel,true,linked)}.exceptionOrNull() is TaxJournalChanged)
            check(db.exportAll()==snapshot && j.ledger().live.size==1)
        }
    }

    @Test fun journalExpensePaysTwoTaxesOnceAndSurvivesRestore()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val copy=fresh()
        try {
            val day="2026-03-31"
            val book=TaxBook(db)
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val bill=TaxBill("a",1,true,regimes.first(),"Первый",day,day,day,"",6000L,source="Основание")
            book.record(bill,emptyList())
            book.record(bill.copy(id="b",name="Второй",amount=4000L),emptyList())
            val input=SettlementInput("",day,10000L,"card")
            val parts=mapOf("a" to 6000L,"b" to 4000L)
            suspend fun lookup()=TaxPaymentIndex(db.taxes(),db.taxDao().linkedExpenses())
            val before=lookup().review(input,parts)
            check(!before.needsConfirmation)
            val expense=Draft(kind=0,day=day,wallet="card",amount="100",business=true,label="Оплата")
            check(j.commit(expense))
            val snapshot=db.exportAll()
            check(runCatching {book.payReviewed(before,false)}.exceptionOrNull() is TaxPaymentChanged)
            check(runCatching {book.pay(input,parts)}.exceptionOrNull() is TaxPaymentChanged)
            val warning=lookup().review(input,parts)
            check(warning.needsConfirmation && warning.matches.single().use==ExpenseUse.FREE)
            check(runCatching {book.payReviewed(warning,false)}.isFailure)
            check(snapshot==db.exportAll())
            val bind=lookup().review(input.copy(existing=expense.document),parts)
            check(!bind.needsConfirmation)
            book.payReviewed(bind,false)
            check(runCatching {book.payReviewed(bind,false)}.isFailure)
            check(lookup().review(input,parts).matches.single().use==ExpenseUse.TAX)
            check(lookup().available(true).isEmpty())
            copy.replace(copy.inspect(Exchange.read(Exchange.write(db.exportAll()))))
            for(d in listOf(db,copy)) {
                val s=d.taxes()
                check(s.payments.size==2 && s.payments.all {it.document==expense.document})
                check(s.latest.all {s.due(it)==0L} && s.book.live.size==1)
                check(s.book.balances["card"]==990000L)
                val report=d.analytics().report(day,day,methods.first())
                check(report.before==0L && report.net== -10000L)
            }
        } finally {copy.close();db.close()}
    }

    @Test fun separateTaxDebitRequiresUnchangedRowsAndAllocation()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val day="2026-02-01"
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0],Wallet("b","Банк","RUB",50000L,day))
            val tax=TaxBook(db)
            val h=TaxBill("a",1,true,regimes.first(),"Взнос",day,day,day,"",50000L,source="Пример")
            tax.record(h,emptyList())
            val parts=mapOf("a" to 10000L)
            val p=SettlementInput("",day,10000L,"card")
            suspend fun lookup()=TaxPaymentIndex(db.taxes(),db.taxDao().linkedExpenses())
            suspend fun expense(wallet:String="card",date:String=day,business:Boolean=true):String {
                val row=Draft(kind=0,day=date,wallet=wallet,amount="100",business=business,label="Расход")
                check(j.commit(row))
                return row.document
            }
            val other=expense(wallet="b")
            expense(date="2026-02-02")
            val cancelled=expense()
            check(j.commit(j.history(cancelled).first().edit(),true))
            check(lookup().review(p,parts).matches.isEmpty())
            val existing=expense()
            val stale=lookup().review(p,parts)
            val bind=lookup().review(p.copy(existing=existing),parts)
            j.link(other,existing)
            check(runCatching {tax.payReviewed(stale,true)}.exceptionOrNull() is TaxPaymentChanged)
            check(runCatching {tax.payReviewed(bind,false)}.exceptionOrNull() is TaxPaymentChanged)
            expense(business=false)
            val seen=lookup().review(p,parts)
            check(seen.matches.map {it.use}.toSet()==setOf(ExpenseUse.LINKED,ExpenseUse.OTHER_OWNER))
            tax.pay(p.copy(day="2026-02-03",amount=100L),mapOf("a" to 100L))
            val before=db.exportAll()
            check(runCatching {tax.payReviewed(seen,true)}.exceptionOrNull() is TaxPaymentChanged)
            check(before==db.exportAll())
            val accepted=lookup().review(p,parts)
            tax.payReviewed(accepted,true)
            check(db.taxes().paid("a")==10100L)
            check(runCatching {tax.payReviewed(accepted,true)}.exceptionOrNull() is TaxPaymentChanged)
            check(db.taxes().paid("a")==10100L)
        } finally {db.close()}
    }

    @Test fun movingBillAcrossYearsMatchesMonthlyProfitAndRejectsChangedPayments()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val restored=fresh()
        try {
            val first=TaxBill("bill",1,true,regimes[0],"Пример","2025-12-01","2025-12-31",
                "2026-02-08","Продажи",18000L,adjustment=15000L,reason="Уточнение",source="Справка")
            val second=first.copy(version=2,start="2026-01-01",end="2026-01-31",amount=10000L,
                adjustment=null,reason="Перенос и снятие корректировки")
            val tax=TaxBook(db)
            db.journal().setup(Profile(),Wallet("card","Карта","RUB",100000,first.start))
            tax.record(first,emptyList())
            val expected=first.monthChanges(second)
            check(expected==listOf(TaxMonthChange("2025-12",15000,0),TaxMonthChange("2026-01",0,10000)))
            val examined=requireNotNull(db.taxes().revisionReview(second,emptyList()))
            tax.pay(SettlementInput("",second.start,4000L,"card"),mapOf(first.id to 4000L))
            val stale=db.exportAll()
            check(runCatching {tax.recordReviewed(second,emptyList(),null,null,examined)}.exceptionOrNull() is AdjustmentChanged)
            check(stale==db.exportAll())
            val before=db.analytics()
            val accepted=requireNotNull(db.taxes().revisionReview(second,emptyList()))
            tax.recordReviewed(second,emptyList(),null,null,accepted)
            restored.replace(restored.inspect(Exchange.read(Exchange.write(db.exportAll()))))
            val after=restored.analytics()
            for(method in methods) {
                for((i,bill) in listOf(first,second).withIndex()) {
                    val old=before.report(bill.start,bill.end,method)
                    val next=after.report(bill.start,bill.end,method)
                    check(old.before==next.before && old.before==0L)
                    check(requireNotNull(next.net)-requireNotNull(old.net)==expected[i].profitDelta)
                    check(requireNotNull(next.personal)-requireNotNull(old.personal)==expected[i].profitDelta)
                }
                check(after.report(first.start,second.end,method).net== -10000L)
            }
            val state=restored.taxes()
            check(state.latest.single()==second && state.history.last()==first)
            check(state.paid(first.id)==4000L && state.due(second)==6000L)
            check(state.book.balances["card"]==96000L && state.book.live.size==1)
        } finally {restored.close();db.close()}
    }

    @Test fun sameMonthRevisionsUseTheNetChangeAndExcludePersonalTaxes() {
        val h=TaxBill("b",1,true,regimes[1],"Тест","2024-02-01","2024-02-28",
            "2024-03-01","",10000L,source="Основание")
        val later=h.copy(version=2,end="2024-02-29",amount=8000L,adjustment=7000L)
        check(h.monthChanges(later).single()==TaxMonthChange("2024-02",10000,7000))
        check(h.monthChanges(h.copy(version=2,due="2024-04-01")).single().profitDelta==0L)
        check(h.monthChanges(h.copy(version=2,end="2024-03-01")).map {it.profitDelta}==listOf(10000L,-10000L))
        val personal=h.copy(regime=regimes[3],business=false)
        check(personal.monthChanges(personal.copy(version=2,amount=12000)).isEmpty())
    }

    @Test fun closedPeriodRevisionReplaysBothSelectionsWithoutChangingPaymentAfterRestore()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val copy=fresh()
        try {
            val day="2025-12-15"
            val asOf=java.time.LocalDate.of(2026,1,10)
            val scope=TaxScope("profile",1,true,regimes.first(),"Пример","2025-01-01","2025-12-31","Учебный профиль")
            val rule=AnnualRule("control",2025,scope.direction,scope.source,
                "https://www.nalog.gov.ru/rn77/taxation/taxes/usn/","Только тест","Без авансов",
                asOf,1500,100,"test-only",listOf(RuleControl(200000,0,30000,RuleTrace(200000,30000,2000)),
                    RuleControl(200000,200000,2000,RuleTrace(0,0,2000))),LocalDate.of(2025,12,31))
            val rules=RuleBook(listOf(rule))
            val j=db.journal()
            j.setup(Profile(),Wallet("card","Учебная карта","RUB",1000000,day,false))
            val cash=Draft(kind=1,wallet="card",day=day,business=true,amount="1000",label="Услуга")
            val cost=Draft(kind=0,wallet="card",day=day,business=true,amount="200",label="Сырьё")
            check(j.commit(cash) && j.commit(cost))
            val book=TaxBook(db)
            book.saveScope(scope)
            val first=TaxBill("a",1,true,scope.regime,"Пример",scope.start,scope.end,"2026-02-20",
                scope.direction,12000L,source="Первый документ",changed="2026-01-01",confirmed=true)
            val lines=listOf(TaxBasis("a",1,cash.document,1,100000,true,"Оплата"),
                TaxBasis("a",1,cost.document,1,20000,true,"Первая сумма"))
            val initial=RuleTrace(80000,12000,1000)
            check(rules.available(scope,first,db.taxes().preview(first,lines),asOf)?.second==initial)
            // Only manual entries can be persisted. The test rule is never installed.
            check(runCatching {book.record(first.copy(rule=rule.version),lines,scope)}.isFailure)
            check(db.taxes().history.isEmpty())
            book.record(first,lines,scope)
            book.pay(SettlementInput("","2026-01-02",9000,"card"),mapOf(first.id to 9000L))
            check(db.taxes().due(first)==3000L)
            check(j.commit(j.history(cost.document).first().edit().copy(amount="960")))
            val state=db.taxes()
            check(state.stale(first) && rules.available(scope,first,state.summary(first),asOf)==null)
            val second=first.copy(version=2,amount=1000,source="Второй документ",changed="2026-01-10",reason="Исправлен расход")
            val revised=listOf(lines.first().copy(version=2),
                lines.last().revise(2,2,96000L,false).copy(included=true,reason="Уточнено по документу"))
            val updated=RuleTrace(4000,600,1000)
            val current=state.preview(second,revised)
            check(rules.available(scope,second,current,asOf)?.second==updated)
            check(rules.available(scope,second,current,asOf.plusDays(1))==null)
            check(runCatching {book.record(second,lines.map {it.copy(version=2)},scope)}.isFailure)
            book.record(second,revised,scope)
            val snapshot=db.exportAll()
            copy.replace(copy.inspect(Exchange.read(Exchange.write(snapshot))))
            for(target in listOf(db,copy)) {
                val journal=target.taxes()
                val comparison=target.taxDao().compareEvidence(journal,second)
                val old=requireNotNull(comparison.before)
                val new=comparison.after
                check(old.bill==first && new.bill==second && comparison.changes==1)
                check(old.byId.getValue(cost.document).line.reason=="Первая сумма")
                check(new.byId.getValue(cost.document).line.reason=="Уточнено по документу")
                check(rule.replay(scope,old.bill.copy(rule=rule.version),old.byId.values)==initial)
                check(rule.replay(scope,new.bill.copy(rule=rule.version),new.byId.values)==updated)
                check(old.calculation==null && new.calculation==null)
                check(journal.payments.single().amount==9000L && journal.due(second)== -8000L)
                check(journal.stale(first) && !journal.stale(second))
            }
            check(db.exportAll().sheets==snapshot.sheets)
        } finally {copy.close();db.close()}
    }

    @Test fun earlierDeadlineAppearsInDebtsButDoesNotMoveProfit()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val bill=TaxBill("early",1,true,regimes.first(),"Проверка","2026-01-01","2026-03-31",
                "2026-02-10","Пример",50000L,source="Условный пример")
            TaxBook(db).record(bill,emptyList())
            val a=db.analytics()
            check(a.tax.positions(bill.start,"2026-02-09").isEmpty())
            val due=a.tax.positions(bill.start,bill.due).single()
            check(due.charge==50000L && !due.advance && !due.overdue && due.closing==50000L)
            check(due.lines(bill.start).first().day==bill.due)
            val march=a.tax.positions("2026-03-01",bill.end).single()
            check(march.opening==50000L && march.charge==0L && march.overdue)
            check(a.tax.closingTaxes(bill.end).single().late.single().value==march.closing)
            check(a.report(bill.start,bill.due,methods.first()).net==0L)
            check(a.report("2026-03-01",bill.end,methods.first()).net== -50000L)
        }
    }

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

    @Test fun cutoffHandlesEarlyPaymentDueBeforePeriodEndAndPersonalOverpayment()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        val db=Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build()
        try {
            db.journal().setup(Profile(),legacyWallets[0].copy(opening=1000000L))
            val tax=TaxBook(db)
            val h=TaxBill("one",1,true,regimes[1],"Договор","2026-01-01","2026-12-31","2026-04-05",
                "Сервис",16000L,source="Тест",confirmed=true)
            tax.record(h,emptyList())
            tax.record(h.copy(version=2,adjustment=15000L,reason="Исправление"),emptyList())
            tax.record(h.copy(id="other",business=false,regime=regimes[3],amount=5000L,confirmed=false),emptyList())
            val pay=SettlementInput("","2026-03-30",6000L,"card")
            tax.pay(pay,mapOf(h.id to 6000L))
            tax.pay(pay.copy(day=h.due),mapOf("other" to 6000L))
            tax.pay(pay.copy(day="2026-04-07",amount=9000L),mapOf(h.id to 9000L))
            val t=db.taxes()
            check(t.closingTaxes("2026-03-29").isEmpty())
            val early=t.closingTaxes("2026-04-04").single()
            check(early.early.single().value==6000L && early.unpaid.isEmpty() && early.excess.isEmpty())
            val day=t.closingTaxes(h.due)
            check(day[0].today.single().value==9000L && day[0].early.isEmpty() && day[0].late.isEmpty())
            check(day[1].excess.single().value==1000L && "требует сверки" in day[1].excess.single().title)
            val personal=t.reviewFor(day[1].excess.single(),h.due)
            check(!personal.bill.business && personal.paid.single().value==6000L && personal.remaining.toLong()== -1000L)
            check(t.closingTaxes("2026-04-06")[0].late.single().value==9000L)
            check(t.closingTaxes("2026-04-07")[0].unpaid.isEmpty())
            val stats=db.analytics()
            check(stats.report(h.start,h.due,methods.first()).net==0L)
            check(stats.report(h.start,h.end,methods.first()).net== -15000L)
            val copy=Exchange.read(Exchange.write(db.exportAll()))
            val target=Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build()
            try {
                target.replace(target.inspectFile(ctx,copy))
                check(target.taxes().closingTaxes(h.due)==day)
            } finally {target.close()}
        } finally {db.close()}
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

    @Test fun historicalEvidenceKeepsSelectedPortionsAndReasonsAfterEditsAndRestore()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val copy=fresh()
        try {
            val day="2026-03-01"
            val j=db.journal()
            j.setup(Profile(),Wallet("card","Общая карта","RUB",1000000,day,false))
            val cost=Draft(kind=0,wallet="card",day=day,business=true,amount="900",label="Тара")
            val cash=Draft(kind=1,wallet="card",day=day,business=true,amount="1200",label="Заказ")
            val add=Draft(kind=0,wallet="card",day=day,business=true,amount="100",label="Связь")
            val same=Draft(kind=0,wallet="card",day=day,business=true,amount="5",label="Бумага")
            val note=Draft(kind=0,wallet="card",day=day,business=true,amount="7",label="Клей")
            for(d in listOf(cost,cash,add,same,note)) check(j.commit(d))
            val h=TaxBill("a",1,true,regimes[0],"Март",day,day,"2026-04-15","Продажи",1000,source="Первый документ")
            val t=TaxBook(db)
            val income=TaxBasis("a",1,cash.document,1,120000,true,"Все поступления")
            val expense=TaxBasis("a",1,cost.document,1,40000,true,"Часть расхода")
            val fixed=TaxBasis("a",1,same.document,1,500,false,"Исключено")
            val edited=TaxBasis("a",1,note.document,1,700,false,"Первое основание")
            t.record(h,listOf(income,expense,fixed,edited))
            t.record(h.copy(id="other",name="Другой расчёт"),listOf(income.copy(bill="other",amount=20000)))
            t.record(h.copy(id="private",business=false,regime=regimes[3]),listOf(income.copy(bill="private")))
            check(j.commit(j.history(cash.document).first().edit().copy(amount="1500",categoryId=null,label="Уточнённый заказ")))
            val h2=h.copy(version=2,adjustment=850,reason="Сверка")
            t.record(h2,listOf(income.copy(version=2,revision=2,amount=140000),
                TaxBasis("a",2,add.document,1,5000,true,"Часть связи"),
                fixed.copy(version=2),edited.copy(version=2,reason="Новое основание")))
            check(j.commit(j.history(cash.document).first().edit().copy(amount="1600")))
            check(j.commit(j.history(add.document).first().edit(),cancel=true))
            val snapshot=db.exportAll()
            suspend fun compare(target:PilotDb):TaxComparison {
                val state=target.taxes()
                val audit=target.taxDao().compareEvidence(state,h2)
                check(audit.before?.difference==80000.toBigInteger())
                check(audit.after.difference==135000.toBigInteger() && audit.after.excluded==1200.toBigInteger())
                check(audit.amountDelta==(-150).toBigInteger() && audit.differenceDelta==55000.toBigInteger())
                check(audit.rows.size==5 && audit.changes==4 && audit.stale==2)
                val byId=audit.rows.associateBy {it.document}
                check(byId.getValue(cost.document).status=="Убрана")
                check(byId.getValue(cost.document).before?.posting==-90000L)
                check(byId.getValue(add.document).status=="Добавлена" && byId.getValue(add.document).latest==null)
                check(byId.getValue(same.document).status=="Без изменений")
                check(byId.getValue(note.document).status=="Изменена")
                val revision=byId.getValue(cash.document)
                check(revision.before?.label=="Заказ" && revision.after?.label=="Уточнённый заказ")
                check(revision.before?.posting==120000L && revision.after?.posting==150000L)
                check(revision.latest?.amount==160000L && revision.otherBills.single().first.id=="other")
                check(state.summary(h2).income==0L && state.summary(h2).expenses==0L)
                val first=target.taxDao().compareEvidence(state,h)
                check(first.before==null && first.after==audit.before)
                return audit
            }
            val original=compare(db)
            check(db.exportAll().sheets==snapshot.sheets)
            copy.replace(copy.inspect(Exchange.read(Exchange.write(snapshot))))
            val restored=compare(copy)
            check(restored.before==original.before && restored.after==original.after)
        } finally {copy.close();db.close()}
    }

    @Test fun compareRecordedSelectionRejectsMissingHistoryAndPreservesEmptyDecisions()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets.first())
            val h=TaxBill("empty",1,true,regimes[1],"Патент","2026-01-01","2026-03-31","2026-03-01","Услуги",5000,source="Патент")
            val h2=h.copy(version=2,adjustment=0,reason="Новый документ")
            TaxBook(db).record(h,emptyList())
            TaxBook(db).record(h2,emptyList())
            val state=db.taxes()
            val result=db.taxDao().compareEvidence(state,h2)
            check(result.rows.isEmpty() && result.amountDelta==(-5000).toBigInteger())
            val invalid=state.copy(basis=listOf(TaxBasis(h.id,1,"absent",1,100,true,"Тест")))
            check(runCatching {db.taxDao().compareEvidence(invalid,h2)}.isFailure)
            check(runCatching {db.taxDao().compareEvidence(state.copy(history=listOf(h2)),h2)}.isFailure)
        }
    }

    @Test fun retainedOverrideRechecksSourceVersionAndLaterPaymentBeforeWrite()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val tax=TaxBook(db)
            val day="2025-04-01"
            val input=Draft(kind=1,wallet="card",day=day,amount="900",business=true,label="Оплата")
            check(j.commit(input))
            val old=TaxBill("d",1,true,regimes[0],"Сверка",day,day,day,"Пример",12000L,
                adjustment=11500L,reason="Расчёт",source="Учебный документ")
            val line=TaxBasis(old.id,1,input.document,1,90000L,true,"Исходная сумма")
            tax.record(old,listOf(line))
            val next=old.copy(version=2,reason="Уточнение")
            check(db.taxes().retainedAdjustment(next,listOf(line.copy(version=2)),null)==null)
            check(j.commit(j.history(input.document).first().edit().copy(amount="950")))
            val selected=listOf(line.copy(version=2,revision=2,amount=95000L,reason="По документу"))
            val first=db.taxes()
            val review=checkNotNull(first.retainedAdjustment(next,selected,null))
            check(review.paid==0L && review.previous==old)
            check(runCatching {tax.record(next,selected)}.exceptionOrNull() is AdjustmentChanged)
            check(runCatching {tax.recordReviewed(next,emptyList(),null,review)}.exceptionOrNull() is AdjustmentChanged)
            check(runCatching {tax.recordReviewed(next.copy(amount=13000L),selected,null,review)}.exceptionOrNull() is AdjustmentChanged)
            check(db.taxes().history==listOf(old))
            tax.pay(SettlementInput("",day,11700L,"card"),mapOf(old.id to 11700L))
            val updated=db.taxes()
            check(runCatching {tax.recordReviewed(next,selected,null,review)}.exceptionOrNull() is AdjustmentChanged)
            check(db.taxes()==updated)
            val fresh=checkNotNull(updated.retainedAdjustment(next,selected,null))
            check(fresh.paid==11700L && next.total-fresh.paid==-200L && next.amount-fresh.paid==300L)
            tax.recordReviewed(next.copy(confirmed=true),selected,null,fresh)
            val final=db.taxes()
            check(final.due(final.latest.single())==-200L && final.history.last()==old)
            check(final.payments==updated.payments && final.book.balances==updated.book.balances)
            val comparison=db.taxDao().compareEvidence(final,final.latest.single())
            check(comparison.differenceDelta==5000L.toBigInteger() && comparison.amountDelta==0L.toBigInteger())
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun removeOverrideOrEnterAnotherAmountWithoutReusingPreviousDecision()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            db.journal().setup(Profile(),legacyWallets[0])
            val tax=TaxBook(db)
            val old=TaxBill("x",1,true,regimes[1],"Сумма","2025-01-01","2025-12-31","2025-12-31",
                "Услуги",6000L,adjustment=0L,reason="Первичное уточнение",source="Пример")
            tax.record(old,emptyList())
            val next=old.copy(version=2,amount=6600L,reason="Новая сумма")
            val review=checkNotNull(db.taxes().retainedAdjustment(next,emptyList(),null))
            check(review.next.total==0L)
            check(runCatching {tax.record(next,emptyList())}.exceptionOrNull() is AdjustmentChanged)
            check(runCatching {tax.recordReviewed(next.copy(adjustment=null),emptyList(),null,review)}.isFailure)
            tax.record(next.copy(adjustment=5500L),emptyList())
            tax.record(next.copy(version=3,amount=7000L,adjustment=null,reason="Снятие"),emptyList())
            check(db.taxes().history.map {it.total}==listOf(7000L,5500L,0L))
        }
    }

    @Test fun revisedSiblingShareInvalidatesAcceptedOverrideAndKeepsPayment()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val day="2025-02-11"
            val cash=Draft(kind=1,wallet="card",day=day,amount="900",business=true,label="Выручка")
            check(j.commit(cash))
            val tax=TaxBook(db)
            val a=TaxBill("a",1,true,regimes[0],"Первая часть",day,day,day,"Торговля",8000L,
                adjustment=7500L,reason="Сверка",source="Ведомость")
            val b=a.copy(id="b",name="Вторая часть",adjustment=null)
            val line=TaxBasis(a.id,1,cash.document,1,60000L,true,"Распределение")
            val other=line.copy(bill=b.id,amount=30000L)
            tax.record(a,listOf(line))
            tax.record(b,listOf(other))
            tax.pay(SettlementInput("",day,7000L,"card"),mapOf(a.id to 7000L))
            val next=a.copy(version=2,amount=8100L,reason="Повторная сверка")
            val items=listOf(line.copy(version=2))
            val preview=checkNotNull(db.taxes().retainedAdjustment(next,items,null))
            check(preview.shared.single().difference?.signum()==0)
            val revised=b.copy(version=2,reason="Новая доля")
            tax.record(revised,listOf(other.copy(version=2,amount=40000L)))
            val before=db.taxes()
            check(runCatching {tax.recordReviewed(next,items,null,preview)}.exceptionOrNull() is AdjustmentChanged)
            check(db.taxes()==before)
            val fresh=checkNotNull(before.retainedAdjustment(next,items,null))
            check(preview.overlaps==fresh.overlaps && preview.shared!=fresh.shared)
            val row=fresh.shared.single()
            check(row.others.single().bill==revised && row.difference==10000L.toBigInteger())
            check(fresh.paid==7000L)
            tax.recordReviewed(next,items,null,fresh)
            val saved=db.taxes()
            check(saved.due(next)==500L && saved.payments==before.payments && saved.sources(a)==listOf(line))
            check(saved.sharedEvidence(next,items)==fresh.shared)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun sharedPortionsRespectOwnerLatestExclusionsAndRevisedEvidence()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val day="2025-01-07"
            val cash=Draft(kind=0,wallet="card",day=day,amount="900",business=true,label="Упаковка")
            check(j.commit(cash))
            val tax=TaxBook(db)
            val a=TaxBill("a",1,true,regimes[0],"Первая часть",day,day,day,"Торговля",8000L,source="Пример")
            val b=a.copy(id="b",name="Другая часть")
            val line=TaxBasis(a.id,1,cash.document,1,50000L,true,"Расход")
            val other=line.copy(bill=b.id,amount=30000L)
            tax.record(a,listOf(line))
            tax.record(b,listOf(other))
            tax.record(a.copy(id="c",business=false,regime=regimes[3]),listOf(line.copy(bill="c")))
            val first=db.taxes()
            val share=first.sharedEvidence(a,listOf(line)).single()
            check(share.others.single().bill==b && share.difference==(-10000L).toBigInteger())
            check(first.sharedEvidence(a,listOf(line.copy(included=false))).isEmpty())
            check(j.commit(j.history(cash.document).first().edit().copy(amount="700")))
            val revised=line.copy(revision=2)
            val state=db.taxes()
            check(state.sharedEvidence(a,listOf(line)).single().difference==null)
            check(state.sharedEvidence(a,listOf(revised)).single().difference==null)
            tax.record(b.copy(version=2,reason="Исключение"),listOf(other.copy(version=2,revision=2,included=false)))
            check(db.taxes().sharedEvidence(a,listOf(revised)).isEmpty())
        }
    }

    @Test fun unselectedRubleSourcesFollowPurposeAndLatestPeriodWithoutChangingBill()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val start="2026-03-01"
            val end="2026-03-31"
            val j=db.journal()
            j.setup(Profile(),Wallet("card","Личная","RUB",1000000,start,false),
                Wallet("work","Рабочая","RUB",1000000,start,true))
            val bill=TaxBill("usn",1,true,regimes[0],"Сводка",start,end,"2026-04-15","Торговля",1000L,source="Пример")
            val excluded=Draft(kind=0,wallet="card",amount="37",business=true,day=start,label="Связь")
            check(j.commit(excluded))
            TaxBook(db).record(bill,listOf(TaxBasis(bill.id,1,excluded.document,1,3700,false,"Исключено")))
            val late=Draft(kind=0,wallet="card",amount="38,15",business=true,day=start,label="Упаковка")
            val income=Draft(kind=1,wallet="card",amount="120",business=true,day=end,label="Оплата")
            val personal=Draft(kind=0,wallet="work",amount="50",business=false,day=start,label="Личное")
            val removed=Draft(kind=0,wallet="card",amount="10",business=true,day=end,label="Отменено")
            for(row in listOf(late,income,personal,removed,
                Draft(kind=1,wallet="work",amount="55",business=true,day="2026-04-01",label="Апрель"),
                Draft(kind=2,wallet="work",target="card",amount="3",received="3",business=true,day=start))) check(j.commit(row))
            check(j.commit(j.ledger().live.single {it.revision.document==removed.document}.edit(),cancel=true))
            val state=db.taxes()
            val rows=state.sourceRows(start,end)
            check(rows.size==4)
            val ids=state.sources(bill).map {it.document}.toSet()
            val pending=unselectedSources(rows,true,ids)
            check(pending.documents==setOf(late.document,income.document))
            check(pending.income.toLong()==12000L && pending.expenses.toLong()==3815L)
            check(unselectedSources(rows,false,ids).documents==setOf(personal.document))
            check(unselectedSources(rows,true,ids+pending.documents).documents.isEmpty())
            check(state.summary(bill).excluded==3700L && state.summary(bill).expenses==0L && state.due(bill)==1000L)
            check(j.commit(state.cash.getValue(late.document).edit().copy(day="2026-04-02")))
            check(unselectedSources(db.taxes().sourceRows(start,end),true,ids).documents==setOf(income.document))
            check(db.taxes().history==listOf(bill))
        }
    }

    @Test fun unavailableTaxSourcesKeepOriginalDetailsAndPaymentsAcrossRestore()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=fresh()
        val copy=fresh()
        try {
            val first="2026-03-01"
            val last="2026-03-31"
            val next="2026-04-01"
            val j=db.journal()
            j.setup(Profile(),Wallet("card","Рубли","RUB",1000000,first))
            val revoked=Draft(kind=0,wallet="card",day=first,amount="90",business=true,label="Поставка")
            val moved=Draft(kind=0,wallet="card",day=last,amount="55",business=true,label="Упаковка")
            val kept=Draft(kind=1,wallet="card",day=last,amount="110",business=true,label="Оплата")
            for(tx in listOf(revoked,moved,kept)) check(j.commit(tx))
            val h=TaxBill("prior",1,true,regimes[0],"Март",first,last,next,"Торговля",1000,source="Пример")
            val cancelled=TaxBasis(h.id,1,revoked.document,1,4200,true,"Доля")
            val shifted=TaxBasis(h.id,1,moved.document,1,5500,false,"Не включать")
            val active=TaxBasis(h.id,1,kept.document,1,11000,true,"Сверено")
            val tax=TaxBook(db)
            tax.record(h,listOf(cancelled,shifted,active))
            tax.pay(SettlementInput("",next,300L,"card"),mapOf(h.id to 300L))
            check(j.commit(j.history(revoked.document).first().edit(),cancel=true))
            check(j.commit(j.history(moved.document).first().edit().copy(day=next,amount="70")))
            suspend fun verify(target:PilotDb) {
                val state=target.taxes()
                val saved=target.taxDao().compareEvidence(state,h).after
                val rows=state.sources(h)
                val gaps=state.unavailableBasis(rows,saved,first,last).associateBy {it.line}
                check(gaps.keys==setOf(cancelled,shifted))
                val gone=gaps.getValue(cancelled)
                check(gone.latest==null && gone.recorded?.label=="Поставка" && gone.recorded?.posting== -9000L)
                check(gone.reasons==listOf("В журнале операция отменена"))
                val out=gaps.getValue(shifted)
                check(out.recorded?.posting== -5500L && out.latest?.amount== -7000L)
                check(out.reasons==listOf("За пределами периода · 01.04.2026"))
                check(state.unavailableBasis(rows,saved,first,next).single().line==cancelled)
                // Returning to the period still requires review of the new revision.
                check(shifted.document in state.preview(h.copy(end=next),rows).unresolved)
                check(state.unavailableBasis(listOf(shifted.copy(revision=2)),saved,first,last).single().recorded==null)
                check(state.due(h)==700L)
            }
            verify(db)
            val snapshot=db.exportAll()
            copy.replace(copy.inspect(Exchange.read(Exchange.write(snapshot))))
            verify(copy)
            val revised=h.copy(version=2,reason="Проверено",amount=800)
            TaxBook(copy).record(revised,listOf(active.copy(version=2)))
            val state=copy.taxes()
            check(state.due(revised)==500L && state.paid(h.id)==300L)
            check(state.sources(h).toSet()==setOf(cancelled,shifted,active))
            check(state.book.live.map {it.revision.document}.toSet()==db.taxes().cash.keys)
        } finally {copy.close();db.close()}
    }

    @Test fun confirmedPeriodNoticeBeforeNewExpenseKeepsBillAndProfitSeparate()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            val from="2026-02-01"
            val end="2026-02-28"
            val bill=TaxBill("month",1,true,regimes[0],"Февраль",from,end,"2026-03-20","",1200L,
                source="Пример",confirmed=true)
            val tax=TaxBook(db)
            tax.record(bill,emptyList())
            tax.record(bill.copy(id="pending",confirmed=false),emptyList())
            tax.record(bill.copy(id="prior"),emptyList())
            tax.record(bill.copy(id="prior",version=2,reason="Проверить заново",confirmed=false),emptyList())
            val expense=Draft(kind=0,day=from,wallet="card",amount="30+5",business=true,label="Расход")
            val initial=db.exportAll()
            val review=j.reviewSourceChange(expense,false)
            val period=review.periods.single()
            check(period.bill==bill && period.before==null && period.after?.amount==3500L)
            check(review.links.isEmpty() && review.impact(expense,false,j.ledger()).any {"Появится вне выбора" in it})
            check(j.reviewSourceChange(expense.copy(day=end),false).periods.size==1)
            for(other in listOf(expense.copy(day="2026-01-31"),expense.copy(day="2026-03-01"),
                expense.copy(business=false),expense.copy(wallet="cash")))
                check(j.reviewSourceChange(other,false).periods.isEmpty())
            check(db.exportAll().sheets==initial.sheets)
            check(j.commitSourceChange(expense,false,review))
            val after=db.taxes()
            check(after.sources(bill).isEmpty() && after.due(bill)==1200L && !after.stale(bill))
            val leftovers=unselectedSources(after.sourceRows(from,end),true,emptySet())
            check(leftovers.documents==setOf(expense.document) && leftovers.expenses.toLong()==3500L)
            val report=db.analytics().report(from,end,methods.first())
            check(report.before == -3500L && report.net == -7100L)
            check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
        }
    }

    @Test fun periodNoticeRejectsNewConfirmationAndRevisedBillBeforePosting()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val day="2026-03-01"
            val bill=TaxBill("march",1,true,regimes[0],"Март",day,day,day,"",4500L,source="Пример",confirmed=true)
            val income=Draft(kind=1,day=day,wallet="card",amount="50",business=true,label="Доход")
            val empty=j.reviewSourceChange(income,false)
            check(empty.periods.isEmpty())
            val tax=TaxBook(db)
            tax.record(bill,emptyList())
            check(runCatching {j.commitSourceChange(income,false,empty)}.exceptionOrNull() is TaxJournalChanged)
            val old=j.reviewSourceChange(income,false)
            tax.record(bill.copy(version=2,reason="Новый документ"),emptyList())
            val before=db.exportAll()
            check(runCatching {j.commitSourceChange(income,false,old)}.exceptionOrNull() is TaxJournalChanged)
            val fresh=j.reviewSourceChange(income,false)
            check(fresh.periods.single().bill.version==2)
            check(runCatching {j.commitSourceChange(income.copy(amount="100"),false,fresh)}.exceptionOrNull() is TaxJournalChanged)
            check(db.exportAll().sheets==before.sheets && j.history(income.document).isEmpty())
            check(j.commitSourceChange(income,false,fresh))
            check(j.ledger().live.single().amount==5000L)
        }
    }

    @Test fun journalPeriodReviewTracksBothDatesAndCancellationAcrossRestore()=runBlocking {
        val ctx=RuntimeEnvironment.getApplication()
        Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            val first="2026-03-31"
            val last="2026-04-01"
            val bill=TaxBill("a",1,true,regimes[0],"Март",first,first,last,"",1000L,source="Пример",confirmed=true)
            val b=bill.copy(id="b",name="Апрель",start=last,end=last)
            val book=TaxBook(db)
            book.record(bill,emptyList())
            book.record(b,emptyList())
            val cost=Draft(kind=0,day=first,wallet="card",amount="15",business=true,label="Тара")
            j.commit(cost)
            val draft=j.history(cost.document).single().edit()
            val same=j.reviewSourceChange(draft.copy(amount="40"),false).periods.single()
            check(same.before?.amount==1500L && same.after?.amount==4000L)
            for(change in listOf(draft.copy(business=false),draft.copy(wallet="cash")))
                check(j.reviewSourceChange(change,false).periods.single().after==null)
            val edit=draft.copy(day=last)
            val moved=j.reviewSourceChange(edit,false)
            check(moved.periods.map {it.bill}==listOf(bill,b))
            check(moved.periods.first().after==null && moved.periods.last().before==null)
            check(j.commitSourceChange(edit,false,moved))
            Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build().withDatabase {copy->
                copy.replace(copy.inspect(Exchange.read(Exchange.write(db.exportAll()))))
                val dao=copy.journal()
                val undo=dao.history(cost.document).first().edit()
                val removal=dao.postedTaxes(undo.document)
                check(removal==dao.reviewSourceChange(undo,true))
                check(removal.periods.single().bill==b && removal.periods.single().after==null)
                check(removal.details(2,false).any {"Вне выбора" in it})
                check(dao.commitSourceChange(undo,true,removal))
                val state=copy.taxes()
                check(state.book.live.isEmpty() && state.history.size==2 && state.basis.isEmpty())
                check(state.due(bill)==1000L && state.due(b)==1000L)
            }
        }
    }

    @Test fun linkedDecisionAndUnselectedPeriodNeverWarnTwiceForSameBill()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            val day="2026-05-01"
            val a=TaxBill("a",1,true,regimes[0],"Весна",day,day,day,"",2200L,source="Пример",confirmed=true)
            val b=a.copy(id="b",name="Другой")
            val tx=Draft(kind=0,wallet="card",day=day,amount="80",label="Тара",business=true)
            j.commit(tx)
            val book=TaxBook(db)
            book.record(a,listOf(TaxBasis(a.id,1,tx.document,1,1000L,false,"Вне расчёта")))
            book.record(b,emptyList())
            val edit=j.history(tx.document).single().edit().copy(amount="50")
            val seen=j.reviewSourceChange(edit,false)
            check(seen.links.single().bill==a && seen.periods.single().bill==b)
            val warnings=seen.impact(edit,false,j.ledger())
            check(warnings.count {"Весна" in it}==1 && warnings.count {"Другой" in it}==1)
            check(j.commitSourceChange(edit,false,seen))
            val state=db.taxes()
            check(state.stale(a) && !state.stale(b))
        }
    }

    private val currencyDay="2026-02-10"
    private fun currencyBill()=TaxBill("fx-tax",1,true,regimes.first(),"Учебное начисление",
        "2026-02-01","2026-02-28","2026-03-10","Торговля",12000L,source="Пример",confirmed=true)
    private fun currencyDb()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()

    @Test fun foreignReviewSeparatesProfilesCurrenciesAndOriginalAmounts()=runBlocking {
        currencyDb().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets.first(),legacyWallets.last())
            j.addWallet(Wallet("eur","Второй","EUR",0L,"2026-01-01",business=true))
            val bill=currencyBill()
            val income=Draft(kind=1,wallet="cash",day=bill.start,business=true,amount="14.25",incomeRub="1500",label="Оплата")
            val cost=Draft(kind=0,wallet="cash",day=bill.end,business=true,amount="2.05",label="Упаковка")
            val personal=Draft(kind=1,wallet="eur",day=currencyDay,business=false,amount="90",label="Личное")
            for(row in listOf(income,cost,personal,
                Draft(kind=1,wallet="eur",day=currencyDay,business=true,amount="8.1",label="Другое"),
                Draft(kind=1,wallet="eur",day="2026-03-01",business=true,amount="123",label="Позже"),
                Draft(kind=2,wallet="card",target="cash",day=currencyDay,business=true,amount="200",received="2"),
                Draft(kind=1,wallet="card",day=currencyDay,business=true,amount="71",label="Рубли"))) check(j.commit(row))
            val state=db.taxes()
            val groups=state.foreignTaxGroups(bill)
            check(groups.map {it.caption()}==listOf("EUR · доходы 8,10 · расходы 0,00","USD · доходы 14,25 · расходы 2,05"))
            check(groups.last().rows.map {it.payment.revision.document}.toSet()==setOf(income.document,cost.document))
            check(state.foreignTaxRows(bill.copy(business=false)).single().payment.revision.document==personal.document)
            check(state.sourceRows(bill.start,bill.end).single().amount==7100L)
            val selected=TaxBasis(bill.id,1,income.document,1,1425L,true,"Сверка")
            check(runCatching {TaxBook(db).record(bill,listOf(selected))}.isFailure)
            TaxBook(db).record(bill,emptyList())
            check(db.taxes().summary(bill).income==0L && db.taxes().due(bill)==12000L)
        }
    }

    @Test fun confirmedBillRechecksCurrencyRevisionsEvenWhenTotalsMatch()=runBlocking {
        currencyDb().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets.first(),legacyWallets.last())
            val bill=currencyBill()
            val tax=TaxBook(db)
            val initial=db.taxes().revisionReview(bill,emptyList())
            val late=Draft(kind=1,wallet="cash",day=currencyDay,business=true,amount="10",label="Поступление")
            check(j.commit(late))
            check(runCatching {tax.recordReviewed(bill,emptyList(),null,null,initial)}.exceptionOrNull() is AdjustmentChanged)
            val prior=db.taxes()
            val seen=prior.revisionReview(bill,emptyList())
            check(seen.foreignVersions==mapOf(late.document to 1) && seen.unselectedVersions.isEmpty())
            check(j.commit(j.history(late.document).first().edit().copy(title="Исправлено описание")))
            val changed=db.taxes()
            check(prior.foreignTaxGroups(bill).single().caption()==changed.foreignTaxGroups(bill).single().caption())
            check(runCatching {tax.recordReviewed(bill,emptyList(),null,null,seen)}.exceptionOrNull() is AdjustmentChanged)
            val accepted=changed.revisionReview(bill,emptyList())
            check(accepted.foreignVersions==mapOf(late.document to 2))
            check(changed.revisionReview(bill.copy(confirmed=false),emptyList()).foreignVersions.isEmpty())
            tax.recordReviewed(bill,emptyList(),null,null,accepted)
            check(db.taxes().latest.single()==bill)
        }
    }

    @Test fun foreignPeriodNoticesFollowCurrencySwitchAndCancellation()=runBlocking {
        currencyDb().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets.first(),legacyWallets.last())
            val bill=currencyBill()
            TaxBook(db).record(bill,emptyList())
            val row=Draft(kind=0,wallet="cash",day=currencyDay,business=true,amount="4+1.25",label="Тара")
            val start=j.reviewSourceChange(row,false)
            check(start.periods.isEmpty() && start.foreignPeriods.single().after?.currency=="USD")
            check(start.impact(row,false,j.ledger()).any {"5,25 USD" in it})
            check(j.reviewSourceChange(row.copy(business=false),false).foreignPeriods.isEmpty())
            check(j.commitSourceChange(row,false,start))
            val posted=j.postedTaxes(row.document)
            check(posted.foreignPeriods.single().before?.amount==525L)
            check(posted.details(1,false).any {"Валютные операции" in it})
            val rub=j.history(row.document).first().edit().copy(wallet="card")
            val change=j.reviewSourceChange(rub,false)
            check(change.periods.single().after?.currency=="RUB" && change.foreignPeriods.single().after==null)
            check(j.commitSourceChange(rub,false,change))
            check(db.taxes().foreignTaxRows(bill).isEmpty())
            val back=j.history(row.document).first().edit().copy(wallet="cash")
            val returning=j.reviewSourceChange(back,false)
            check(returning.periods.single().after==null && returning.foreignPeriods.single().before==null)
            check(j.commitSourceChange(back,false,returning))
            val cancel=j.history(row.document).first().edit()
            val removal=j.reviewSourceChange(cancel,true)
            check(removal.impact(cancel,true,j.ledger()).any {"Уйдёт из валютной сверки" in it})
            check(j.commitSourceChange(cancel,true,removal))
            check(db.taxes().foreignTaxRows(bill).isEmpty() && db.taxes().due(bill)==12000L)
        }
    }

    @Test fun foreignRowsReopenAcrossPortableCopyAndStalePeriodIsRejected()=runBlocking {
        currencyDb().withDatabase {db->
            val j=db.journal()
            j.setup(Profile(),legacyWallets.first(),legacyWallets.last())
            val bill=currencyBill()
            val tx=Draft(kind=1,day=currencyDay,wallet="cash",business=true,amount="19.43",incomeRub="500",label="Оплата")
            val stale=j.reviewSourceChange(tx,false)
            TaxBook(db).record(bill,emptyList())
            check(runCatching {j.commitSourceChange(tx,false,stale)}.exceptionOrNull() is TaxJournalChanged)
            check(j.ledger().live.isEmpty())
            check(j.commitSourceChange(tx,false,j.reviewSourceChange(tx,false)))
            val source=db.exportAll()
            val key=JournalBackup.recoveryCode()
            val copy=FullBackup.open(FullBackup.seal(Exchange.read(Exchange.write(source)),key),key)
            currencyDb().withDatabase {dest->
                dest.replace(dest.inspect(copy))
                val state=dest.taxes()
                check(state.foreignTaxGroups(bill).single().caption()=="USD · доходы 19,43 · расходы 0,00")
                check(state.sources(bill).isEmpty() && state.paid(bill.id)==0L)
                check(dest.journal().postedTaxes(tx.document).foreignPeriods.single().bill==bill)
            }
        }
    }
}
