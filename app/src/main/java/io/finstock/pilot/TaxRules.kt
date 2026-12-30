package io.finstock.pilot

import java.math.RoundingMode
import java.time.LocalDate

// Approved rates are bundled with the executable, never read from a workbook.
// The demonstration calculation belongs to the test source set only.
internal data class RuleControl(val income:Long,val expenses:Long,val expected:Long)

internal data class RuleTrace(val base:Long,val standard:Long,val minimum:Long) {
    val total get()=maxOf(standard,minimum)
}

internal class AnnualRule(
    val version:String, val year:Int, val direction:String, val scopeSource:String,
    val officialSource:String, val conditions:String, val exclusions:String, val reviewedThrough:LocalDate,
    val rateBasisPoints:Int, val minimumBasisPoints:Int, val reviewId:String, examples:List<RuleControl>
) {
    init {
        require(version.matches(Regex("[A-Za-z0-9._-]{1,48}")))
        require(year in 2000..9999 && direction.isNotBlank() && scopeSource.isNotBlank())
        require(officialSource.startsWith("https://www.nalog.gov.ru/"))
        require(conditions.isNotBlank() && exclusions.isNotBlank() && reviewId.isNotBlank())
        require(rateBasisPoints in 1..10000 && minimumBasisPoints in 1..10000)
        require(examples.isNotEmpty())
        val controls=examples.map {
            calculate(it.income,it.expenses).also {value->require(value.total==it.expected)}
        }
        require(controls.any {it.standard>it.minimum} && controls.any {it.standard<it.minimum})
    }
    fun covers(scope:TaxScope,h:TaxBill)=scope.covers(h) && h.business && h.regime==regimes[0] &&
        scope.source==scopeSource && scope.direction==direction && h.start=="$year-01-01" && h.end=="$year-12-31"

    private fun calculate(income:Long,expenses:Long):RuleTrace {
        require(income>=0 && expenses>=0)
        val base=(income-expenses).coerceAtLeast(0)
        // Kopecks * basis points / (100 kopecks per ruble * 10000 bp).
        fun wholeRubles(value:Long,points:Int)=value.toBigDecimal().multiply(points.toBigDecimal())
            .movePointLeft(6).setScale(0,RoundingMode.HALF_UP).movePointRight(2).longValueExact()
        return RuleTrace(base,wholeRubles(base,rateBasisPoints),wholeRubles(income,minimumBasisPoints))
    }

    fun quote(scope:TaxScope,h:TaxBill,basis:BasisSummary,today:LocalDate):RuleTrace? {
        if(!covers(scope,h) || today>reviewedThrough || today<LocalDate.parse(h.end) ||
            basis.unresolved.isNotEmpty() || basis.overlaps.isNotEmpty()) return null
        return runCatching {calculate(basis.income,basis.expenses)}.getOrNull()
    }

    // Restoration checks the recorded calculation even when the version has
    // expired or source movements have since been amended.
    fun verifyStored(scope:TaxScope,h:TaxBill,items:List<Pair<TaxBasis,Posted>>):RuleTrace {
        require(covers(scope,h) && h.rule==version && items.isNotEmpty())
        require(items.distinctBy {it.first.document}.size==items.size)
        var income=0L
        var expense=0L
        for((item,tx) in items) {
            require(item.bill==h.id && item.version==h.version && item.revision==tx.revision.version &&
                item.document==tx.revision.document && !tx.revision.voided && tx.revision.kind in 0..1)
            if(!item.included) continue
            if(tx.revision.kind==1) income=Math.addExact(income,item.amount)
            else expense=Math.addExact(expense,item.amount)
        }
        return calculate(income,expense).also {require(it.total==h.amount)}
    }
}

internal class RuleBook(private val entries:List<AnnualRule>) {
    init {require(entries.distinctBy {it.version}.size==entries.size)}
    fun byId(id:String)=entries.singleOrNull {it.version==id}
    fun available(scope:TaxScope?,bill:TaxBill,totals:BasisSummary?,today:LocalDate):Pair<AnnualRule,RuleTrace>? {
        if(scope==null || totals==null) return null
        return entries.mapNotNull {rule->rule.quote(scope,bill,totals,today)?.let {rule to it}}.singleOrNull()
    }
}

// Q7 release gate. No owner's verified examples or scope have been received.
internal val approvedRules=RuleBook(emptyList())
internal const val MANUAL_RULE="Ручной ввод"
