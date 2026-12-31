package io.finstock.pilot

import java.time.YearMonth

// Only charges already present in the report may move. A future confirmation
// (including future direct costs) cannot leak into a historical report.
internal data class LossTiming(val confirmed:List<Figure>,val issued:List<Figure>,val moved:List<Figure>) {
    fun monthly(last:String):List<Figure> {
        val actual=confirmed.groupBy {it.day.take(7)}
        val alternative=issued.groupBy {it.day.take(7)}
        return (actual.keys+alternative.keys).sorted().flatMap {month->
            val day=minOf(last,YearMonth.parse(month).atEndOfMonth().toString())
            listOf(Figure(day,"Чистая прибыль · по подтверждению",actual[month].orEmpty().sumKnown()),
                Figure(day,"Для сравнения · по списанию",alternative[month].orEmpty().sumKnown()))
        }
    }
}

internal fun Analytics.lossTiming(first:String,period:PeriodResult):LossTiming? {
    if(period.common.none {it.origin==ReportOrigin.LOSS}) return null
    val actual=period.breakdown(true)
    val moved=mutableListOf<Figure>()
    val alternative=actual.mapNotNull {line->
        if(line.origin!=ReportOrigin.LOSS) return@mapNotNull line
        val day=stageDebits[line.document].orEmpty().map {it.day}.distinct().singleOrNull()
            ?: return@mapNotNull line
        if(day>=line.day) return@mapNotNull line
        val caption=line.title+" · списано "+dateLabel(day)+" · подтверждено "+dateLabel(line.day)
        moved.add(line.copy(title=caption+if(day<first) " · списание до периода" else ""))
        if(day<first) null else line.copy(day=day,title=caption)
    }
    return if(moved.isEmpty()) null else LossTiming(actual,alternative,moved)
}
