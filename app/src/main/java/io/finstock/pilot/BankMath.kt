package io.finstock.pilot

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

data class RateSpan(val start:LocalDate,val end:LocalDate,val percent:String)
data class InterestPeriod(val start:LocalDate,val end:LocalDate,val principal:Long,val amount:Long)

// Inclusive dates. Movements count at the start of the day, capitalisation the next day.
fun interestPeriods(start:LocalDate,end:LocalDate,opening:Long,rates:List<RateSpan>,changes:Map<LocalDate,Long>,
                    calendar:Int,capitalise:Boolean,minimum:Boolean,monthly:Boolean,roundDaily:Boolean,settled:Set<LocalDate> = emptySet()):List<InterestPeriod> {
    return calculateInterest(start,end,opening,rates,changes,calendar,capitalise,minimum,monthly,roundDaily,settled,null)
}

internal data class InterestDay(
    val date:LocalDate,val percent:String,val yearDays:Int,val movement:Long,val projectedCredit:Long,
    val balance:Long,val basis:Long,val cumulative:Long,val roundedDaily:Long?
)

internal class InterestTrace(val periodEnd:LocalDate) {
    val days=mutableListOf<InterestDay>()
}

// Trace only the requested payout period. The normal projection never builds a
// display row per day. Both paths share the same numerator, denominator and rounding.
internal fun calculateInterest(start:LocalDate,end:LocalDate,opening:Long,rates:List<RateSpan>,
    changes:Map<LocalDate,Long>,calendar:Int,capitalise:Boolean,minimum:Boolean,monthly:Boolean,
    roundDaily:Boolean,settled:Set<LocalDate>,trace:InterestTrace?,
    payoutEnds:List<LocalDate> = emptyList()):List<InterestPeriod> {
    require(!monthly || payoutEnds.isEmpty())
    require(payoutEnds.all {it>=start && it<end} && payoutEnds.zipWithNext().all {(a,b)->a<b})
    require(!end.isBefore(start) && end<=start.plusYears(100) && calendar in listOf(0,360,365,366))
    require(opening>=0 && rates.isNotEmpty())
    val ordered=rates.sortedBy { it.start }
    require(ordered.first().start==start && ordered.last().end==end)
    require(ordered.zipWithNext().all { (a,b) -> a.end.plusDays(1)==b.start })
    val fractions=ordered.map {
        require(it.start<=it.end && it.percent.matches(Regex("[0-9]{1,4}([.,][0-9]{1,8})?")))
        BigDecimal(it.percent.replace(',','.')).movePointLeft(2)
    }
    // A common denominator keeps exact half-cent boundaries across leap years.
    val denominator=(if(calendar==0) 365*366 else calendar).toBigDecimal()
    fun rounded(value:BigDecimal)=value.divide(denominator,0,RoundingMode.HALF_UP)
    val result=mutableListOf<InterestPeriod>()
    var base=opening
    var projected=0L
    var first=start
    var i=0
    while(first<=end) {
        val last=if(monthly) minOf(end,first.withDayOfMonth(first.lengthOfMonth()))
            else payoutEnds.getOrNull(result.size) ?: end
        val capture=trace!=null && last==trace.periodEnd
        var rateIndex=i
        var day=first
        val days=mutableListOf<Pair<Long,BigDecimal>>()
        while(day<=last) {
            if(day>ordered[i].end) i++
            base=Math.addExact(base,changes[day] ?: 0L)
            require(base>=0)
            val year=if(calendar==0) day.lengthOfYear() else calendar
            days.add(base to fractions[i]*(denominator/year.toBigDecimal()))
            day=day.plusDays(1)
        }
        val floor=days.minOf { it.first }
        var accrued=BigDecimal.ZERO
        var cursor=first
        for((balance,rate) in days) {
            val principal=if(minimum) floor else balance
            val value=principal.toBigDecimal()*rate
            val credited=if(roundDaily) rounded(value) else value
            accrued+=credited
            if(capture && trace!=null) {
                if(cursor>ordered[rateIndex].end) rateIndex++
                val running=if(roundDaily) accrued else rounded(accrued)
                trace.days.add(InterestDay(cursor,ordered[rateIndex].percent,
                    if(calendar==0) cursor.lengthOfYear() else calendar,changes[cursor] ?: 0L,
                    if(cursor==first) projected else 0L,balance,principal,running.longValueExact(),
                    if(roundDaily) credited.longValueExact() else null))
                cursor=cursor.plusDays(1)
            }
        }
        val interest=(if(roundDaily) accrued else rounded(accrued)).longValueExact()
        result.add(InterestPeriod(first,last,if(minimum) floor else days.first().first,interest))
        projected=if(capitalise && last !in settled) interest else 0L
        base=Math.addExact(base,projected)
        first=day
    }
    return result
}
