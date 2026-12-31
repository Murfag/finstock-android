package io.finstock.pilot

import org.json.JSONObject
import java.math.BigInteger

internal data class PmComparison(
    val matched:Int,
    val changed:List<String>,
    val added:List<String>,
    val missing:List<String>,
    val wallets:List<String>,
    val orderChanged:Set<String>,
    val anonymous:Int,
    val originalTransfers:PmTransferReview,
    val selectedTransfers:PmTransferReview,
    val cutoff:List<PmAccountPair> = emptyList()
)

private data class ExternalKey(val section:String,val id:String)

private class SourceView(rows:List<PmRow>) {
    val identified=linkedMapOf<ExternalKey,PmRow>()
    val anonymous=mutableMapOf<Pair<String,Map<String,String>>,Int>()
    val accounts=linkedMapOf<String,PmRow>()
    val currencies=mutableMapOf<String,PmRow>()
    val cash=mutableMapOf<String,BigInteger>()
    private val events=mutableMapOf<String,MutableList<PmAuditEvent>>()
    fun cutoffAccount(id:String):PmAuditAccount? {
        val account=accounts[id] ?: return null
        val currency=currencies[account["currencyId"]]
        return PmAuditAccount(account["name"].take(80),account["active"],account["currencyId"],
            currency?.get("point"),currency?.get("shortName"),
            currency?.let {runCatching {it.currency(emptyMap())}.getOrNull()},
            runCatching {account.opening()}.getOrNull(),id in transfers.uncertain,events[id].orEmpty())
    }
    val uncertain=mutableSetOf<String>()
    val transfers:PmTransferReview
    init {
        for(row in rows) {
            if("id" in row.fields) {
                val key=ExternalKey(row.section,row.id)
                if(identified.put(key,row)!=null) throw ImportIssue("Повтор ID в разделе "+row.section)
            } else {
                if(row.section in listOf("accounts","transactions","currencies"))
                    throw ImportIssue("Нет исходного ID · строка "+row.line)
                val key=row.section to row.fields
                anonymous[key]=(anonymous[key] ?: 0)+1
            }
            when(row.section) {
                "accounts"->accounts[row.id]=row
                "currencies"->currencies[row.id]=row
                "transactions"->{
                    val id=row["accountId"]
                    if(row.activityKnown && !row.active) continue
                    val amount=runCatching {
                        require(row.activityKnown)
                        val value=row.minor("sum")
                        require(value>0)
                        if(row.kind()==1) value else -value
                    }.getOrNull()
                    events.getOrPut(id) {mutableListOf()}.add(
                        PmAuditEvent(row.id,row.line,row["date"].toLongOrNull(),amount))
                    if(amount==null) uncertain.add(id)
                    else cash[id]=(cash[id] ?: BigInteger.ZERO)+amount.toBigInteger()
                }
            }
        }
        transfers=inspectPmTransfers(rows,accounts,currencies)
        if(accounts.isEmpty() || rows.any {it.section=="transactions" && it["source"]!="1" &&
                (!it.activityKnown || it.active) && it["accountId"] !in accounts})
            throw ImportIssue("Не найдены счета для сравнения. Проверьте профиль и ссылки движений.")
        uncertain.addAll(transfers.uncertain)
    }
}

private fun PmRow.ref():String {
    val reference=section+" · ID "+id+" · № "+line
    return if(section!="transactions") reference else {
        val sign=when(this["type"]) {"1"->"+";"2"->"−";else->"?"}
        reference+" · счёт "+this["accountId"]+" · "+sign+this["sum"]+" · available="+this["available"]
    }
}
private fun String?.brief():String = when {
    this==null -> "нет поля"
    isEmpty() -> "пусто"
    length>96 -> take(96)+"…"
    else -> this
}

private fun compareAccount(id:String,a:SourceView,b:SourceView):String {
    val before=a.accounts[id]
    val after=b.accounts[id]
    val title=(after ?: requireNotNull(before))["name"]+" · ID "+id
    if(before==null || after==null) return title+if(before==null) " · новый счёт" else " · нет в выбранном файле"
    val currency=a.currencies[before["currencyId"]]
    val next=b.currencies[after["currencyId"]]
    if(currency==null || next==null || currency.id!=next.id || currency["shortName"]!=next["shortName"] ||
        currency["point"]!=next["point"] || currency["shortName"].isBlank() ||
        before["active"] !in listOf("0","1") || before["active"]!=after["active"])
        return title+" · проверьте валюту, точность и статус"
    val unit=" "+currency["shortName"]
    val opening=runCatching {after.opening().toBigInteger()-before.opening().toBigInteger()}.getOrNull()
    val movement=if(id in a.uncertain || id in b.uncertain) null
        else (b.cash[id] ?: BigInteger.ZERO)-(a.cash[id] ?: BigInteger.ZERO)
    fun format(value:BigInteger?)=value?.let {it.pmMoney()+unit} ?: "нужно сверить"
    return title+" · изменение начального остатка "+format(opening)+" · изменение суммы движений "+format(movement)
}

/** The baseline is the archived source, never the editable live ledger.
 * Do not turn this comparison into a merge or infer missing identities. */
internal fun compareFinanceSource(saved:List<SourceRow>,raw:String):PmComparison {
    val baseline=saved.filter {it.source.startsWith("pm-")}
    if(baseline.isEmpty()) throw ImportIssue("Для сравнения нужен ранее перенесённый файл FinancePM.")
    if(baseline.any {it.source!=baseline.first().source})
        throw ImportIssue("Найдено несколько источников FinancePM. Нужна отдельная сверка.")
    val before=SourceView(baseline.sortedBy {it.line}.map {record->
        val json=JSONObject(record.raw)
        val fields=json.keys().asSequence().associateWith {json.getString(it)}
        PmRow(record.note.substringBefore(" · "),record.line,fields)
    })
    val after=SourceView(readPm(raw.removePrefix("\uFEFF")))
    val changed=mutableListOf<String>()
    val missing=mutableListOf<String>()
    val added=mutableListOf<String>()
    var matched=0
    for((key,old) in before.identified) {
        val row=after.identified[key]
        if(row==null) {missing.add(old.ref());continue}
        if(row.fields==old.fields) {matched++;continue}
        val diff=(old.fields.keys+row.fields.keys).filter {old.fields[it]!=row.fields[it]}
        changed.add(row.ref()+" · было № "+old.line+"\n"+diff.joinToString("\n") {name->
            name+" · "+old.fields[name].brief()+" → "+row.fields[name].brief()
        })
    }
    for((key,row) in after.identified) if(key !in before.identified) added.add(row.ref())
    val shared=before.identified.keys.intersect(after.identified.keys)
    fun order(view:SourceView)=view.identified.keys.filter {it in shared}.groupBy {it.section}
    val original=order(before)
    val current=order(after)
    val reordered=original.keys.filterTo(linkedSetOf()) {original[it]!=current[it]}
    var anonymous=0
    for(key in before.anonymous.keys+after.anonymous.keys) {
        val left=before.anonymous[key] ?: 0
        val right=after.anonymous[key] ?: 0
        matched+=minOf(left,right)
        anonymous+=maxOf(left,right)
        repeat(kotlin.math.abs(left-right)) {
            (if(left<right) added else missing).add(key.first+" · без ID · "+key.second.keys.sorted().joinToString(", "))
        }
    }
    val accounts=before.accounts.keys+after.accounts.keys
    val wallets=accounts.map {compareAccount(it,before,after)}
    val pairs=accounts.map {PmAccountPair(it,before.cutoffAccount(it),after.cutoffAccount(it))}
    return PmComparison(matched,changed,added,missing,wallets,reordered,anonymous,before.transfers,after.transfers,pairs)
}
