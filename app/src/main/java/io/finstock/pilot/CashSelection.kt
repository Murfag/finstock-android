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

// Category labels can be edited or reused in both trees. Select by ID only.
internal data class CashBranch(val id:String,val kind:Int,val path:String) {
    val label get()=(if(kind==0) "Расходы" else "Доходы")+" · "+path
}

internal data class CashSelection(
    val account:String="",
    val purpose:CashPurpose=CashPurpose.ALL,
    val tag:MovementTag=MovementTag(),
    val branch:CashBranch?=null
) {
    val limited get()=purpose!=CashPurpose.ALL || tag.value!=null || branch!=null

    // Opening/closing balances always explain the entire account. Purpose
    // belongs to a posting, not the wallet used to pay for it.
    fun applyTo(periods:List<WalletPeriod>,group:String):CashView {
        val money=periods.moneyAccounts()
        val names=linkedSetOf<String>()
        val branches=linkedMapOf<String,CashBranch>()
        val movements=linkedMapOf<String,List<CashLine>>()
        val balances=mutableListOf<WalletPeriod>()
        val lines=mutableListOf<CashLine>()
        for(period in money) {
            val selected=account.isEmpty() || period.wallet.id==account
            val matches=mutableListOf<CashLine>()
            for(line in period.entries) {
                val tags=if(line.tags.isBlank()) emptyList<String>() else splitTags(line.tags).toList()
                names.addAll(tags)
                for(node in line.path) branches[node.id]=node
                if(branch!=null && line.path.none {it.id==branch.id}) continue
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
        return CashView(balances,choices,movements,sections,groupCashLines(lines,group),
            branches.values.sortedWith(compareBy<CashBranch> {it.kind}.thenBy {it.path.lowercase()}))
    }
}

internal data class CashView(
    val balances:List<WalletPeriod>,
    val tags:List<MovementTag>,
    val movements:Map<String,List<CashLine>>,
    val sections:Map<Int,List<Figure>>,
    val groups:CashGroups,
    val branches:List<CashBranch> = emptyList()
)
