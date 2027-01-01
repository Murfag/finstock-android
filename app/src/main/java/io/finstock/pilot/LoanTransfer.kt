package io.finstock.pilot

// Matching changes the allocation of an existing transfer only. Keep the
// original amounts for portable Settlement records and use the live revision
// for both the schedule and the preview.
data class LoanTransfer(
    val terms:Contract,val review:InstallmentReview,val origin:Posted,
    val entry:Posted,val linked:Settlement?
) {
    val amount get()=requireNotNull(entry.received)
    val needsReason get()=linked==null && (review.explain(amount,entry.fee) ||
        origin.received!=amount || origin.fee!=entry.fee || origin.revision.day!=entry.revision.day)
    val fits get()=linked!=null || (amount in 1..review.principalLeft &&
        requireNotNull(origin.received) in 1..review.plan.principal)

    internal fun preview():InstallmentReview {
        check(fits)
        return if(linked==null) review.copy(usedSlots=review.usedSlots+1,payments=review.payments+entry)
        else review.copy(usedSlots=review.usedSlots-1,payments=review.payments-entry)
    }

    internal fun settlement(note:String):Settlement {
        require(linked==null && fits && note.length<=256 && (!needsReason || note.isNotBlank()))
        terms.checkPostingDay(origin.revision.day)
        terms.checkPostingDay(entry.revision.day)
        return Settlement(terms.wallet,review.key(requireNotNull(origin.received)),review.plan.interest,
            entry.revision.document,origin.fee,origin.revision.day,note.trim(),terms.version)
    }
}

internal fun Ledger.loanTransfers(c:Contract,date:String,origins:List<Posted>):List<LoanTransfer> {
    require(c.type==LOAN && settlementTerms(c.wallet,date)==c)
    val row=c.loanSchedule(this).single {it.plan.date==date}
    val first=origins.associateBy {it.revision.document}
    val assigned=settlements.associateBy {it.document}
    return live.mapNotNull {entry->
        if(entry.target!=c.wallet || entry.revision.kind!=2) return@mapNotNull null
        val doc=entry.revision.document
        val origin=first[doc] ?: return@mapNotNull null
        if(origin.revision.source !in setOf("Вручную","FinancePM") || origin.revision.kind!=2 ||
            origin.wallet!=entry.wallet || origin.target!=entry.target) return@mapNotNull null
        val link=assigned[doc]
        if(link==null) {
            if(entry.wallet!=c.other || entry.revision.day<c.start || origin.revision.day<c.start)
                return@mapNotNull null
        } else if(link.wallet!=c.wallet || link.statementEnd!=date) return@mapNotNull null
        LoanTransfer(c,row,origin,entry,link)
    }
}

internal fun Settlement.loanSlot():Int=if(period==statementEnd) 1 else period.substringAfter("/").toInt()
