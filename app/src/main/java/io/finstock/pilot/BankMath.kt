package io.finstock.pilot

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

data class RateSpan(val start:LocalDate,val end:LocalDate,val percent:String)
data class InterestPeriod(val start:LocalDate,val end:LocalDate,val principal:Long,val amount:Long)

// Inclusive dates. Movements count at the start of the day, capitalisation the next day.
fun interestPeriods(start:LocalDate,end:LocalDate,opening:Long,rates:List<RateSpan>,changes:Map<LocalDate,Long>,
                    calendar:Int,capitalise:Boolean,minimum:Boolean,monthly:Boolean,roundDaily:Boolean,settled:Set<LocalDate> = emptySet()):List<InterestPeriod> {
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
    var first=start
    var i=0
    while(first<=end) {
        val last=if(monthly) minOf(end,first.withDayOfMonth(first.lengthOfMonth())) else end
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
        for((balance,rate) in days) {
            val value=(if(minimum) floor else balance).toBigDecimal()*rate
            accrued+=if(roundDaily) rounded(value) else value
        }
        val interest=(if(roundDaily) accrued else rounded(accrued)).longValueExact()
        result.add(InterestPeriod(first,last,if(minimum) floor else days.first().first,interest))
        if(capitalise && last !in settled) base=Math.addExact(base,interest)
        first=day
    }
    return result
}
