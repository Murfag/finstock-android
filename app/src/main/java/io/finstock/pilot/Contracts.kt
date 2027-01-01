package io.finstock.pilot

import androidx.room.*
import java.time.LocalDate

const val DEPOSIT="Вклад"
const val SAVINGS="Накопительный"
const val CREDIT="Кредитная карта"
const val LOAN="Кредит"

@Entity(primaryKeys=["wallet","version"],foreignKeys=[
    ForeignKey(Wallet::class,["id"],["wallet"]),ForeignKey(Wallet::class,["id"],["other"])
],indices=[Index("other")])
data class Contract(
    val wallet:String,val version:Int,val type:String,val other:String,val start:String,val end:String,
    val terms:String="",val calendar:Int=0,val capitalise:Boolean=false,val minimum:Boolean=false,
    val monthly:Boolean=true,val daily:Boolean=false,val limit:Long?=null,val minimumDue:Long?=null,
    val graceAmount:Long?=null,val graceDate:String="",val due:String="",val comment:String=""
)

@Entity(primaryKeys=["wallet","period"],foreignKeys=[
    ForeignKey(Wallet::class,["id"],["wallet"]),ForeignKey(Document::class,["id"],["document"])
],indices=[Index("document",unique=true)])
data class Settlement(val wallet:String,val period:String,val forecast:Long,val document:String,
                      val actual:Long,val day:String,val reason:String,val version:Int)

data class Installment(val date:String,val principal:Long,val interest:Long)
data class ModelPeriod(val date:String,val expected:Long,val actual:Long?,val paidDay:String?,val recalculated:Long=expected)

// Store explicit intermediate period ends with the versioned rate lines.
// The final date always comes from the contract itself.
private const val PAYOUT_PREFIX="Выплата "
private fun payoutLine(line:String)=line.trimStart().startsWith(PAYOUT_PREFIX)
internal fun rateLines(terms:String)=terms.lineSequence().filterNot(::payoutLine).joinToString("\n")
internal fun Contract.payoutEnds():List<LocalDate> = terms.lineSequence().filter(::payoutLine).map {
    LocalDate.parse(parseDate(it.trimStart().removePrefix(PAYOUT_PREFIX).trim()))
}.toList()

internal fun payoutTerms(rates:String,dates:List<LocalDate>):String {
    require(rates.lineSequence().none(::payoutLine))
    if(dates.isEmpty()) return rates.trim()
    require(rates.isNotBlank())
    return rates.trim()+"\n"+dates.joinToString("\n") {PAYOUT_PREFIX+dateLabel(it.toString())}
}

internal fun enteredPayouts(input:String,start:String,end:String):List<LocalDate> {
    val from=LocalDate.parse(start)
    val to=LocalDate.parse(end)
    val dates=input.lineSequence().filterNot {it.isBlank()}.map {LocalDate.parse(parseDate(it.trim()))}.toList()
    require(dates.isNotEmpty() && dates.all {it>=from && it<to} && dates.zipWithNext().all {(a,b)->a<b})
    return dates
}

// A payout settles an interval, not just a date. A new intermediate
// boundary must not turn already credited days into a second open period.
private fun Contract.periodStart(day:LocalDate,ends:List<LocalDate>):LocalDate? {
    val first=LocalDate.parse(start)
    val last=LocalDate.parse(end)
    if(terms.isBlank() || day !in first..last) return null
    if(monthly) {
        if(day!=last && day.dayOfMonth!=day.lengthOfMonth()) return null
        return maxOf(first,day.withDayOfMonth(1))
    }
    val index=if(day==last) ends.size else ends.binarySearch(day)
    if(index<0) return null
    return if(index==0) first else ends[index-1].plusDays(1)
}

internal fun Contract.payoutConflict(book:Ledger):String? {
    if(type!=DEPOSIT && type!=SAVINGS) return null
    val credits=book.settlements.filter {it.wallet==wallet && it.period!="CLOSE"}
    if(credits.isEmpty()) return null
    val live=book.live.mapTo(hashSetOf()) {it.revision.document}
    val versions=book.contracts.filter {it.wallet==wallet}.associateBy {it.version}
    val schedules=mutableMapOf<Int,List<LocalDate>>()
    val nextEnds=payoutEnds()
    for(credit in credits.sortedBy {it.period}) {
        if(credit.document !in live) continue
        val original=versions.getValue(credit.version)
        val oldEnds=schedules.getOrPut(credit.version) {original.payoutEnds()}
        val day=LocalDate.parse(credit.period)
        val from=original.periodStart(day,oldEnds)
        if(from==null || from!=periodStart(day,nextEnds)) {
            val dates=if(from==null) dateLabel(credit.period)
                else dateLabel(from.toString())+" — "+dateLabel(credit.period)
            return "Проценты за период "+dates+" уже зачислены. Сохраните обе границы периода из версии "+credit.version+"."
        }
    }
    return null
}

fun Contract.rates()=rateLines(terms).lineSequence().filterNot { it.isBlank() }.map { line->
    val values=line.trim().split(Regex("\\s+"))
    require(values.size==3)
    RateSpan(LocalDate.parse(parseDate(values[0])),LocalDate.parse(parseDate(values[1])),values[2])
}.toList()

fun Contract.schedule()=terms.lineSequence().filterNot { it.isBlank() }.map { line->
    val values=line.trim().split(Regex("\\s+"))
    require(values.size==3)
    Installment(parseDate(values[0]),minor(values[1]),if(values[2].matches(Regex("0([,.]0{1,2})?"))) 0 else minor(values[2]))
}.toList().also { rows->
    require(rows.isNotEmpty() && rows.all { it.date in start..end } && rows.zipWithNext().all { (a,b)->a.date<b.date })
}

fun Contract.validate(book:Ledger) {
    val account=book.wallets.first { it.id==wallet && !it.archived && !it.isLoanSettlement }
    require(book.wallets.any { it.id==other && other!=wallet && !it.archived && !it.isLoanSettlement && it.currency==account.currency })
    require(type in listOf(DEPOSIT,SAVINGS,CREDIT,LOAN) && version>=1)
    require(LocalDate.parse(start)<=LocalDate.parse(end) && start>=account.since)
    require(terms.length<=32000 && comment.length<=512)
    when(type) {
        CREDIT -> {
            require(limit==null || limit>0)
            require(minimumDue==null || minimumDue>=0)
            require(graceAmount==null || graceAmount>=0)
            if(graceDate.isNotEmpty()) require(LocalDate.parse(graceDate)>=LocalDate.parse(start))
            if(due.isNotEmpty()) require(LocalDate.parse(due)>=LocalDate.parse(start))
        }
        LOAN -> if(terms.isNotBlank()) schedule()
        else -> if(terms.isNotBlank()) projection(book)
    }
}

fun Contract.projection(book:Ledger):List<ModelPeriod> = projectInterest(book,null)

internal fun Contract.interestDays(book:Ledger,period:ModelPeriod):List<InterestDay> {
    val trace=InterestTrace(LocalDate.parse(period.date))
    val current=projectInterest(book,trace).single {it.date==period.date}
    check(current==period && trace.days.last().cumulative==period.recalculated)
    return trace.days
}

private fun Contract.projectInterest(book:Ledger,trace:InterestTrace?):List<ModelPeriod> {
    require(type==DEPOSIT || type==SAVINGS)
    val from=LocalDate.parse(start)
    val until=LocalDate.parse(end)
    // The settlement metadata survives cancellation and a historical date filter.
    // Only a live journal entry in this snapshot can freeze the original quote.
    val actual=book.live.associateBy { it.revision.document }
    val settled=book.settlements.filter { it.wallet==wallet && it.document in actual }.associateBy { it.period }
    val credited=settled.values.map { it.document }.toSet()
    val changes=mutableMapOf<LocalDate,Long>()
    var opening=book.wallets.first { it.id==wallet }.opening
    for(row in book.live) {
        val delta=when(wallet) {
            row.wallet -> Math.subtractExact(row.amount,row.fee)
            row.target -> row.received!!
            else -> continue
        }
        val date=LocalDate.parse(row.revision.day).plusDays(if(row.revision.document in credited) 1L else 0L)
        if(date<from) opening=Math.addExact(opening,delta)
        else if(date<=until) changes[date]=Math.addExact(changes[date] ?: 0L,delta)
    }
    // A real credit already appears in journal changes. Skip its simulated value.
    val actualDates=settled.keys.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()
    return calculateInterest(from,until,opening,rates(),changes,calendar,capitalise,minimum,monthly,daily,actualDates,trace,payoutEnds()).map { part ->
        val key=part.end.toString()
        val payment=settled[key]
        val entry=actual[payment?.document]
        ModelPeriod(key,payment?.forecast ?: part.amount,entry?.amount,entry?.revision?.day,part.amount)
    }
}

internal class BeforeAgreement(val first:String):IllegalArgumentException()

internal fun Contract.checkPostingDay(day:String) {
    if(LocalDate.parse(day)<LocalDate.parse(start)) throw BeforeAgreement(start)
}

// Compare with the scheduled period, not with the last day of a card statement.
// Minimum and grace deadlines are independent. No assumptions about bank holidays.
internal fun Contract.timing(period:String,day:String):List<String> {
    if(day<start) return listOf("Дата раньше начала договора · "+dateLabel(start))
    if(type==CREDIT) return buildList {
        if(due.isNotBlank() && day>due) add("После срока обязательного платежа · "+dateLabel(due))
        if(graceDate.isNotBlank() && day>graceDate) add("После срока для льготы · "+dateLabel(graceDate))
    }
    if(period==day || period=="CLOSE") return emptyList()
    val delta=LocalDate.parse(day).toEpochDay()-LocalDate.parse(period).toEpochDay()
    val basis=if(type==LOAN) "даты по графику" else "конца периода"
    val days=kotlin.math.abs(delta)
    val unit=when {
        days%100 in 11L..14L -> "дней"
        days%10==1L -> "день"
        days%10 in 2L..4L -> "дня"
        else -> "дней"
    }
    return listOf((if(delta>0) "Позже " else "Раньше ")+basis+" на "+days+" "+unit)
}

fun Ledger.payment(wallet:String,period:String):Posted? {
    val payment=settlements.find { it.wallet==wallet && it.period==period } ?: return null
    return live.firstOrNull { it.revision.document==payment.document }
}

internal fun List<Posted>.creditedThrough(by:String):Long =
    asSequence().filter {by.isEmpty() || it.revision.day<=by}
        .fold(0L) {sum,row->Math.addExact(sum,requireNotNull(row.received))}

// end identifies the statement, not the date when money reached the card.
// Preserve the original first-payment key and never reuse a voided slot.
data class CardProgress(val next:String,val rows:List<Posted>) {
    fun paid(by:String="")=rows.creditedThrough(by)
    fun left(amount:Long?,by:String):Long?=amount?.let {if(by.isEmpty()) null else (it-paid(by)).coerceAtLeast(0L)}
}

internal val Settlement.statementEnd get()=period.substringBefore("/")

fun Contract.cardProgress(book:Ledger):CardProgress {
    require(type==CREDIT)
    val entries=book.settlements.filter {it.wallet==wallet && it.statementEnd==end}
    val ids=entries.map {it.document}.toSet()
    val keys=entries.map {it.period}.toSet()
    var next=end
    var i=2
    while(next in keys) next=end+"/"+i++
    return CardProgress(next,book.live.filter {it.revision.document in ids && it.target==wallet})
}

// A new monthly statement does not erase a preceding statement's remaining
// payment. Only the latest revision for each period may receive new payments.
internal fun Ledger.currentStatements():Sequence<Contract> =
    contracts.asSequence().filter {it.type==CREDIT}
        .sortedByDescending {it.version}.distinctBy {it.wallet to it.end}

internal fun Ledger.cardStatements(wallet:String):List<Contract> =
    currentStatements().filter {it.wallet==wallet}.sortedByDescending {it.end}.toList()

internal fun Ledger.settlementTerms(wallet:String,period:String):Contract {
    val latest=contracts.filter {it.wallet==wallet}.maxBy {it.version}
    if(latest.type!=CREDIT) return latest
    return cardStatements(wallet).first {it.end==period.substringBefore("/")}
}
