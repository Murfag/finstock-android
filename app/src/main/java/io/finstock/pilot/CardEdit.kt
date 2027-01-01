package io.finstock.pilot

// Snapshot of the statement that the user actually reviewed. A different
// payment can change either deadline without changing the edited document.
data class CardReview(val terms:Contract,val progress:CardProgress,val original:Posted,val currency:String):PaymentReview {
    override fun impact(draft:Draft,cancel:Boolean):List<String> {
        check(draft.document==original.revision.document && draft.base==original.revision.version)
        check(draft.kind==2 && draft.wallet==original.wallet && draft.target==original.target)
        val others=progress.copy(rows=progress.rows.filterNot {it.revision.document==draft.document})
        val credit=if(cancel) 0L else MoneyExpression.evaluate(draft.amount)
        val fee=if(cancel || draft.fee.isBlank()) 0L else MoneyExpression.evaluate(draft.fee)
        if(!cancel && (credit!=original.received || original.fee!=fee) && draft.note.isBlank())
            throw MissingPaymentReason()
        val changes=if(cancel) progress.changes(terms,original.revision.day,requireNotNull(original.received),true)
            else others.changes(terms,draft.day,credit)
        fun delta(old:Long,new:Long)=display(old)+" → "+display(new)+" "+currency
        return buildList {
            add("Выписка за период до "+dateLabel(terms.end))
            add("Зачислено · "+delta(progress.paid(),Math.addExact(others.paid(),credit)))
            for(change in changes) {
                val before=progress.left(change.required,change.day)
                if(before==null || change.after==null) add(change.label+" · нет суммы или срока")
                else add(change.label+" · не хватает к "+dateLabel(change.day)+" · "+delta(before,change.after))
            }
            if(!cancel) add("Списание с комиссией · "+delta(Math.addExact(-original.amount,original.fee),Math.addExact(credit,fee)))
        }
    }
}

internal class MissingPaymentReason:IllegalArgumentException()

internal fun Ledger.cardReview(document:String):CardReview? {
    val link=settlements.firstOrNull {it.document==document} ?: return null
    val terms=cardStatements(link.wallet).firstOrNull {it.end==link.statementEnd} ?: return null
    val progress=terms.cardProgress(this)
    val row=progress.rows.firstOrNull {it.revision.document==document} ?: return null
    return CardReview(terms,progress,row,wallets.first {it.id==terms.wallet}.currency)
}

// The end of the statement identifies its payment group. A correction keeps
// this key even when the account used for future payments changes.
data class StatementRevision(val before:Contract,val after:Contract,val progress:CardProgress) {
    val tooEarly get()=progress.rows.map {it.revision.day}.filter {it<after.start}.minOrNull()
    internal fun comparison(currency:String):List<String> {
        fun target(amount:Long?,day:String):String {
            val date=day.takeIf {it.isNotEmpty()}?.let(::dateLabel) ?: "срок не указан"
            val sum=amount?.let {display(it)+" "+currency} ?: "сумма не указана"
            val missing=progress.left(amount,day)?.let {"не хватает "+display(it)+" "+currency} ?: "недоплата неизвестна"
            return date+" · "+sum+" · "+missing
        }
        return listOf(
            "Обязательный платёж",
            "Было · "+target(before.minimumDue,before.due),
            "Станет · "+target(after.minimumDue,after.due),
            "Для сохранения льготы",
            "Было · "+target(before.graceAmount,before.graceDate),
            "Станет · "+target(after.graceAmount,after.graceDate)
        )
    }
}

internal fun Ledger.statementRevision(row:Contract):StatementRevision {
    require(row.type==CREDIT)
    val prior=cardStatements(row.wallet).single {it.end==row.end}
    val latest=contracts.filter {it.wallet==row.wallet}.maxOf {it.version}
    require(row.version==latest+1)
    return StatementRevision(prior,row,prior.cardProgress(this))
}

internal class StaleStatement:IllegalStateException()
