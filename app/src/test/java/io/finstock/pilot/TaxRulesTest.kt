package io.finstock.pilot

import org.junit.Test
import java.time.LocalDate

class TaxRulesTest {
    @Test fun revisionNeedsFreshDecisionForEitherShare() {
        val old=TaxBasis("bill",1,"doc",3,4500,true,"Источник")
        val part=old.revise(2,4,8000,true)
        check(part==TaxBasis("bill",2,"doc",4,4500,false,""))
        check(old.revise(2,4,8000,false)==part.copy(amount=8000))
        check(runCatching {old.revise(2,4,4400,true)}.isFailure)
        check(runCatching {old.revise(2,3,8000,false)}.isFailure)
        check(old.revise(2,4,4400,false).amount==4400L)
    }

    @Test fun draftChangeUsesReplacementAndKeepsPayments() {
        val previous=bill.copy(amount=8000,adjustment=9000)
        val reduced=previous.previewChange(12000,"50,01",6000)
        check(rubles(-3999) in reduced && taxBalanceLabel(-999) in reduced)
        check(taxBalanceLabel(6000) in previous.previewChange(12000,"",6000))
        check(taxBalanceLabel(0) in previous.previewChange(12000,"60",6000))
        check(runCatching {previous.previewChange(12000,"-1",0)}.isFailure)
    }
    // All values are illustrative controls, not an operator's profile or legal guidance.
    private val whenChecked=LocalDate.of(2026,1,1)
    private val scope=TaxScope("t",1,true,regimes[0],"Пример","2025-01-01","2025-12-31","Тест")
    private val bill=TaxBill("a",1,true,regimes[0],"Учебная проверка",scope.start,scope.end,
        "2026-04-01",scope.direction,25000000L,rule="demo",source="Пример",changed=whenChecked.toString())
    private val totals=BasisSummary(2500000000L,2400000000L,0,emptySet(),emptySet())
    private val controls=listOf(RuleControl(totals.income,totals.expenses,25000000,
        RuleTrace(100000000,15000000,25000000)),RuleControl(100000,0,15000,RuleTrace(100000,15000,1000)))
    private fun sample(id:String="demo",checks:List<RuleControl> = controls,
        from:LocalDate=LocalDate.of(2025,12,31),until:LocalDate=whenChecked)=AnnualRule(
        id,2025,scope.direction,scope.source,"https://www.nalog.gov.ru/rn77/taxation/taxes/usn/",
        "Только контрольный набор","Без авансов и вычетов",until,1500,100,"test-only",checks,from)

    @Test fun datedRuleWindowsSelectOneVersionAndRejectGapsAndOverlaps() {
        val old=sample()
        val next=sample("next",from=whenChecked.plusDays(2),until=whenChecked.plusDays(5))
        val list=mutableListOf(next,old)
        val rules=RuleBook(list)
        list.clear()
        fun decide(offset:Long)=rules.decide(scope,bill,totals,whenChecked.plusDays(offset))
        check(decide(-2).blocks.single()==RuleBlock.EARLY)
        check(decide(-1).quote?.first===old && decide(0).quote?.first===old)
        check(decide(1).blocks.single()==RuleBlock.NOT_YET)
        check(decide(2).quote?.first===next && decide(5).quote?.first===next)
        check(decide(6).blocks.single()==RuleBlock.EXPIRED)
        check(next.quote(scope,bill,totals,whenChecked)==null)
        check(runCatching {sample(from=whenChecked.minusDays(2))}.isFailure)
        check(runCatching {sample(from=whenChecked.plusDays(1))}.isFailure)
        val conflict=RuleBook(listOf(old,sample("same",from=whenChecked)))
        check(conflict.decide(scope,bill,totals,whenChecked).blocks.single()==RuleBlock.AMBIGUOUS)
        check(runCatching {conflict.forRecord(scope,bill)}.isFailure)
    }

    @Test fun replayUsesOriginalDecisionDayEvenWhenTwoVersionsGiveIdenticalAmounts() {
        val first=sample()
        val next=sample("next",from=whenChecked.plusDays(1),until=whenChecked.plusDays(2))
        val archive=RuleBook(listOf(first,next))
        val rows=listOf(RecordedEvidence(TaxBasis("a",1,"inc",1,totals.income,true,"Доход"),bill.start,
            "Продажа","",1,true,"card",totals.income),
            RecordedEvidence(TaxBasis("a",1,"out",1,totals.expenses,true,"Расход"),bill.end,
            "Товар","",0,true,"card",-totals.expenses))
        for(offset in -1L..2L) {
            val valid=if(offset<=0) first else next
            val other=if(offset<=0) next else first
            val saved=bill.copy(rule=valid.version,changed=whenChecked.plusDays(offset).toString())
            check(archive.forRecord(scope,saved).replay(scope,saved,rows).total==saved.amount)
            val bad=saved.copy(rule=other.version)
            check(runCatching {archive.forRecord(scope,bad)}.isFailure)
            check(runCatching {other.replay(scope,bad,rows)}.isFailure)
        }
    }

    @Test fun illustrativeAnnualTraceAndFailClosedRegistry() {
        val rules=RuleBook(listOf(sample()))
        val trace=rules.available(scope,bill,totals,whenChecked)!!.second
        check(trace==RuleTrace(100000000,15000000,25000000))
        check(trace.total==bill.amount)
        check(approvedRules.available(scope,bill,totals,whenChecked)==null)
        check(rules.available(scope,bill,totals,whenChecked.plusDays(1))==null)
        check(rules.available(scope,bill,totals,whenChecked.minusDays(2))==null)
        check(rules.available(scope.copy(source="Иной"),bill,totals,whenChecked)==null)
        check(rules.available(scope,bill.copy(end="2025-09-30"),totals,whenChecked)==null)
        check(rules.available(scope,bill,totals.copy(overlaps=setOf("x")),whenChecked)==null)
        check(rules.available(scope,bill,totals.copy(unresolved=setOf("x")),whenChecked)==null)
        check(runCatching {sample(checks=controls.take(1))}.isFailure)
        check(runCatching {sample(checks=controls+RuleControl(10,0,1200,RuleTrace(10,0,0)))}.isFailure)
        check(runCatching {RuleBook(listOf(sample(),sample()))}.isFailure)
        check(RuleBook(listOf(sample(),sample("other"))).available(scope,bill,totals,whenChecked)==null)
    }

    @Test fun explainWhyCalculationIsBlockedWithoutSelectingAnUnverifiedRate() {
        val rules=RuleBook(listOf(sample()))
        check(approvedRules.decide(null,bill,null,whenChecked).blocks.containsAll(
            listOf(RuleBlock.NO_RULE,RuleBlock.PROFILE,RuleBlock.BASIS)))
        check(rules.decide(scope,bill,totals,whenChecked).blocks.isEmpty())
        check(rules.decide(scope,bill,totals,whenChecked.plusDays(1)).blocks.single()==RuleBlock.EXPIRED)
        check(rules.decide(scope,bill,totals,whenChecked.minusDays(2)).blocks.single()==RuleBlock.EARLY)
        check(rules.decide(scope,bill.copy(start=""),totals,whenChecked).blocks.single()==RuleBlock.PERIOD)
        check(rules.decide(scope,bill,totals.copy(overlaps=setOf("1"),unresolved=setOf("2")),whenChecked)
            .blocks==listOf(RuleBlock.UNRESOLVED,RuleBlock.OVERLAP))
        val conflict=RuleBook(listOf(sample(),sample("other"))).decide(scope,bill,totals,whenChecked)
        check(conflict.quote==null && conflict.blocks.single()==RuleBlock.AMBIGUOUS)
    }

    @Test fun replayChecksAmountsPeriodAndReasonsEvenIfTheMinimumWouldBeUnchanged() {
        val rule=sample()
        val income=RecordedEvidence(TaxBasis("a",1,"inc",1,totals.income,true,"Доход"),bill.start,
            "Продажа","",1,true,"card",totals.income)
        val expense=RecordedEvidence(TaxBasis("a",1,"out",1,totals.expenses,true,"Затраты"),bill.end,
            "Товар","",0,true,"card",-totals.expenses)
        check(rule.replay(scope,bill,listOf(income,expense)).total==bill.amount)
        for(bad in listOf(expense.copy(day="2026-01-01"),expense.copy(posting=expense.posting+1),
            expense.copy(posting=-expense.posting),
            expense.copy(line=expense.line.copy(reason=" ")),expense.copy(line=expense.line.copy(version=2)))) {
            check(runCatching {rule.replay(scope,bill,listOf(income,bad))}.isFailure)
        }
    }

    @Test fun originalCalculationRemainsVerifiableAfterManualCorrection() {
        fun entry(doc:String,kind:Int,value:Long,included:Boolean=true):Pair<TaxBasis,Posted> {
            val item=TaxBasis("a",1,doc,1,value,included,"Пример")
            val rev=Revision(doc,doc,1,"2025-01-01",kind,"Учебная",true,false,"Тест",1)
            return item to Posted(rev,"card",if(kind==1) value else -value,null,null)
        }
        val entries=listOf(entry("x",1,totals.income),entry("y",0,totals.expenses),entry("ignore",0,1700,false))
        val rule=sample()
        val corrected=bill.copy(adjustment=10200L,reason="Контрольный пример")
        check(rule.verifyStored(scope,corrected,entries).total==bill.amount && corrected.total==10200L)
        check(runCatching {rule.verifyStored(scope,corrected.copy(amount=10200),entries)}.isFailure)
        check(runCatching {rule.verifyStored(scope,bill,entries+entries.first())}.isFailure)
        val rounded=rule.quote(scope,bill,totals.copy(income=1000,expenses=0),whenChecked)!!
        check(rounded.standard==200L)
        check(rule.quote(scope,bill,totals.copy(income=10000,expenses=11000),whenChecked)==RuleTrace(0,0,100))
    }

    @Test fun controlsRejectWrongBaseAndHiddenBranchEvenWithIdenticalTotal() {
        val primary=controls.last()
        val minimum=controls.first()
        for(wrong in listOf(minimum.copy(steps=minimum.steps.copy(standard=0)),
            minimum.copy(steps=minimum.steps.copy(base=0)),
            primary.copy(steps=primary.steps.copy(minimum=0)))) {
            check(wrong.steps.total==wrong.expected)
            check(runCatching {sample(checks=controls+wrong)}.isFailure)
        }
        check(runCatching {sample(checks=controls+primary.copy(expected=14900))}.isFailure)
        check(approvedRules.byId("demo")==null)
    }

    @Test fun annualBreakdownKeepsFractionsUntilWholeRubleRounding() {
        val rule=sample()
        fun trace(income:Long,expenses:Long)=requireNotNull(rule.quote(scope,bill,
            totals.copy(income=income,expenses=expenses),whenChecked))
        val below=trace(999,0)
        val half=trace(1000,0)
        check(below.standard==100L && half.standard==200L)
        check("1,4985 ₽" in rule.explanation(below,999)[1])
        check("1,5 ₽" in rule.explanation(half,1000)[1])
        check(rule.explanation(half,1000).last().startsWith("Основная сумма больше"))
        val equal=trace(4999,5000)
        check(equal==RuleTrace(0,0,0))
        check("0,4999 ₽" in rule.explanation(equal,4999)[2])
        check(rule.explanation(equal,4999).last().startsWith("Суммы совпадают"))
        val minimum=trace(5000,5001)
        check(minimum==RuleTrace(0,0,100))
        check(rule.explanation(minimum,5000).last().startsWith("Применён минимум"))
    }
}
