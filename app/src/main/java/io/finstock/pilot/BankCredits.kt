package io.finstock.pilot

// An unassigned credit affects the account but no scheduled payment or
// statement. Credit and fee can have different currencies.
internal data class UnlinkedCredit(val entry:Posted,val source:Wallet) {
    val credit=requireNotNull(entry.received)
}

internal fun Ledger.unlinkedCredits(through:String,terms:List<Contract>):Map<String,List<UnlinkedCredit>> {
    // Keep one window per account, regardless of competing statements.
    val starts=terms.groupBy {it.wallet}.mapValues {(_,rows)->rows.minOf {it.start}}
    val first=starts.values.minOrNull() ?: return emptyMap()
    val sources=wallets.associateBy {it.id}
    val linked=settlements.mapTo(hashSetOf()) {it.document}
    val rows=mutableMapOf<String,MutableList<UnlinkedCredit>>()
    for(entry in inPeriod(first..through)) {
        val target=entry.target ?: continue
        val start=starts[target] ?: continue
        val rev=entry.revision
        if(rev.kind!=2 || rev.day<start || rev.document in linked) continue
        rows.getOrPut(target) {mutableListOf()}.add(UnlinkedCredit(entry,sources.getValue(entry.wallet)))
    }
    val order=compareByDescending<UnlinkedCredit> {it.entry.revision.day}.thenBy {it.entry.revision.document}
    return rows.mapValues {it.value.sortedWith(order)}
}

internal const val CARD_UNLINKED="Переводы без выписки"

internal fun CardOverview.pendingTable(through:String):TableData? {
    if(pending.isEmpty()) return null
    val rows=pending.flatMap {group->
        group.entries.map {item->
            val tx=item.entry
            listOf(tx.revision.day,"Вне выписок",item.credit.toBigInteger().toBigDecimal(2).toPlainString(),
                group.wallet.currency,group.wallet.name,item.source.name,tx.fee.toBigInteger().toBigDecimal(2).toPlainString(),
                item.source.currency,tx.revision.document,tx.revision.version.toString(),group.start,
                group.wallet.id,item.source.id,through)
        }
    }.sortedWith(compareBy<List<String>> {it[0]}.thenBy {it[8]})
    return TableData(CARD_UNLINKED,listOf("Дата перевода","Состояние","Зачислено","Валюта","Карта",
        "Откуда","Комиссия","Валюта комиссии","Документ","Версия перевода","Начало сверки",
        "Код карты","Код источника","Дата сверки"),rows)
}
