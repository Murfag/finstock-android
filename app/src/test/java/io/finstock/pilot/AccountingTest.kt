package io.finstock.pilot

import org.junit.Test
import org.junit.Assert.*
import java.time.LocalDate

class AccountingTest {
    private val d = LocalDate.of(2026,1,4)
    private val part = Payment("A", d, 200000)
    private val rest = Payment("B", d.plusDays(2), 400000)

    @Test fun money() {
        assertEquals(1234L, minor("12,34"))
        assertEquals(1234L, minor("12.34"))
        for (invalid in listOf("", "0", "0,00", "-1", "1.001", "1e9", "2..2"))
            assertTrue(runCatching { minor(invalid) }.isFailure)
    }
    @Test fun allocation() {
        assertEquals(listOf(20000L,20000L), allocate(40000, listOf(10000L,10000L)))
        assertEquals(listOf(34L,33L,33L), allocate(100, listOf(1L,1L,1L)))
        assertEquals(listOf(100000L,100000L), allocate(200000, listOf(200L*500,250L*400)))
        assertEquals(500L, 100000L / 200)
        assertEquals(400L, 100000L / 250)
    }
    @Test fun stockAtActualCost() {
        val a = Lot("A",10000,180000)
        val b = Lot("B",10000,210000)
        assertEquals(90000L, a.consume(5000).first)
        val (cost, left) = b.consume(5000)
        assertEquals(105000L,cost)
        assertEquals(Lot("B",5000,105000), left)
        assertNull(left!!.consume(5000).second)
        assertTrue(runCatching { left.consume(5001) }.isFailure)
        assertTrue(runCatching { Lot("C",2000,null).consume(1) }.isFailure)
    }
    @Test fun recognition() {
        val sale = Sale(600000,200000,d,listOf(part))
        assertEquals(400000L, sale.debt)
        assertEquals(400000L, sale.forecast)
        assertEquals(0L, sale.profit)
        val full = sale.copy(payments = listOf(rest,part))
        assertEquals(400000L, full.profit)
        assertEquals(rest.date, full.date)
        assertEquals(100000L, full.profit / 4)
        assertEquals(0L, full.debt)
        assertEquals(0L, full.copy(delivery = null).profit)
        assertEquals(d.plusDays(9),full.copy(delivery = d.plusDays(9)).date)
        assertTrue(runCatching { sale.copy(payments=listOf(part,part)) }.isFailure)
        assertTrue(runCatching { full.copy(price=599999) }.isFailure)
    }
    @Test fun noDoubleCount() {
        val r = example()
        assertEquals(4950000L, r.business)
        assertEquals(1150000L, r.personal)
        assertEquals(320000L, r.beforeTax)
        assertEquals(300000L, r.net)
        assertEquals(200000L, r.inventory)
        assertEquals(r.net, r.business + r.personal - 6000000L + r.inventory)
        assertEquals(2, r.sale.payments.size)
    }
    @Test fun transferIsOneRecord() {
        val fx = Entry("t","2026-01-03","Обмен",-830000,10000,2)
        assertEquals(170000L, 1000000L + fx.rub)
        assertEquals(10000L,fx.usd)
        assertTrue(runCatching { fx.copy(usd=0) }.isFailure)
        assertTrue(runCatching { fx.copy(kind=1) }.isFailure)
    }
}
