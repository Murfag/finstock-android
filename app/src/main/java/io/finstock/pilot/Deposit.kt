package io.finstock.pilot

import java.time.LocalDate

data class DepositView(val planned:Long,val confirmed:Long,val remaining:Long,val balance:Long,val atEnd:Long)

// The payout may be posted on another wallet. A future credit is not a
// settled interest period on the proposed closing date.
data class DepositClosure(
    val contract:Contract, val day:String, val source:Wallet, val target:Wallet,
    val amount:Long, val periods:List<ModelPeriod>, val later:String?, val draftPending:Boolean
) {
    val unsettled get()=periods.filter {it.actual==null && it.expected!=0L}
    val ready get()=amount>0 && !draftPending && later==null && unsettled.isEmpty()
}

internal fun Contract.closure(book:Ledger,day:String):DepositClosure {
    require(type==DEPOSIT || type==SAVINGS)
    require(payoutConflict(book)==null)
    require(LocalDate.parse(day)>=LocalDate.parse(end) && book.payment(wallet,"CLOSE")==null)
    val source=book.wallets.first {it.id==wallet && !it.archived}
    val target=book.wallets.first {it.id==other && !it.archived && it.currency==source.currency}
    val periods=if(terms.isBlank()) emptyList() else projection(book)
    val laterMovement=book.live.asSequence().filter {it.wallet==wallet || it.target==wallet}
        .map {it.revision.day}.filter {it>day}.minOrNull()
    val laterCredit=periods.mapNotNull {it.paidDay}.filter {it>day}.minOrNull()
    return DepositClosure(this,day,source,target,book.balances.getValue(wallet),periods,
        listOfNotNull(laterMovement,laterCredit).minOrNull(),book.draft!=null)
}

// An interim date truncates the rate spans, not the original signed agreement.
// Later posted movements must not change what was known at this point in time.
fun Contract.until(day:String):Contract {
    require(type in listOf(DEPOSIT,SAVINGS) && day in start..end)
    val limit=LocalDate.parse(day)
    val spans=rates().filter {it.start<=limit}.joinToString("\n") {r->
        dateLabel(r.start.toString())+" "+dateLabel(minOf(r.end,limit).toString())+" "+r.percent
    }
    return copy(end=day,terms=payoutTerms(spans,payoutEnds().filter {it<limit}))
}
fun Contract.depositView(book:Ledger,day:String):DepositView {
    val truncated=until(day)
    val snapshot=book.copy(rows=book.rows.filter {it.revision.day<=day})
    val interim=truncated.projection(snapshot)
    val full=projection(snapshot)
    fun sum(rows:List<ModelPeriod>,amount:(ModelPeriod)->Long)=rows.fold(0L) {a,p->Math.addExact(a,amount(p))}
    val credited=sum(full) {it.actual ?: 0L}
    val unpaid=sum(full) {if(it.actual==null) it.expected else 0L}
    val balance=snapshot.balances.getValue(wallet)
    return DepositView(sum(interim) {it.expected},credited,unpaid,balance,
        if(capitalise) Math.addExact(balance,unpaid) else balance)
}

// The owner enters the bank's actual early termination terms. A replacement
// must preserve every settled period. Existing credits are never posted twice.
fun Contract.termination(day:String,finalTerms:String,note:String):Contract {
    require(day<end && day>=start && day<=LocalDate.now().toString())
    require(type in listOf(DEPOSIT,SAVINGS) && note.isNotBlank() && finalTerms.isNotBlank())
    val remaining=payoutEnds().filter {it<LocalDate.parse(day)}
    val rates=rateLines(finalTerms)
    val next=payoutTerms(rates,remaining)
    // Revalidation by the journal supplies the already assembled schedule.
    require(finalTerms==rates || finalTerms==next)
    return copy(version=Math.incrementExact(version),end=day,terms=next,comment=note.trim())
}
