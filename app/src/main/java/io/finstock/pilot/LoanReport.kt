package io.finstock.pilot

import java.math.BigInteger

internal const val BANK_SCHEDULE="График кредитов"
internal const val BANK_UNLINKED="Переводы вне графика"
internal const val BANK_PAYMENTS="Платежи по кредитам"

// One row per contractual date. Payments are separate so the same scheduled
// amount never appears twice when an instalment is paid in several transfers.
internal fun Ledger.loanTables(through:String):List<TableData> {
    val loans=bankLoans(through)
    if(loans.isEmpty()) return emptyList()
    val schedule=mutableListOf<List<String?>>()
    val payments=mutableListOf<List<String?>>()
    val unlinked=mutableListOf<List<String?>>()
    fun value(n:BigInteger)=n.toBigDecimal(2).toPlainString()
    fun amount(n:Long)=value(n.toBigInteger())
    for((account,contract,report,pending) in loans) {
        val version=contract.version.toString()
        for(item in pending) {
            val tx=item.entry
            unlinked.add(listOf(tx.revision.day,"Без привязки",amount(item.credit),account.currency,
                account.name,item.source.name,amount(tx.fee),item.source.currency,tx.revision.document,
                tx.revision.version.toString(),version,account.id,item.source.id,through))
        }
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
        if(unlinked.isNotEmpty()) add(TableData(BANK_UNLINKED,listOf("Дата перевода","Состояние",
            "Зачислено","Валюта","Кредит","Откуда","Комиссия","Валюта комиссии","Документ",
            "Версия перевода","Версия договора","Код счёта","Код источника","Дата сверки"),
            unlinked.sortedWith(compareBy<List<String?>> {it[0]}.thenBy {it[8]})))
    }
}

// Keep a metric and its amount on one line whenever the pair fits.
// Only a single overlong fragment (e.g. an account name) needs word wrapping.
internal fun loanPrintLabel(table:String,line:List<String?>,fits:(String)->Boolean={true}):String {
    val fields=buildList<String> {
        add(requireNotNull(line[4])+" · "+line[3])
        add(requireNotNull(line[1]))
        val separate=table==BANK_UNLINKED || table==CARD_UNLINKED
        if(separate) {
            add("откуда "+line[5])
            add("комиссия "+line[6]+" "+line[7])
            add("документ "+line[8]+" · версия "+line[9])
            if(table==CARD_UNLINKED) add("с "+line[10]) else add("версия договора "+line[10])
            add("сверка по "+line[13])
        } else line[5]?.let {add("срок "+it)}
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
        } else if(!separate) {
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
