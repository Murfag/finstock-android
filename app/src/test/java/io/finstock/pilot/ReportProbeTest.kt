package io.finstock.pilot

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** M00 comparison model, intentionally outside the release APK and the live journal. */
private enum class ProbeMovement { EXPENSE, INCOME, EXCHANGE, LOAN }
private data class Item(
    val id: String, val date: LocalDate, val currency: String,
    val path: List<String>, val amount: Long, val kind: ProbeMovement = ProbeMovement.EXPENSE
) {
    init { require(amount > 0 && id.isNotBlank() && currency.isNotBlank() && path.isNotEmpty()) }
}

private fun percent(numerator: Long, denominator: Long): BigDecimal? {
    if (denominator == 0L) return null
    require(denominator > 0)
    return BigDecimal.valueOf(numerator).movePointRight(2)
        .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP)
}

private class Selection(
    entries: List<Item>, currency: String, from: LocalDate, until: LocalDate,
    branch: List<String> = emptyList()
) {
    init {
        require(from < until && currency.isNotBlank())
        require(entries.map { it.id }.toSet().size == entries.size)
    }
    val rows = entries.filter {
        it.kind == ProbeMovement.EXPENSE && it.currency == currency && it.date >= from &&
            it.date < until && it.path.take(branch.size) == branch
    }
    val total = rows.fold(0L) { acc, item -> Math.addExact(acc, item.amount) }
    fun utilization(limit: Long): BigDecimal {
        require(limit > 0)
        return requireNotNull(percent(total, limit))
    }
    fun excess(limit: Long): Long {
        require(limit > 0)
        return (total - limit).coerceAtLeast(0)
    }
}

class ReportProbeTest {
    private val today = LocalDate.of(2026, 12, 30)
    private val tomorrow = today.plusDays(1)
    private val first = Item("a", today, "RUB", listOf("auto","insurance"), minor("300"))
    private val second = first.copy(id="b", path=listOf("auto","service"), amount=minor("700"))
    private fun day(rows: List<Item>, vararg branch: String) =
        Selection(rows, "RUB", today, tomorrow, branch.toList())

    @Test fun parentFiltersTheRowsAndTheDenominator() {
        val rows = listOf(first, second, first.copy(id="c", path=listOf("home","insurance")))
        val parent = day(rows, "auto")
        assertEquals(listOf("a","b"), parent.rows.map { it.id })
        assertEquals(100000L, parent.total)
        assertEquals(BigDecimal("30.00"), percent(day(rows,"auto","insurance").total, parent.total))
        assertEquals(BigDecimal("70.00"), percent(day(rows,"auto","service").total, parent.total))
    }

    @Test fun separateCurrenciesAndMoneyMovements() {
        val rub = first.copy(amount=minor("16999,99"))
        val eur = first.copy(id="e", currency="EUR", amount=minor("2.27"))
        val rows = listOf(rub, second.copy(amount=minor("24394.49")), eur) +
            listOf(ProbeMovement.EXCHANGE, ProbeMovement.LOAN, ProbeMovement.INCOME).map {
                first.copy(id=it.name, kind=it)
            }
        assertEquals(4139448L, day(rows).total)
        assertEquals(BigDecimal("41.07"), percent(rub.amount, day(rows).total))
        assertEquals(listOf(eur), Selection(rows,"EUR",today,tomorrow).rows)
    }

    @Test fun warnWithoutClippingSpendOrCarryingPastTheBoundary() {
        val rows = listOf(first.copy(amount=60000), second.copy(amount=50000),
            second.copy(id="next",date=tomorrow), first.copy(id="last",date=today.minusDays(1)))
        val limit = 100000L
        assertEquals(BigDecimal("60.00"), day(rows.take(1)).utilization(limit))
        assertEquals(BigDecimal("110.00"), day(rows).utilization(limit))
        assertEquals(10000L, day(rows).excess(limit))
        assertEquals(0L, day(rows.take(1)).excess(limit))
        assertThrows(IllegalArgumentException::class.java) { day(rows).utilization(0) }
    }

    @Test fun changeIsNotTheShareOfTheTwoDays() {
        val rows = listOf(first.copy(date=today.minusDays(1),amount=100000), second.copy(amount=120000))
        val before = Selection(rows,"RUB",today.minusDays(1),today).total
        val after = day(rows).total
        assertEquals(20000L, after-before)
        assertEquals(BigDecimal("20.00"), percent(after-before,before))
        assertEquals(BigDecimal("45.45"), percent(before,before+after))
        assertEquals(BigDecimal("54.55"), percent(after,before+after))
        assertEquals(BigDecimal("-16.67"), percent(before-after,after))
        assertNull(percent(after,0))
    }

    @Test fun rejectsDuplicateIdsAndOverflow() {
        assertThrows(IllegalArgumentException::class.java) { day(listOf(first,first)) }
        assertThrows(ArithmeticException::class.java) { day(listOf(first.copy(amount=Long.MAX_VALUE),second)) }
    }
}
