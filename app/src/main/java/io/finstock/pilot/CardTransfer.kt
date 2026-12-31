package io.finstock.pilot

// The immutable origin is needed for the same historical references that
// Settlement uses on restore. Only the live revision determines the credit.
data class CardTransfer(
    val terms:Contract, val origin:Posted, val entry:Posted, val linked:Settlement?,
    val progress:CardProgress
) {
    val amount get()=requireNotNull(entry.received)
    val paidAfter get()=if(linked==null) Math.addExact(progress.paid(),amount) else progress.paid()-amount
    val expected get()=terms.minimumDue?.let {(it-progress.paid()).coerceAtLeast(0L)} ?: amount
    val needsReason get()=linked==null && amount!=expected

    // Re-evaluate both dates from the actual postings. A payment after the
    // first deadline can still reduce the shortfall at the second one.
    internal fun deadlineChanges():List<DeadlineChange> {
        val after=progress.copy(rows=if(linked==null) progress.rows+entry
            else progress.rows.filterNot {it.revision.document==entry.revision.document})
        fun change(label:String,amount:Long?,day:String)=DeadlineChange(
            label,day,amount,progress.left(amount,day),after.left(amount,day))
        return listOf(change("Обязательный платёж",terms.minimumDue,terms.due),
            change("Для льготы",terms.graceAmount,terms.graceDate))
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
