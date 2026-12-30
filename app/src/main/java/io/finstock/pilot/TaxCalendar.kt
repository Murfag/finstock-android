package io.finstock.pilot

import java.math.BigInteger
import java.time.LocalDate

// Reconciliation of recorded amounts only. An overpayment on one obligation
// cannot silently cover another one, even when both belong to the same profile.
internal data class TaxCalendar(
    val rows: List<TaxBill>,
    val balance: BigInteger,
    val overpaid: BigInteger,
    val overdue: BigInteger,
    val next: String?,
    val unverified: Int
)

internal fun Taxes.calendar(today: String, business: Boolean?, month: String): TaxCalendar {
    LocalDate.parse(today)
    if (month.isNotEmpty()) java.time.YearMonth.parse(month)
    val rows = latest.filter { bill ->
        (business == null || bill.business == business) &&
            (month.isEmpty() || bill.due.take(7) == month)
    }
    var balance = BigInteger.ZERO
    var overpaid = BigInteger.ZERO
    var overdue = BigInteger.ZERO
    var next: String? = null
    for (bill in rows) {
        val remaining = due(bill).toBigInteger()
        if (remaining.signum() < 0) overpaid -= remaining
        if (remaining.signum() > 0) {
            balance += remaining
            if (bill.due < today) overdue += remaining
            else if (next == null || bill.due < next) next = bill.due
        }
    }
    return TaxCalendar(rows, balance, overpaid, overdue, next, rows.count { !it.confirmed || stale(it) })
}

internal fun BigInteger.calendarMoney(): String =
    toBigDecimal().movePointLeft(2).setScale(2).toPlainString().replace('.', ',') + " ₽"

internal fun taxBalanceLabel(due: Long): String = when {
    due == 0L -> "Оплачено"
    due < 0L -> "Переплата " + due.toBigInteger().abs().calendarMoney()
    else -> "Осталось " + due.toBigInteger().calendarMoney()
}
