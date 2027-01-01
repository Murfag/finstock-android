package io.finstock.pilot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.room.Embedded
import kotlinx.coroutines.CancellationException

// The journal can be both evidence for a calculation and the source of
// a payment. Keep these roles separate, even for the same document.
data class JournalTaxLink(
    @Embedded val bill:TaxBill,
    val evidenceRevision:Int?,val selectedAmount:Long?,val selectedIncluded:Boolean?,
    val allocated:Long?,val paidTotal:Long
) {
    fun title()=(if(bill.business) "ИП" else "Личное")+" · "+bill.name+" · версия "+bill.version+
        " · "+dateLabel(bill.start)+" — "+dateLabel(bill.end)
    fun decision()=(if(selectedIncluded==true) "Включено " else "Исключено ")+rubles(requireNotNull(selectedAmount))+
        " · версия операции "+requireNotNull(evidenceRevision)
    fun balance()="Начислено "+rubles(bill.total)+" · уплачено "+rubles(paidTotal)+" · "+taxBalanceLabel(bill.total-paidTotal)
}

data class JournalTaxReview(val document:String,val links:List<JournalTaxLink>) {
    val locked get()=links.any {it.allocated!=null}

    internal fun details(revision:Int,voided:Boolean):List<String> = buildList {
        if(locked) add("Платёж распределён по налогам. Исправление и отмена в журнале недоступны.")
        for(link in links) {
            add(link.title())
            link.allocated?.let {add("Из этой операции зачтено "+rubles(it))}
            if(link.evidenceRevision!=null) {
                add(link.decision())
                if(voided || revision!=link.evidenceRevision) add("Требуется сверка исходной операции")
            }
            add(link.balance())
        }
    }

    internal fun impact(draft:Draft,cancel:Boolean,book:Ledger):List<String> {
        require(draft.document==document && draft.base>0)
        if(links.isEmpty()) return emptyList()
        check(!locked)
        val currency=book.wallets.first {it.id==draft.wallet}.currency
        val amount=if(cancel) 0L else MoneyExpression.evaluate(draft.amount)
        return buildList {
            add("Потребуют сверки в разделе «Налоги» · "+links.size)
            add("Суммы начислений и оплат сохранятся. Исходные решения останутся в истории.")
            for(link in links) {
                val bill=link.bill
                add(link.title())
                add(link.decision())
                add(link.balance())
                if(draft.base!=link.evidenceRevision) add("Операция уже менялась после выбора.")
                if(cancel) {
                    add("После отмены операция станет недоступна для нового расчёта.")
                    continue
                }
                if(draft.day !in bill.start..bill.end) add("Новая дата вне периода начисления.")
                if(draft.business!=bill.business) add("Назначение операции и профиль начисления различаются.")
                if(currency!="RUB") add("На новом счёте операция не в рублях.")
                else if(amount<requireNotNull(link.selectedAmount))
                    add("Новая сумма "+rubles(amount)+" меньше выбранной части.")
            }
        }
    }
}

internal class TaxJournalChanged:IllegalStateException()
internal data class TaxJournalLoad(val review:JournalTaxReview?)

@Composable
internal fun rememberJournalTaxes(dao:Journal,document:String):TaxJournalLoad? {
    val result by rememberLoad<TaxJournalLoad>(dao,document) {
        try {TaxJournalLoad(dao.journalTaxes(document))}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {TaxJournalLoad(null)}
    }
    return result
}
