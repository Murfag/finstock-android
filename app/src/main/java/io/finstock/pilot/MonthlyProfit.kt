package io.finstock.pilot

import java.time.YearMonth

internal enum class ProfitMetric(val title:String) {
    DEALS("Результат сделок"), BEFORE("До налогов"), NET("Чистая прибыль")
}

// Group the signed source rows of the selected report. Replaying stock for
// each month would repeat the valuation and could change the drill-down.
internal fun PeriodResult.monthly(metric:ProfitMetric):List<GroupTotal> {
    val rows=when(metric) {
        ProfitMetric.DEALS -> earned
        ProfitMetric.BEFORE -> breakdown(false)
        ProfitMetric.NET -> breakdown(true)
    }
    return rows.monthlyTotals()
}

internal fun List<Figure>.monthlyTotals()=groupBy {it.day.take(7)}.toSortedMap().map { (month,lines) ->
    GroupTotal(month,lines,lines.sumKnown())
}

internal fun PeriodResult.monthlyExport(last:String,clientOnly:Boolean):List<Figure> {
    val metrics=if(clientOnly) listOf(ProfitMetric.DEALS) else ProfitMetric.entries
    return metrics.flatMap {metric->
        monthly(metric).map {month->
            val end=minOf(last,YearMonth.parse(month.name).atEndOfMonth().toString())
            Figure(end,metric.title,month.value)
        }
    }.sortedBy {it.day}
}
