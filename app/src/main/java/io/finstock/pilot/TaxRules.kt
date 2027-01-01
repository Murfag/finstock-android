package io.finstock.pilot

import java.math.RoundingMode
import java.time.LocalDate

// Approved rates are bundled with the executable, never read from a workbook.
// The demonstration calculation belongs to the test source set only.
internal data class RuleControl(val income:Long,val expenses:Long,val expected:Long,val steps:RuleTrace)

internal data class RuleTrace(val base:Long,val standard:Long,val minimum:Long) {
    val total get()=maxOf(standard,minimum)
}

internal class AnnualRule(
    val version:String, val year:Int, val direction:String, val scopeSource:String,
    val officialSource:String, val conditions:String, val exclusions:String, val reviewedThrough:LocalDate,
    val rateBasisPoints:Int, val minimumBasisPoints:Int, val reviewId:String, examples:List<RuleControl>,
    val reviewedFrom:LocalDate
) {
    init {
        require(version.matches(Regex("[A-Za-z0-9._-]{1,48}")))
        require(year in 2000..9999 && direction.isNotBlank() && scopeSource.isNotBlank())
        require(officialSource.startsWith("https://www.nalog.gov.ru/"))
        require(conditions.isNotBlank() && exclusions.isNotBlank() && reviewId.isNotBlank())
        require(rateBasisPoints in 1..10000 && minimumBasisPoints in 1..10000)
        require(reviewedFrom>=LocalDate.of(year,12,31) && reviewedFrom<=reviewedThrough)
        require(examples.isNotEmpty())
        val controls=examples.map {
            // A correct total alone could hide an incorrect lower branch.
            calculate(it.income,it.expenses).also {value->
                require(value==it.steps && value.total==it.expected)
            }
        }
        require(controls.any {it.standard>it.minimum} && controls.any {it.standard<it.minimum})
    }
    fun validOn(day:LocalDate)=day in reviewedFrom..reviewedThrough
    fun covers(scope:TaxScope,h:TaxBill)=scope.covers(h) && h.business && h.regime==regimes[0] &&
        scope.source==scopeSource && scope.direction==direction && h.start=="$year-01-01" && h.end=="$year-12-31"

    // The exact amount in rubles before rounding. Keep sub-kopeck digits
    // for the explanation and never round to kopecks on the way to rubles.
    private fun exact(value:Long,points:Int)=value.toBigDecimal().multiply(points.toBigDecimal()).movePointLeft(6)

    fun explanation(trace:RuleTrace,income:Long):List<String> {
        fun step(name:String,value:Long,points:Int,rounded:Long):String {
            val raw=exact(value,points).stripTrailingZeros().toPlainString().replace('.',',')
            return name+" · "+rubles(value)+" × "+display(points.toLong())+"% = "+raw+" ₽ → "+rubles(rounded)
        }
        val result=when {
            trace.standard>trace.minimum->"Основная сумма больше"
            trace.standard<trace.minimum->"Применён минимум"
            else->"Суммы совпадают после округления"
        }
        return listOf("Округление до рубля · от 50 копеек вверх",
            step("Основная сумма",trace.base,rateBasisPoints,trace.standard),
            step("Минимум",income,minimumBasisPoints,trace.minimum),
            result+" · до ручной корректировки "+rubles(trace.total))
    }

    private fun calculate(income:Long,expenses:Long):RuleTrace {
        require(income>=0 && expenses>=0)
        val base=(income-expenses).coerceAtLeast(0)
        // Kopecks * basis points / (100 kopecks per ruble * 10000 bp).
        fun wholeRubles(value:Long,points:Int)=exact(value,points)
            .setScale(0,RoundingMode.HALF_UP).movePointRight(2).longValueExact()
        return RuleTrace(base,wholeRubles(base,rateBasisPoints),wholeRubles(income,minimumBasisPoints))
    }

    fun quote(scope:TaxScope,h:TaxBill,basis:BasisSummary,today:LocalDate):RuleTrace? {
        if(!covers(scope,h) || !validOn(today) ||
            basis.unresolved.isNotEmpty() || basis.overlaps.isNotEmpty()) return null
        return runCatching {calculate(basis.income,basis.expenses)}.getOrNull()
    }

    // Restoration checks the recorded calculation even when the version has
    // expired or source movements have since been amended.
    fun verifyStored(scope:TaxScope,h:TaxBill,items:List<Pair<TaxBasis,Posted>>):RuleTrace {
        return replay(scope,h,items.map {(line,tx)->
            val rev=tx.revision
            require(rev.document==line.document && rev.version==line.revision && !rev.voided)
            RecordedEvidence(line,rev.day,rev.label,rev.title,rev.kind,rev.business,tx.wallet,tx.amount)
        })
    }

    // Historical checks use the decision and posting frozen for this bill version.
    // Expiry prevents new calculations but does not invalidate earlier records.
    fun replay(scope:TaxScope,h:TaxBill,items:Collection<RecordedEvidence>):RuleTrace {
        require(covers(scope,h) && h.rule==version && validOn(LocalDate.parse(h.changed)) && items.isNotEmpty())
        require(items.distinctBy {it.line.document}.size==items.size)
        var income=0L
        var expense=0L
        for(row in items) {
            val item=row.line
            require(item.bill==h.id && item.version==h.version && item.reason.isNotBlank())
            require(row.day in h.start..h.end && row.kind in 0..1)
            require(if(row.kind==1) row.posting>0 else row.posting<0)
            require(item.amount>=0 && item.amount.toBigInteger()<=row.posting.toBigInteger().abs())
            if(!item.included) continue
            require(item.amount>0)
            if(row.kind==1) income=Math.addExact(income,item.amount)
            else expense=Math.addExact(expense,item.amount)
        }
        return calculate(income,expense).also {require(it.total==h.amount)}
    }
}

internal enum class RuleBlock(val explanation:String) {
    PROFILE("Выберите профиль и направление."),
    PERIOD("Проверьте границы периода и срок действия профиля."),
    BASIS("Выберите операции и проверьте суммы."),
    UNRESOLVED("Есть операции без подтверждённой суммы."),
    OVERLAP("Одни и те же суммы выбраны в нескольких обязательствах."),
    NO_RULE("Для этого профиля и периода нет утверждённой формулы."),
    EARLY("Период расчёта ещё не завершился."),
    NOT_YET("На эту дату нет действующей версии. Проверьте начало действия правила."),
    EXPIRED("Проверка применимости правила устарела."),
    AMBIGUOUS("Одновременно подходят несколько правил. Требуется сверка версий."),
    RANGE("Итог не помещается в допустимый диапазон сумм.")
}

internal data class RuleDecision(val quote:Pair<AnnualRule,RuleTrace>?,val blocks:List<RuleBlock>)

internal class RuleBook(entries:List<AnnualRule>) {
    private val entries=entries.toList()
    init {require(entries.distinctBy {it.version}.size==entries.size)}
    fun byId(id:String)=entries.singleOrNull {it.version==id}
    // Replay with the version that uniquely applied when the record was saved.
    fun forRecord(scope:TaxScope,bill:TaxBill):AnnualRule {
        val day=LocalDate.parse(bill.changed)
        return entries.single {it.covers(scope,bill) && it.validOn(day)}.also {require(it.version==bill.rule)}
    }
    fun available(scope:TaxScope?,bill:TaxBill,totals:BasisSummary?,today:LocalDate)=
        decide(scope,bill,totals,today).quote

    fun decide(scope:TaxScope?,bill:TaxBill,totals:BasisSummary?,today:LocalDate):RuleDecision {
        val blocks=mutableListOf<RuleBlock>()
        val end=runCatching {LocalDate.parse(bill.end)}.getOrNull()
        val start=runCatching {LocalDate.parse(bill.start)}.getOrNull()
        if(scope==null) blocks.add(RuleBlock.PROFILE)
        if(start==null || end==null || start>end || scope?.covers(bill)==false) blocks.add(RuleBlock.PERIOD)
        if(totals==null) blocks.add(RuleBlock.BASIS)
        else {
            if(totals.unresolved.isNotEmpty()) blocks.add(RuleBlock.UNRESOLVED)
            if(totals.overlaps.isNotEmpty()) blocks.add(RuleBlock.OVERLAP)
        }
        val matched=entries.filter {scope!=null && it.covers(scope,bill)}
        val active=matched.filter {it.validOn(today)}
        when {
            entries.isEmpty() -> blocks.add(RuleBlock.NO_RULE)
            scope==null || RuleBlock.PERIOD in blocks -> Unit
            matched.isEmpty() -> blocks.add(RuleBlock.NO_RULE)
            end!=null && today<end -> blocks.add(RuleBlock.EARLY)
            active.isEmpty() && matched.any {today<it.reviewedFrom} -> blocks.add(RuleBlock.NOT_YET)
            active.isEmpty() -> blocks.add(RuleBlock.EXPIRED)
            active.size>1 -> blocks.add(RuleBlock.AMBIGUOUS)
        }
        if(blocks.isNotEmpty()) return RuleDecision(null,blocks)
        val rule=active.single()
        val trace=rule.quote(requireNotNull(scope),bill,requireNotNull(totals),today)
            ?: return RuleDecision(null,listOf(RuleBlock.RANGE))
        return RuleDecision(rule to trace,emptyList())
    }
}

// Q7 release gate. No owner's verified examples or scope have been received.
internal val approvedRules=RuleBook(emptyList())
internal const val MANUAL_RULE="Ручной ввод"
