package io.finstock.pilot

/** Common structural rules for the rehearsal and the two read-only snapshots.
 * Unknown status, currency overrides, cut-off and booking are handled by the caller. */
internal fun PmRow.linkProblem(a:PmRow?,b:PmRow?,tied:Set<String>):String? = when {
    a==null && b==null -> "Нет обеих операций"
    a==null -> "Не найдено списание"
    b==null -> "Не найдено зачисление"
    a.id==b.id -> "Одна операция с обеих сторон"
    a["type"]!="2" || b["type"]!="1" -> "Проверьте направление списания и зачисления"
    a["source"]!="1" || b["source"]!="1" -> "Движение не относится к переводам"
    a.active!=b.active || a.active!=active -> "Статусы перевода и операций различаются"
    a["accountId"]==b["accountId"] -> "Один и тот же счёт с обеих сторон"
    a.id in tied || b.id in tied -> "Операция также связана с займом"
    !runCatching {a.time()==b.time()}.getOrDefault(false) -> "Проверьте дату и время обеих операций"
    else -> null
}

internal data class PmTransferReview(
    val active:Int,
    val inactive:Int,
    val problems:List<String>,
    val entries:List<String>,
    val uncertain:Set<String>,
    val accounts:List<String>
)

/** One pass to count references, so a reused movement marks every affected
 * pair, including the first one. Never repair by matching dates or amounts. */
internal fun inspectPmTransfers(rows:List<PmRow>,accounts:Map<String,PmRow>,
                                currencies:Map<String,PmRow>):PmTransferReview {
    val moves=rows.filter {it.section=="transactions"}.associateBy {it.id}
    val tied=rows.filter {it.section=="arrear_transaction_relations"}.map {it["transactionId"]}.toSet()
    val links=rows.filter {it.section=="transfers"}
    val uses=links.asSequence().flatMap {sequenceOf(it["transactionIdFrom"],it["transactionIdTo"])}
        .groupingBy {it}.eachCount()
    val codes=currencies.mapValues {(_,row)->runCatching {row.currency(emptyMap())}.getOrNull()}
    val uncertain=mutableSetOf<String>()
    val problems=mutableListOf<String>()
    val entries=mutableListOf<String>()
    val totals=linkedMapOf<String,PmFlow>()
    fun include(account:PmRow,kind:Int,amount:Long) {
        totals[account.id]=(totals[account.id] ?: PmFlow()).add(kind,amount)
    }
    var active=0
    var inactive=0
    fun describe(id:String):String {
        val m=moves[id] ?: return "ID "+id.ifBlank {"не указан"}.take(128)
        val account=m["accountId"]
        val name=accounts[account]
        val code=name?.let {codes[it["currencyId"]]}
        return "№ "+m.line+" · ID "+id+" · счёт "+account.take(128)+" · "+
            name?.get("name").orEmpty().take(48)+" · "+m["sum"].take(36)+" "+(code ?: "?")
    }
    for(p in links) {
        val from=p["transactionIdFrom"]
        val to=p["transactionIdTo"]
        val a=moves[from]
        val b=moves[to]
        val key="Перевод № "+p.line+" · ID "+p["id"].ifBlank {"не указан"}
        val detail="\nСписание · "+describe(from)+"\nЗачисление · "+describe(to)
        val left=a?.let {accounts[it["accountId"]]}
        val right=b?.let {accounts[it["accountId"]]}
        val source=left?.let {codes[it["currencyId"]]}
        val target=right?.let {codes[it["currencyId"]]}
        val debit=runCatching {a?.minor("sum")}.getOrNull()
        val credit=runCatching {b?.minor("sum")}.getOrNull()
        val problem=p.linkProblem(a,b,tied) ?: when {
            p["id"].isBlank() -> "Не указан ID перевода"
            uses[from]!=1 || uses[to]!=1 -> "Операция использована повторно"
            !p.activityKnown || a?.activityKnown!=true || b?.activityKnown!=true -> "Не указан статус"
            left==null || right==null -> "Не найден счёт"
            source==null || target==null -> "Сверьте коды валют по исходной выгрузке"
            debit==null || credit==null || debit<=0 || credit<=0 -> "Проверьте сумму и точность"
            source==target && debit!=credit -> "Суммы в одной валюте различаются"
            else -> null
        }
        if(problem!=null) {
            problems.add(key+" · "+problem+detail)
            if(a!=null) uncertain.add(a["accountId"])
            if(b!=null) uncertain.add(b["accountId"])
        } else {
            if(p.active) {
                active++
                include(requireNotNull(left),0,requireNotNull(debit))
                include(requireNotNull(right),1,requireNotNull(credit))
            } else inactive++
            entries.add(key+(if(p.active) " · активный" else " · неактивный")+detail)
        }
    }
    for(m in moves.values) if(m["source"]=="1" && m.id !in uses) {
        uncertain.add(m["accountId"])
        problems.add("Нет пары перевода · "+describe(m.id))
    }
    val summary=totals.map {(id,f)->
        val account=accounts.getValue(id)
        val label=account["name"].take(80)+" · ID "+id+" · "+codes.getValue(account["currencyId"])
        val warning=if(id in uncertain) " · есть спорные строки" else ""
        label+warning+"\nПоступило "+f.incoming.pmMoney()+" · списано "+f.outgoing.pmMoney()+
            " · разница "+(f.incoming-f.outgoing).pmMoney()+" · операций "+f.count
    }
    return PmTransferReview(active,inactive,problems,entries,uncertain,summary)
}

// This path intentionally needs neither an empty journal nor an imported snapshot.
// No caller-provided exchange rates are inferred and nothing is applied.
internal fun reviewFinanceTransfers(raw:String):PmTransferReview {
    val rows=readPm(raw.removePrefix("\uFEFF"))
    fun index(section:String)=rows.filter {it.section==section}.associateBy {it.id}
    val accounts=index("accounts")
    if(accounts.isEmpty()) throw ImportIssue("В файле нет счетов для проверки переводов")
    return inspectPmTransfers(rows,accounts,index("currencies"))
}
