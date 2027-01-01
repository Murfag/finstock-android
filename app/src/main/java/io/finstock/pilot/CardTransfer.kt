package io.finstock.pilot

// The immutable origin is needed for the same historical references that
// Settlement uses on restore. Only the live revision determines the credit.
data class CardTransfer(
    val terms:Contract, val origin:Posted, val entry:Posted, val linked:Settlement?,
    val progress:CardProgress
) {
    val amount get()=requireNotNull(entry.received)
    val paidAfter get()=if(linked==null) Math.addExact(progress.paid(),amount) else progress.paid()-amount
    val expected get()=progress.expectedCredit(terms,amount)
    val needsReason get()=linked==null && amount!=expected

    // Re-evaluate both dates from the actual postings. A payment after the
    // first deadline can still reduce the shortfall at the second one.
    internal fun deadlineChanges():List<DeadlineChange> {
        return progress.changes(terms,entry.revision.day,amount,linked!=null)
    }

    internal fun settlement(reason:String):Settlement {
        require(linked==null && reason.length<=256 && (!needsReason || reason.isNotBlank()))
        val original=requireNotNull(origin.received)
        val note=reason.trim().ifEmpty {
            if(original!=amount) "Сумма перевода изменена в журнале до сверки" else ""
        }
        return Settlement(terms.wallet,progress.next,expected,entry.revision.document,
            original,origin.revision.day,note,terms.version)
    }
}

internal data class DeadlineChange(val label:String,val day:String,val required:Long?,
                                   val before:Long?,val after:Long?)

internal fun CardProgress.expectedCredit(terms:Contract,amount:Long)=
    terms.minimumDue?.let {(it-paid()).coerceAtLeast(0L)} ?: amount

// Only the credited amount affects a statement. Fees stay in the source account.
internal fun CardProgress.changes(terms:Contract,day:String,amount:Long,remove:Boolean=false):List<DeadlineChange> {
    require(terms.type==CREDIT && amount>0)
    fun change(label:String,required:Long?,deadline:String):DeadlineChange {
        if(required==null || deadline.isBlank()) return DeadlineChange(label,deadline,required,null,null)
        val credited=paid(deadline)
        val changed=when {
            day>deadline -> credited
            remove -> Math.subtractExact(credited,amount)
            else -> Math.addExact(credited,amount)
        }
        check(changed>=0)
        return DeadlineChange(label,deadline,required,
            (required-credited).coerceAtLeast(0L),(required-changed).coerceAtLeast(0L))
    }
    return listOf(change("Обязательный платёж",terms.minimumDue,terms.due),
        change("Для льготы",terms.graceAmount,terms.graceDate))
}

internal data class CardPayment(val terms:Contract,val progress:CardProgress,val day:String,val amount:Long,val fee:Long) {
    init {
        require(terms.type==CREDIT && amount>0 && fee>=0)
        terms.checkPostingDay(day)
    }
    val debit=Math.addExact(amount,fee)
    val paidAfter=Math.addExact(progress.paid(),amount)
    val changes=progress.changes(terms,day,amount)
    val needsReason=progress.expectedCredit(terms,amount)!=amount
    fun accepts(note:String)=note.length<=256 && (!needsReason || note.isNotBlank())
}

internal fun Ledger.cardTransfers(c:Contract,originals:List<Posted>):List<CardTransfer> {
    require(c.type==CREDIT && cardStatements(c.wallet).any {it==c})
    val origins=originals.associateBy {it.revision.document}
    val known=settlements.associateBy {it.document}
    val progress=c.cardProgress(this)
    return live.mapNotNull {row->
        if(row.target!=c.wallet || row.revision.kind!=2) return@mapNotNull null
        val id=row.revision.document
        val first=origins[id] ?: return@mapNotNull null
        if(first.target!=row.target || first.wallet!=row.wallet || first.revision.kind!=2 ||
            first.revision.source !in setOf("Вручную","FinancePM")) return@mapNotNull null
        val link=known[id]
        if(link!=null) {
            // A change of payment account must not hide an earlier link.
            if(link.wallet!=c.wallet || link.statementEnd!=c.end) return@mapNotNull null
        } else if(row.wallet!=c.other || row.revision.day<c.start || first.revision.day<c.start)
            return@mapNotNull null
        CardTransfer(c,first,row,link,progress)
    }
}

// Two identical transfers can be legitimate. Recheck the reviewed revisions,
// including fees and links to other statements, before creating a second one.
data class SimilarCardCredit(val entry:Posted,val link:Settlement?)
internal class CardCreditsChanged:IllegalStateException()

internal fun Ledger.similarCardCredits(terms:Contract,day:String,amount:Long):List<SimilarCardCredit> {
    require(terms.type==CREDIT || terms.type==LOAN)
    val matches=live.filter {
        it.revision.kind==2 && it.wallet==terms.other && it.target==terms.wallet &&
            it.revision.day==day && it.received==amount
    }
    if(matches.isEmpty()) return emptyList()
    val links=settlements.associateBy {it.document}
    return matches.sortedBy {it.revision.document}.map {SimilarCardCredit(it,links[it.revision.document])}
}
