package io.finstock.pilot

import java.math.BigInteger

internal const val BANK_SCHEDULE="График кредитов"
internal const val BANK_PAYMENTS="Платежи по кредитам"

// One row per contractual date. Payments are separate so the same scheduled
// amount never appears twice when an instalment is paid in several transfers.
internal fun Ledger.loanTables(through:String):List<TableData> {
    val loans=bankLoans(through)
    if(loans.isEmpty()) return emptyList()
    val schedule=mutableListOf<List<String?>>()
    val payments=mutableListOf<List<String?>>()
    fun value(n:BigInteger)=n.toBigDecimal(2).toPlainString()
    fun amount(n:Long)=value(n.toBigInteger())
    for((account,contract,report) in loans) {
        val version=contract.version.toString()
        if(report==null) {
            schedule.add(listOf(through,"Нужны данные договора",null,account.currency,account.name,
                null,null,null,null,null,null,null,null,version,account.id))
            continue
        }
        for(row in report.rows) {
            val plan=row.plan
            val state=when {
                row.outstanding.signum()==0->"Основной долг погашен"
                plan.date<through->"Просрочено"
                plan.date==through->"Срок сегодня"
                else->"Будущий срок"
            }
            schedule.add(listOf(through,state,value(row.outstanding),account.currency,account.name,
                plan.date,amount(plan.principal),amount(plan.interest),value(row.paid),value(row.fees),
                row.gapAtDue?.let(::amount),row.completed,value(row.excess),version,account.id))
            for(entry in row.payments) {
                payments.add(listOf(entry.revision.day,"Погашение",amount(requireNotNull(entry.received)),
                    account.currency,account.name,plan.date,amount(entry.fee),entry.revision.document,
                    entry.revision.version.toString(),version,account.id))
            }
        }
    }
    return buildList {
        add(TableData(BANK_SCHEDULE,listOf("Дата сверки","Состояние","Остаток долга","Валюта","Кредит",
            "Срок","План долга","План процентов","Погашено","Проценты и комиссии","Недоплата в срок",
            "Дата погашения","Сверх графика","Версия договора","Код счёта"),schedule))
        if(payments.isNotEmpty()) add(TableData(BANK_PAYMENTS,listOf("Дата платежа","Назначение",
            "Основной долг","Валюта","Кредит","Срок","Проценты и комиссии","Документ","Версия платежа",
            "Версия договора","Код счёта"),payments.sortedBy {it[0]}))
    }
}

// Keep a metric and its amount on one line whenever the pair fits.
// Only a single overlong fragment (e.g. an account name) needs word wrapping.
internal fun loanPrintLabel(table:String,line:List<String?>,fits:(String)->Boolean={true}):String {
    val fields=buildList<String> {
        add(requireNotNull(line[4])+" · "+line[3])
        add(requireNotNull(line[1]))
        line[5]?.let {add("срок "+it)}
        if(table==BANK_SCHEDULE) {
            if(line[5]!=null) {
                add("план долга "+line[6])
                add("план процентов "+line[7])
                add("погашено "+line[8])
                add("проценты и комиссии "+line[9])
                line[10]?.let {add("не хватало в срок "+it)}
                line[11]?.let {add("погашено "+it)}
                if(line[12]!="0.00") add("сверх графика "+line[12])
            }
            add("версия договора "+line[13])
        } else {
            require(table==BANK_PAYMENTS)
            add("проценты и комиссии "+line[6])
            add("документ "+line[7]+" · версия "+line[8])
            add("версия договора "+line[9])
        }
    }
    return groupPrintFields(fields,fits)
}

internal fun groupPrintFields(fields:List<String>,fits:(String)->Boolean):String {
    val lines=mutableListOf<String>()
    var current=""
    for(field in fields) {
        val part=field.replace('\n',' ').replace('\r',' ')
        val joined=if(current.isEmpty()) part else current+" · "+part
        if(current.isNotEmpty() && !fits(joined)) {
            lines.add(current)
            current=part
        } else current=joined
    }
    lines.add(current)
    return lines.joinToString("\n")
}
