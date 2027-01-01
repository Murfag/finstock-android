package io.finstock.pilot

// Both statements and loan instalments use the same journal confirmation
// boundary. Recompute the entire affected row before accepting the write.
sealed interface PaymentReview {
    fun impact(draft:Draft,cancel:Boolean):List<String>
}

internal data class LoanPaymentReview(
    val terms:Contract,val row:InstallmentReview,val original:Posted,val currency:String
):PaymentReview {
    override fun impact(draft:Draft,cancel:Boolean):List<String> {
        check(draft.document==original.revision.document && draft.base==original.revision.version)
        check(draft.kind==2 && draft.wallet==original.wallet && draft.target==original.target)
        val remaining=row.payments.filterNot {it.revision.document==draft.document}
        val edited=if(cancel) null else {
            terms.checkPostingDay(draft.day)
            val principal=MoneyExpression.evaluate(draft.amount)
            val charge=if(draft.fee.isBlank()) 0L else MoneyExpression.evaluate(draft.fee)
            require(principal>0 && charge>=0 && principal<=Long.MAX_VALUE-charge)
            if((principal!=original.received || charge!=original.fee) && draft.note.isBlank())
                throw MissingPaymentReason()
            original.copy(revision=original.revision.copy(day=draft.day),amount=-principal,received=principal,fee=charge)
        }
        val after=row.copy(payments=if(edited==null) remaining else remaining+edited)
        fun delta(before:Long,next:Long)=display(before)+" → "+display(next)+" "+currency
        fun format(value:java.math.BigInteger)=value.toBigDecimal(2).toPlainString().replace('.',',')
        val excess=after.credited-row.plan.principal.toBigInteger()
        return buildList {
            add("Кредит · срок по графику "+dateLabel(row.plan.date))
            add("Остаток по строке · "+delta(row.principalLeft,after.principalLeft))
            add("Нехватка к сроку · "+delta(row.deadlineGap,after.deadlineGap))
            add("Проценты и комиссии по строке · "+format(row.charges)+" → "+format(after.charges)+" "+currency)
            if(excess.signum()>0) add("Сверх графика · "+format(excess)+" "+currency+". Сверьте сумму с банком.")
            if(edited!=null) {
                addAll(terms.timing(row.plan.date,edited.revision.day))
                if(edited.revision.day>java.time.LocalDate.now().toString()) add("Платёж с будущей датой.")
            }
        }
    }
}

internal fun Ledger.paymentReview(document:String):PaymentReview? {
    val link=settlements.firstOrNull {it.document==document} ?: return null
    val terms=settlementTerms(link.wallet,link.period)
    if(terms.type!=LOAN) return cardReview(document)
    val original=live.firstOrNull {it.revision.document==document} ?: return null
    val row=terms.loanSchedule(this).single {it.plan.date==link.statementEnd}
    return LoanPaymentReview(terms,row,original,wallets.first {it.id==terms.wallet}.currency)
}
