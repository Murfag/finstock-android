package io.finstock.pilot

import org.junit.Test
import org.junit.Assert.*
import java.time.LocalDate

class BankMathTest {
    private val start=LocalDate.of(2026,1,30)
    private val terms=listOf(RateSpan(start,start.plusDays(1),"10"),RateSpan(start.plusDays(2),start.plusDays(3),"20"))
    private val principal=3650000L
    private fun calculate(intervals:List<RateSpan> = terms,cap:Boolean=false,delta:Map<LocalDate,Long> = emptyMap(),
                          minimum:Boolean=false)=interestPeriods(start,start.plusDays(3),principal,intervals,delta,
        calendar=365,capitalise=cap,minimum=minimum,monthly=true,roundDaily=false)

    @Test fun boundariesAndCapitalisation() {
        assertEquals(listOf(2000L,4000L),calculate().map { it.amount })
        assertEquals(listOf(2000L,4002L),calculate(cap=true).map { it.amount })
        assertEquals(3652000L,calculate(cap=true).last().principal)
        assertEquals(listOf(1500L,2000L),calculate(delta=mapOf(start.plusDays(1) to -principal/2)).map { it.amount })
        assertEquals(listOf(1000L,2000L),calculate(delta=mapOf(start.plusDays(1) to -principal/2),minimum=true).map { it.amount })
    }

    @Test fun missingOrOverlappingRates() {
        assertTrue(runCatching { calculate(terms.take(1)) }.isFailure)
        assertTrue(runCatching { calculate(terms + terms.first()) }.isFailure)
        assertTrue(runCatching { calculate(delta=mapOf(start to -principal-1)) }.isFailure)
    }

    @Test fun leapYear() {
        val date=LocalDate.of(2024,2,29)
        val period=interestPeriods(date,date,3660000,listOf(RateSpan(date,date,"10")),emptyMap(),
            calendar=0,capitalise=false,minimum=false,monthly=false,roundDaily=false)
        assertEquals(1000L,period.single().amount)
    }

    @Test fun dailyTraceUsesEachYearAndOneMinimumAcrossRates() {
        val first=LocalDate.of(2023,12,31)
        val end=first.plusDays(2)
        val trace=InterestTrace(end)
        val p=calculateInterest(first,end,3660000L,listOf(RateSpan(first,first,"10"),
            RateSpan(first.plusDays(1),end,"20,0")),mapOf(end to -1830000L),0,false,true,false,false,emptySet(),trace)
        val rows=trace.days
        assertEquals(listOf(365,366,366),rows.map {it.yearDays})
        assertEquals(listOf("10","20,0","20,0"),rows.map {it.percent})
        assertEquals(listOf(3660000L,3660000L,1830000L),rows.map {it.balance})
        assertTrue(rows.all {it.basis==1830000L && it.roundedDaily==null})
        assertEquals(listOf(501L,1501L,2501L),rows.map {it.cumulative})
        assertEquals(p.single().amount,rows.last().cumulative)
    }

    @Test fun halfKopeckIsRoundedOnlyAtTheConfiguredBoundary() {
        val end=start.plusDays(1)
        fun days(daily:Boolean):List<InterestDay> {
            val trace=InterestTrace(end)
            val rates=listOf(RateSpan(start,end,"10"))
            val calc=calculateInterest(start,end,1825L,rates,emptyMap(),365,false,false,false,daily,emptySet(),trace)
            assertEquals(interestPeriods(start,end,1825L,rates,emptyMap(),365,false,false,false,daily),calc)
            return trace.days
        }
        val once=days(false)
        assertTrue(once.all {it.roundedDaily==null})
        assertEquals(listOf(1L,1L),once.map {it.cumulative})
        val daily=days(true)
        assertEquals(listOf(1L,1L),daily.map {it.roundedDaily})
        assertEquals(listOf(1L,2L),daily.map {it.cumulative})
    }
}
