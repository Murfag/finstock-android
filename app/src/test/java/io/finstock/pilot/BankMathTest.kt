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
}
