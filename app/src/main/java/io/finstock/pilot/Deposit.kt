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
// Dates after maturity can include actual postings, never extra days of interest.
// Compare only settled periods with their quote saved at confirmation.
internal data class DepositCutoff(
    val balance:Long, val planned:Long, val received:Long, val matchedPlan:Long,
    val due:Long, val future:Long, val afterTerm:Long, val atEnd:Long?
) {
    val variance get()=Math.subtractExact(received,matchedPlan)
    val outstanding get()=Math.addExact(due,future)
}

internal fun Contract.depositCutoff(book:Ledger,day:String):DepositCutoff {
    return interestReview(book.depositSnapshot(day),day).totals
}

internal fun Ledger.depositSnapshot(day:String)=copy(rows=rows.filter {it.revision.day<=day})

internal data class InterestReview(val totals:DepositCutoff,val periods:List<ModelPeriod>)

// Only use the journal through the selected day. A later settlement cannot
// freeze a quote, replace a forecast or compound interest in this snapshot.
internal fun Contract.interestReview(snapshot:Ledger,day:String):InterestReview {
    require(LocalDate.parse(day)>=LocalDate.parse(start))
    val full=projection(snapshot)
    val interim=if(day>=end) full else until(day).projection(snapshot)
    fun sum(rows:List<ModelPeriod>,amount:(ModelPeriod)->Long)=rows.fold(0L) {a,p->Math.addExact(a,amount(p))}
    val received=sum(full) {it.actual ?: 0L}
    val matched=sum(full) {if(it.actual!=null) it.expected else 0L}
    val due=sum(full) {if(it.actual==null && it.date<=day) it.expected else 0L}
    val future=sum(full) {if(it.actual==null && it.date>day) it.expected else 0L}
    val late=sum(full) {if(it.paidDay!=null && it.paidDay>end) it.actual ?: 0L else 0L}
    val balance=snapshot.balances.getValue(wallet)
    val forecast=when {
        day>end -> null
        capitalise -> Math.addExact(balance,Math.addExact(due,future))
        else -> balance
    }
    return InterestReview(DepositCutoff(balance,sum(interim) {it.expected},received,matched,due,future,late,forecast),full)
}

fun Contract.depositView(book:Ledger,day:String):DepositView {
    require(day in start..end)
    val f=depositCutoff(book,day)
    return DepositView(f.planned,f.received,f.outstanding,f.balance,requireNotNull(f.atEnd))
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
