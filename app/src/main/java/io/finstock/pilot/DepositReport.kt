package io.finstock.pilot

import java.time.LocalDate

internal const val INTEREST_SHEET="Проценты по периодам"

internal fun ModelPeriod.paymentState(through:String)=when {
    actual!=null -> "Зачислено"
    date>through -> "Будущий период"
    else -> "Без подтверждения"
}

// Keep each currency and contract separate. Missing rates or a negative base
// must not turn an unknown forecast into income or prevent another report.
internal fun Ledger.depositTable(day:String):TableData? {
    // Closed deposits still have a contractual history. The closing transfer
    // is not an interest payment and must never erase past paid periods.
    val accounts=wallets.filterNot {it.isLoanSettlement}.associateBy {it.id}
    val active=contracts.groupBy {it.wallet}.values.map {it.maxBy {c->c.version}}
        .filter {it.wallet in accounts && (it.type==SAVINGS || it.type==DEPOSIT) && it.start<=day}
        .sortedWith(compareBy<Contract> {accounts.getValue(it.wallet).name}.thenBy {it.wallet})
    if(active.isEmpty()) return null
    val snapshot=depositSnapshot(day)
    val entries=snapshot.live.associateBy {it.revision.document}
    val links=settlements.filter {it.period!="CLOSE"}.associateBy {it.wallet to it.period}
    val rows=mutableListOf<List<String?>>()
    fun value(n:Long?)=n?.let {java.math.BigDecimal.valueOf(it,2).toPlainString()}
    for(c in active) {
        val account=accounts.getValue(c.wallet)
        val periods=if(c.terms.isBlank()) null else try {
            c.projection(snapshot)
        } catch(_:IllegalArgumentException) {null} catch(_:ArithmeticException) {null}
        if(periods==null) {
            rows.add(listOf(day,"Проверьте условия и остаток",null,account.currency,account.name,
                c.start,c.end,null,null,null,null,null,null,c.version.toString(),c.wallet,c.type))
            // Preserve verified journal amounts even when an intervening
            // negative balance prevents modelling the remaining schedule.
            for(link in links.values.filter {it.wallet==c.wallet}.sortedBy {it.period}) {
                val payment=entries[link.document] ?: continue
                rows.add(listOf(day,"Зачислено без пересчёта",value(payment.amount),account.currency,account.name,
                    null,link.period,value(link.forecast),value(payment.amount-link.forecast),payment.revision.day,
                    null,link.document,payment.revision.version.toString(),c.version.toString(),c.wallet,c.type))
            }
            continue
        }
        var start=c.start
        for(period in periods) {
            val link=links[c.wallet to period.date]
            val payment=entries[link?.document]
            val difference=period.actual?.let {it-period.expected}
            rows.add(listOf(day,period.paymentState(day),value(period.actual),account.currency,account.name,
                start,period.date,value(period.expected),value(difference),period.paidDay,
                value(period.recalculated),payment?.revision?.document,payment?.revision?.version?.toString(),
                c.version.toString(),c.wallet,c.type))
            start=LocalDate.parse(period.date).plusDays(1).toString()
        }
    }
    return TableData(INTEREST_SHEET,listOf("Дата сверки","Состояние","Зачислено","Валюта","Счёт",
        "С начала периода","Конец периода","План выплаты","Отклонение","Дата зачисления",
        "По текущим условиям","Документ","Версия операции","Версия договора","Код счёта","Продукт"),rows)
}

internal fun interestPrintLabel(line:List<String?>,fits:(String)->Boolean)=groupPrintFields(
    listOfNotNull(line[4]+" · "+line[3],line[1],line[5]?.let {it+" — "+line[6]} ?: ("период по "+line[6]),
        line[7]?.let {"план выплаты "+it},line[9]?.let {"зачислено "+it},
        line[8]?.let {"отклонение "+it},
        line[10]?.takeIf {it!=line[7]}?.let {"по текущим условиям "+it},
        "версия договора "+line[13]),fits)
