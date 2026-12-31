package io.finstock.pilot

internal enum class CashPurpose(val label:String,val business:Boolean?) {
    ALL("Все операции",null), PERSONAL("Личные",false), BUSINESS("ИП",true)
}

// A tag may literally be called "Без меток". Keep the two filter states distinct.
internal data class MovementTag(val value:String?=null) {
    val label get()=when(value) {
        null -> "Все метки"
        "" -> "Без меток"
        else -> "«"+value+"»"
    }
}

internal data class CashSelection(
    val account:String="",
    val purpose:CashPurpose=CashPurpose.ALL,
    val tag:MovementTag=MovementTag()
) {
    val limited get()=purpose!=CashPurpose.ALL || tag.value!=null

    // Opening/closing balances always explain the entire account. Purpose
    // belongs to a posting, not the wallet used to pay for it.
    fun applyTo(periods:List<WalletPeriod>,group:String):CashView {
        val money=periods.moneyAccounts()
        val names=linkedSetOf<String>()
        val movements=linkedMapOf<String,List<CashLine>>()
        val balances=mutableListOf<WalletPeriod>()
        val lines=mutableListOf<CashLine>()
        for(period in money) {
            val selected=account.isEmpty() || period.wallet.id==account
            val matches=mutableListOf<CashLine>()
            for(line in period.entries) {
                val tags=if(line.tags.isBlank()) emptyList<String>() else splitTags(line.tags).toList()
                names.addAll(tags)
                if(!selected || (purpose.business!=null && line.business!=purpose.business)) continue
                val requested=tag.value
                if(requested!=null && (if(requested.isEmpty()) tags.isNotEmpty()
                    else tags.none {it.equals(requested,true)})) continue
                matches.add(line)
            }
            if(selected) {
                balances.add(period)
                movements[period.wallet.id]=matches
                lines.addAll(matches)
            }
        }
        val choices=names.distinctBy {it.lowercase()}.sortedWith(String.CASE_INSENSITIVE_ORDER).map {MovementTag(it)}
        val sections=lines.groupBy({it.kind},{it.figure})
        return CashView(balances,choices,movements,sections,groupCashLines(lines,group))
    }
}

internal data class CashView(
    val balances:List<WalletPeriod>,
    val tags:List<MovementTag>,
    val movements:Map<String,List<CashLine>>,
    val sections:Map<Int,List<Figure>>,
    val groups:CashGroups
)
