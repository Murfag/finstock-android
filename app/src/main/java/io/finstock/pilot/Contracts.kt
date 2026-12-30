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

fun Contract.rates()=terms.lineSequence().filterNot { it.isBlank() }.map { line->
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

fun Contract.projection(book:Ledger):List<ModelPeriod> {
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
    return interestPeriods(from,until,opening,rates(),changes,calendar,capitalise,minimum,monthly,daily,actualDates).map { part ->
        val key=part.end.toString()
        val payment=settled[key]
        val entry=actual[payment?.document]
        ModelPeriod(key,payment?.forecast ?: part.amount,entry?.amount,entry?.revision?.day,part.amount)
    }
}

fun Ledger.payment(wallet:String,period:String):Posted? {
    val payment=settlements.find { it.wallet==wallet && it.period==period } ?: return null
    return live.firstOrNull { it.revision.document==payment.document }
}

// end identifies the statement, not the date when money reached the card.
// Preserve the original first-payment key and never reuse a voided slot.
data class CardProgress(val next:String,val rows:List<Posted>) {
    fun paid(by:String="")=rows.filter {by.isEmpty() || it.revision.day<=by}
        .fold(0L) {sum,row->Math.addExact(sum,requireNotNull(row.received))}
    fun left(amount:Long?,by:String):Long?=amount?.let {if(by.isEmpty()) null else (it-paid(by)).coerceAtLeast(0L)}
}

fun Contract.cardProgress(book:Ledger):CardProgress {
    require(type==CREDIT)
    val entries=book.settlements.filter {it.wallet==wallet && (it.period==end || it.period.startsWith(end+"/"))}
    val ids=entries.map {it.document}.toSet()
    val keys=entries.map {it.period}.toSet()
    var next=end
    var i=2
    while(next in keys) next=end+"/"+i++
    return CardProgress(next,book.live.filter {it.revision.document in ids && it.target==wallet})
}
