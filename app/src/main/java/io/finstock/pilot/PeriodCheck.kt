package io.finstock.pilot

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Avoid keeping balances, account names or document identifiers in the UI result.
internal data class PeriodCheck(
    val windows:Int,val total:Int,val sampled:Int,val detailRows:Int,
    val replayUs:Long,val indexedUs:Long
) {
    fun summary(first:String,last:String)=listOf(
        "Сверка периодов прошла",
        dateLabel(first)+" — "+dateLabel(last),
        "Совпали операции, начальные и конечные остатки, оценки в рублях и строки по счетам.",
        "По исходным операциям отдельно проверены списания, зачисления и комиссии.",
        "Интервалов · "+windows+" · операций в журнале · "+total,
        "Операций в выборке · "+sampled+" · строк по счетам · "+detailRows,
        "Полный расчёт · "+replayUs+" мкс",
        "По индексу · "+indexedUs+" мкс",
        "Суммарное время расчёта остатков и группировки готовых строк. Чтение базы и показ экранов не входят.",
        if(sampled==0) "В выбранных интервалах нет операций. Для замера выберите дни с движениями." else
            "Проверка выполнена в памяти. Файлы не создавались."
    ).joinToString("\n")
}

// Cover short selections without overlap. For a long history sample twelve
// complete weeks, including the first and last seven days.
internal fun checkWindows(first:String,last:String):List<ClosedRange<String>> {
    val from=LocalDate.parse(first)
    val to=LocalDate.parse(last)
    val days=ChronoUnit.DAYS.between(from,to)+1
    if(days<=0) throw ImportIssue("Проверьте порядок дат для сверки.")
    val n=minOf(12L,(days+6)/7).toInt()
    return List(n) {i->
        val start=from.plusDays(if(days<=84) i*7L else (days-7)*i/11)
        val end=start.plusDays(minOf(6L,ChronoUnit.DAYS.between(start,to)))
        start.toString()..end.toString()
    }
}

// Both balance algorithms group the same report lines. Audit those lines
// separately against postings and costs from a replay without the day index.
internal fun auditCashLines(entries:List<Posted>,costs:Map<String,Cost>,lines:List<CashLine>,
                           wallets:Map<String,Wallet>):Boolean {
    val remaining=lines.iterator()
    for(p in entries) {
        val r=p.revision
        val cost=costs[r.document] ?: return false
        fun matches(id:String,kind:Int,rub:Long?):Boolean {
            if(!remaining.hasNext()) return false
            val line=remaining.next()
            return line.wallet==wallets[id] && line.kind==kind && line.business==r.business &&
                line.tags==r.tags && line.figure.day==r.day && line.figure.document==r.document &&
                line.figure.value==rub
        }
        if(!matches(p.wallet,r.kind,cost.rub)) return false
        if(r.kind==2) {
            val target=p.target ?: return false
            val value=if(wallets[target]?.currency=="RUB") p.received ?: return false else cost.rub
            if(!matches(target,3,value)) return false
        }
        if(p.fee>0 && !matches(p.wallet,0,cost.fee)) return false
    }
    return !remaining.hasNext()
}

internal suspend fun Ledger.checkPeriods(first:String,last:String):PeriodCheck {
    val windows=checkWindows(first,last)
    if(!orderedDays) throw ImportIssue("Порядок записей не позволяет проверить индекс. Журнал не изменён.")
    var full=0L
    var fast=0L
    var count=0
    var details=0
    // Prepare the day index once. Do not time its construction as a period change.
    valuation
    val accounts=wallets.associateBy {it.id}
    val control=Valuation(wallets,live.filter {it.revision.day<=last}).costs
    for((index,range) in windows.withIndex()) {
        currentCoroutineContext().ensureActive()
        val entries=inPeriod(range)
        fun mismatch():Nothing=throw ImportIssue("Расхождение при сверке с "+dateLabel(range.start)+
            " по "+dateLabel(range.endInclusive)+". Журнал не изменён.")
        if(entries!=live.filter {it.revision.day in range}) mismatch()
        val lines=cashLines(range)
        if(!auditCashLines(entries,control,lines,accounts)) mismatch()
        count=Math.addExact(count,entries.size)
        details=Math.addExact(details,lines.size)
        fun replay():List<WalletPeriod> {
            val start=System.nanoTime()
            val result=fullWalletPeriods(range,lines)
            full+=System.nanoTime()-start
            return result
        }
        fun indexed():List<WalletPeriod> {
            val start=System.nanoTime()
            val result=walletPeriods(range,lines)
            fast+=System.nanoTime()-start
            return result
        }
        val equal=if(index%2==0) replay()==indexed() else indexed()==replay()
        if(!equal) mismatch()
    }
    return PeriodCheck(windows.size,live.size,count,details,full/1000,fast/1000)
}
