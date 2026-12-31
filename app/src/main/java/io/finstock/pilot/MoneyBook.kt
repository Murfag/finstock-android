package io.finstock.pilot

import androidx.room.*
import java.math.RoundingMode

val walletTypes = listOf("Карта","Наличные","Текущий счёт","Вклад","Накопительный","Кредитная карта","Кредит","Другое")

@Entity(foreignKeys=[ForeignKey(Category::class,["id"],["parent"])],indices=[Index("parent")])
data class Category(@PrimaryKey val id: String, val kind: Int, val name: String,
                    val parent: String? = null, val hidden: Boolean = false)

class Directory(val rows: List<Category>) {
    private val byId = rows.associateBy { it.id }

    fun branch(id: String): List<Category> {
        val path = mutableListOf<Category>()
        val seen = hashSetOf<String>()
        var next: String? = id
        while (next!=null) {
            require(seen.add(next)) { "Цикл в дереве категорий" }
            val item=requireNotNull(byId[next])
            path.add(item)
            next=item.parent
        }
        return path.asReversed()
    }
    fun path(id: String) = branch(id).joinToString(" → ") { it.name }
    fun active(id: String) = branch(id).none { it.hidden }
    fun validate(value: Category) {
        require(value.id.isNotBlank() && value.kind in 0..1 && value.name.isNotBlank() && value.name.length<=100)
        require(byId[value.id]?.kind?.let { it==value.kind } != false)
        require(rows.none { it.id!=value.id && it.kind==value.kind && it.parent==value.parent && it.name.equals(value.name,true) })
        value.parent?.let { parent ->
            require(branch(parent).all { it.kind==value.kind && it.id!=value.id })
        }
    }
}

fun splitTags(text: String) = text.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

fun transferCredit(row: Draft, sameCurrency: Boolean, debit: Long = MoneyExpression.evaluate(row.amount)): Long {
    if(sameCurrency) return debit
    if(row.rate.isBlank()) return MoneyExpression.evaluate(row.received)
    val raw=row.rate.trim().replace(',','.')
    require(raw.matches(Regex("[0-9]{1,12}([.][0-9]{1,10})?")))
    val rate=raw.toBigDecimal()
    require(rate.signum()>0)
    return debit.toBigDecimal().divide(rate,0,RoundingMode.HALF_UP).longValueExact()
        .also { require(it in 1..99999999999999L) }
}

data class Cost(val rub: Long?, val fee: Long?, val origin: String)
data class CurrencyState(val quantity: Long, val rub: Long?)
internal data class WalletStep(val wallet:Wallet,val before:CurrencyState,val after:CurrencyState)
internal data class OperationValue(val source:WalletStep,val target:WalletStep?,val cost:Cost)

private fun Wallet.initialBalance()=CurrencyState(opening,
    if(currency=="RUB" || opening==0L) opening else openingRub)

// Only the final state of a changed account for a given date is retained.
// The valuation loop processes all same-day legs in document creation order.
private class DayBalance(val day:String,var closing:CurrencyState)

class Valuation(wallets: List<Wallet>, newestFirst: List<Posted>,traceDocument:String?=null,
                indexDays:Boolean=false) {
    // Capture only the requested movement, never one snapshot per posting.
    internal var trace:OperationValue?=null
        private set
    private val accounts=wallets.associateBy { it.id }
    val state=wallets.associate {it.id to it.initialBalance()}.toMutableMap()
    private val days=if(indexDays) mutableMapOf<String,MutableList<DayBalance>>() else null

    private fun record(id:String,day:String) {
        val dates=days?.getOrPut(id) {mutableListOf()} ?: return
        val balance=state.getValue(id)
        val last=dates.lastOrNull()
        if(last!=null && last.day==day) last.closing=balance
        else dates.add(DayBalance(day,balance))
    }

    internal fun atDate(w:Wallet,day:String,inclusive:Boolean):CurrencyState {
        val dates=checkNotNull(days)[w.id] ?: return w.initialBalance()
        val found=dates.binarySearchBy(day) {it.day}
        val pos=when {
            found<0 -> -found-2
            inclusive -> found
            else -> found-1
        }
        return dates.getOrNull(pos)?.closing ?: w.initialBalance()
    }
    val costs=mutableMapOf<String,Cost>()

    private fun take(id: String, count: Long): Long? {
        val (units,rub)=state.getValue(id)
        val rest=Math.subtractExact(units,count)
        val cost=when {
            accounts.getValue(id).currency=="RUB" -> count
            rub==null || rest<0 -> null
            rest==0L -> rub
            else -> (rub.toBigDecimal()*count.toBigDecimal()).divide(units.toBigDecimal(),0,RoundingMode.HALF_UP).longValueExact()
        }
        state[id]=CurrencyState(rest,when {
            rest==0L -> 0L
            cost==null || rub==null -> null
            else -> Math.subtractExact(rub,cost)
        })
        return cost
    }
    private fun put(id: String, count: Long, value: Long?) {
        val (units,rub)=state.getValue(id)
        val next=Math.addExact(units,count)
        state[id]=CurrencyState(next,when {
            accounts.getValue(id).currency=="RUB" || next==0L -> next
            rub==null || value==null -> null
            else -> Math.addExact(rub,value)
        })
    }
    init {
        for(row in newestFirst.asReversed()) {
            val r=row.revision
            if (r.voided) continue
            val inspect=r.document==traceDocument
            val before=if(inspect) state.getValue(row.wallet) else null
            val other=if(inspect) row.target?.let {state.getValue(it)} else null
            val domestic=accounts.getValue(row.wallet).currency=="RUB"
            val cost=if(row.amount<0) take(row.wallet, -row.amount) else {
                val value=if(domestic) row.amount else r.incomeRub
                put(row.wallet,row.amount,value)
                value
            }
            row.target?.let { put(it,requireNotNull(row.received),cost) }
            val fee=if(row.fee>0) take(row.wallet,row.fee) else 0L
            if(days!=null) {
                record(row.wallet,r.day)
                row.target?.let {record(it,r.day)}
            }
            costs[r.document]=Cost(cost,fee,when {
                domestic -> "Сумма в рублях"
                cost==null -> "Стоимость неизвестна"
                row.amount>0 -> "Ручной ввод"
                else -> "Средняя стоимость остатка"
            })
            if(inspect) {
                fun step(id:String,start:CurrencyState?)=WalletStep(accounts.getValue(id),requireNotNull(start),state.getValue(id))
                trace=OperationValue(step(row.wallet,before),row.target?.let {step(it,other)},costs.getValue(r.document))
            }
        }
    }
}

data class MoneyFilter(
    val since:String="", val until:String="", val wallet:String="", val kind:Int?=null,
    val business:Boolean?=null, val category:String="", val tags:String="", val text:String="",
    val min:Long?=null, val max:Long?=null, val byAmount:Boolean=false, val ascending:Boolean=false, val limitId:String=""
) {
    fun select(ledger: Ledger, cancelled:Boolean=false): List<Posted> {
        if(limitId.isNotBlank()) return if(cancelled) emptyList() else ledger.plans.limits.find { it.id==limitId }?.items(ledger).orEmpty()
        val tree=Directory(ledger.categories)
        val wanted=splitTags(tags).map { it.lowercase() }.toSet()
        val rows=ledger.rows.filter { row ->
            val r=row.revision
            val value=if(wallet==row.target) row.received!! else kotlin.math.abs(row.amount)
            r.voided==cancelled && (since.isBlank() || r.day>=since) && (until.isBlank() || r.day<=until) &&
                (wallet.isEmpty() || wallet==row.wallet || wallet==row.target) &&
                (kind==null || kind==r.kind) && (business==null || business==r.business) &&
                (min==null || value>=min) && (max==null || value<=max) &&
                (category.isBlank() || r.categoryId?.let { tree.branch(it).any { c-> c.id==category } }==true) &&
                (wanted.isEmpty() || splitTags(r.tags).any { it.lowercase() in wanted }) &&
                (text.isBlank() || listOf(r.title,r.label,r.note,r.tags,r.source,r.document,
                    r.categoryId?.let(tree::path).orEmpty()).any { it.contains(text.trim(),true) })
        }
        val ordered=if(byAmount) rows.sortedByDescending {
            if(wallet==it.target) it.received!! else kotlin.math.abs(it.amount)
        } else rows
        return if(ascending) ordered.asReversed() else ordered
    }
}

data class CashSummary(val income:Long=0,val expense:Long=0)
fun totals(wallets:List<Wallet>, rows:List<Posted>,wallet:String=""): Map<String,CashSummary> {
    val result=linkedMapOf<String,CashSummary>()
    val units=wallets.associate { it.id to it.currency }
    for (row in rows) {
        if(row.revision.voided) continue
        // The receiving account sees the transfer, but does not pay its fee.
        if(wallet.isNotEmpty() && wallet!=row.wallet) {
            if(wallet==row.target) result.putIfAbsent(units.getValue(wallet),CashSummary())
            continue
        }
        val unit=units.getValue(row.wallet)
        val old=result[unit] ?: CashSummary()
        result[unit]=CashSummary(
            Math.addExact(old.income,if(row.revision.kind==1) row.amount else 0L),
            Math.addExact(old.expense,if(row.revision.kind==0) -row.amount else row.fee))
    }
    return result
}

// Replace in the existing position before sorting so same-day corrections keep their original order.
fun Ledger.impact(draft:Draft, cancel:Boolean): List<String> {
    val walletsById=wallets.associateBy { it.id }
    val from=walletsById.getValue(draft.wallet)
    val to=if(draft.kind==2) walletsById.getValue(draft.target) else null
    val amount=MoneyExpression.evaluate(draft.amount)
    val received=to?.let { transferCredit(draft,from.currency==it.currency,amount) }
    val fee=if(to!=null && draft.fee.isNotBlank()) MoneyExpression.evaluate(draft.fee) else 0L
    val basis=if(draft.kind==1 && from.currency!="RUB" && draft.incomeRub.isNotBlank())
        MoneyExpression.evaluate(draft.incomeRub) else null
    val old=live.firstOrNull { it.revision.document==draft.document }
    val revision=Revision(draft.action,draft.document,draft.base+1,draft.day,draft.kind,draft.label,draft.business,cancel,"",0,incomeRub=basis)
    val replacement=Posted(revision,draft.wallet,if(draft.kind==1) amount else -amount,to?.id,received,fee,old?.creation ?: Long.MAX_VALUE)
    val after=if(old==null) listOf(replacement)+live else live.map { if(it==old) replacement else it }
    val next=Valuation(wallets,after.sortedWith(compareByDescending<Posted> { it.revision.day }.thenByDescending { it.creation }))
    fun shown(cost:Long?)=cost?.let { display(it)+" ₽" } ?: "неизвестно"
    return buildList {
        if(old!=null && old.revision.day!=draft.day) add("Пересчёт остатков с "+dateLabel(minOf(old.revision.day,draft.day)))
        for (row in live) {
            val r=row.revision
            if(r.document==draft.document || row.amount>=0) continue
            val before=valuation.costs[r.document]
            val now=next.costs[r.document]
            if(before!=now) {
                add(dateLabel(r.day)+" · "+r.label+" · "+shown(before?.rub)+" → "+shown(now?.rub))
                if(before?.fee!=now?.fee) add("Комиссия · "+shown(before?.fee)+" → "+shown(now?.fee))
            }
        }
    }
}
