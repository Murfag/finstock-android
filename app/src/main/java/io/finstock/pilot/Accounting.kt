package io.finstock.pilot

import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDate

/** Prototype. RUB and USD both use two fractional digits. */
fun minor(input: String): Long {
    val s = input.trim().replace(',', '.')
    require(Regex("[0-9]{1,12}([.][0-9]{1,2})?").matches(s))
    return BigDecimal(s).movePointRight(2).longValueExact().also { require(it > 0) }
}

fun display(minor: Long) = BigDecimal.valueOf(minor, 2).toPlainString().replace('.', ',')

// Largest remainder with a stable tie break in document line order.
fun allocate(cost: Long, weights: List<Long>): List<Long> {
    require(cost >= 0 && weights.isNotEmpty() && weights.all { it > 0 })
    val total = weights.fold(BigInteger.ZERO) { a, b -> a + b.toBigInteger() }
    val parts = weights.map { (cost.toBigInteger() * it.toBigInteger()).divideAndRemainder(total) }
    val values = parts.map { it[0].longValueExact() }.toMutableList()
    val order = weights.indices.sortedByDescending { parts[it][1] }
    repeat((cost - values.sum()).toInt()) { values[order[it]]++ }
    return values
}

data class Lot(val id: String, val grams: Long, val cost: Long?) {
    init { require(grams > 0 && (cost == null || cost >= 0)) }
    fun consume(amount: Long): Pair<Long, Lot?> {
        require(amount in 1..grams)
        val known = requireNotNull(cost) { "Неизвестна закупочная стоимость" }
        if (amount == grams) return known to null
        val (used, left) = allocate(known, listOf(amount, grams - amount))
        return used to copy(grams = grams - amount, cost = left)
    }
}

data class Payment(val id: String, val date: LocalDate, val amount: Long)
data class Sale(val price: Long, val cost: Long, val delivery: LocalDate? = null,
                val payments: List<Payment> = emptyList()) {
    val paid = payments.fold(0L) { acc, p -> Math.addExact(acc, p.amount) }
    init {
        require(price > 0 && cost >= 0 && paid <= price)
        require(payments.all { it.amount > 0 && it.id.isNotBlank() })
        require(payments.distinctBy { it.id }.size == payments.size)
    }
    val debt get() = if (delivery != null) price - paid else 0L
    val date get() = if (delivery != null && paid == price)
        maxOf(delivery, payments.maxOf { it.date }) else null
    val forecast get() = price - cost
    val profit get() = if (date != null) forecast else 0L
}

data class Report(val business: Long, val personal: Long, val inventory: Long,
                  val beforeTax: Long, val net: Long, val sale: Sale)

// M00 fixture, separate from the user's journal.
fun example(): Report {
    val freight = allocate(40000, listOf(10000L, 10000L))
    val rolls = freight.mapIndexed { i, f -> Lot("R$i", 10000, 18000L * 10 + f) }
    val (used, rest) = rolls.first().consume(10000)
    check(rest == null)
    val products = allocate(used, listOf(200L * 500, 250L * 400))
    val ship = LocalDate.of(2026, 1, 4)
    val sale = Sale(600000, products.sum(), ship, listOf(
        Payment("A", ship, 200000), Payment("B", ship.plusDays(2), 400000)
    ))
    val rent = 80000L
    val tax = 20000L
    val transfer = 150000L
    val business = 5000000L - rolls.sumOf { it.cost!! } + sale.paid - rent - tax - transfer
    return Report(business, 1000000L + transfer, rolls.last().cost!!,
        sale.profit - rent, sale.profit - rent - tax, sale)
}
