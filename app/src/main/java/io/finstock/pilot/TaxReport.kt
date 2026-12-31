package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// A payment can cover multiple bills. Only the allocated part belongs to a row.
// The cash document and the liability have independent identifier spaces.
internal fun Taxes.businessPayments(range:ClosedRange<String>)=allocatedPayments(range,true)

private fun Taxes.allocatedPayments(range:ClosedRange<String>,business:Boolean):List<Figure> {
    val bills=latest.filter {it.business==business}.associateBy {it.id}
    val wallets=book.wallets.associate {it.id to it.name}
    return payments.mapNotNull {part->
        val bill=bills[part.bill] ?: return@mapNotNull null
        val tx=cash.getValue(part.document)
        if(tx.revision.day !in range) return@mapNotNull null
        val caption=bill.name+" · "+wallets.getValue(tx.wallet)+" · начисление "+bill.id
        Figure(tx.revision.day,caption,part.amount,part.document,origin=ReportOrigin.TAX,taxBill=bill.id)
    }.sortedWith(compareBy<Figure> {it.day}.thenBy {it.document}.thenBy {it.taxBill})
}

internal data class TaxReview(
    val bill:TaxBill,val paid:List<Figure>,val basis:BasisSummary?,val changed:Boolean,
    val versions:List<TaxBill>
) {
    val paidAmount=paid.fold(java.math.BigInteger.ZERO) {sum,part->sum+requireNotNull(part.value).toBigInteger()}
    val remaining=bill.total.toBigInteger()-paidAmount
}

internal fun Taxes.reviewFor(row:Figure,through:String):TaxReview {
    require(row.origin==ReportOrigin.TAX && row.day<=through)
    val bill=latest.single {it.id==row.taxBill.ifEmpty {row.document}}
    val paid=allocatedPayments("0001-01-01"..through,bill.business).filter {it.taxBill==bill.id}
    if(row.taxBill.isNotEmpty()) require(paid.any {it.document==row.document && it.value==row.value})
    // An unusually large basis must not hide a recorded liability or its payments.
    val basis=try {summary(bill)} catch(_:ArithmeticException) {null}
    return TaxReview(bill,paid,basis,stale(bill),history.filter {it.id==bill.id})
}

internal fun Taxes.chargeComponents(rows:List<Figure>):List<Figure> {
    val bills=latest.associateBy {it.id}
    return rows.flatMap {row->
        require(row.origin==ReportOrigin.TAX && row.taxBill.isEmpty())
        val b=bills.getValue(row.document)
        require(b.business && row.value==b.total)
        val label=b.name+" · "+b.regime+" · версия "+b.version
        val status=if(!b.confirmed || stale(b)) " · требует сверки" else ""
        buildList {
            add(row.copy(title=label+" · исходная сумма"+status,value=b.amount))
            if(b.adjustment!=null) add(row.copy(title=label+" · корректировка · "+b.reason,
                value=Math.subtractExact(b.total,b.amount)))
        }
    }
}

@Composable
internal fun TaxReportDetails(taxes:Taxes,row:Figure,through:String,first:String) {
    val result by rememberLoad<TaxReview>(taxes,row,through) {
        withContext(Dispatchers.Default) {taxes.reviewFor(row,through)}
    }
    val review=result
    if(review==null) { LinearProgressIndicator();return }
    val b=review.bill
    Text(b.name+" · "+b.regime,style=MaterialTheme.typography.titleMedium)
    Text(if(b.business) "Обязательство ИП" else "Личное обязательство")
    Text("Начисление "+b.id+" · "+b.direction)
    Text(dateLabel(b.start)+" — "+dateLabel(b.end)+" · срок "+dateLabel(b.due))
    Text("Действующая версия "+b.version+" · "+b.rule)
    taxes.scope(b)?.let {Text(it.caption()+" · "+it.source)}
    if(b.source.isNotBlank()) Text("Основание · "+b.source)
    if(b.adjustment!=null) {
        Text("Исходная сумма · "+rubles(b.amount))
        Text("Изменение · "+rubles(b.total-b.amount))
    }
    if(b.reason.isNotBlank()) Text("Причина · "+b.reason)
    val future=b.pendingAt(through)
    Text((if(future) "За пределами отчёта · " else "Начислено · ")+rubles(b.total))
    if(!b.confirmed || review.changed)
        Text("Требуется сверка начисления или исходных данных",color=MaterialTheme.colorScheme.error)

    val position by rememberLoad<TaxPosition?>(taxes,b.id,first,through) {
        withContext(Dispatchers.Default) {taxes.positions(first,through).find {it.bill.id==b.id}}
    }
    position?.let {p->
        HorizontalDivider()
        Text("Сверка за период",style=MaterialTheme.typography.titleMedium)
        Text("На начало · "+rubles(p.opening))
        Text((if(b.due<b.end) "По сроку обязательства за период · " else "Начислено за период · ")+rubles(p.charge))
        Text("Уплачено за период · "+rubles(p.paid))
        Text("На конец · "+rubles(p.closing))
        Text("Отрицательный остаток означает аванс или переплату.")
    }
    HorizontalDivider()
    Text("Оплаты по "+dateLabel(through),style=MaterialTheme.typography.titleMedium)
    Text("Учитываются платежи с начала учёта. Начисление приведено по последней версии.")
    Text("Оплачено · "+review.paidAmount.calendarMoney())
    when {
        b.pendingAt(through) -> Text("Платёж внесён до конца периода и срока. В долг и переплату на выбранную дату не включён.")
        review.remaining.signum()>0 -> Text("К оплате · "+review.remaining.calendarMoney())
        review.remaining.signum()<0 -> Text("Переплата · "+review.remaining.abs().calendarMoney())
        else -> Text("Полностью оплачено")
    }
    if(review.paid.isNotEmpty()) ReportPage(review.paid) {line->
        val selected=row.taxBill.isNotEmpty() && row.document==line.document
        val cash=taxes.cash.getValue(line.document)
        val wallet=taxes.book.wallets.first {it.id==cash.wallet}
        Text((if(selected) "Выбранный платёж · " else "")+dateLabel(line.day)+" · "+wallet.name)
        Text("Зачтено · "+rubles(line.value)+" · документ "+line.document)
        if(-cash.amount!=line.value) Text("Весь платёж · "+rubles(-cash.amount))
    }
    val sources=taxes.sources(b)
    if(sources.isNotEmpty()) {
        HorizontalDivider()
        Text("Выбранные операции",style=MaterialTheme.typography.titleMedium)
        val sums=review.basis
        if(sums==null) Text("Сумма превышает предел расчёта. Проверьте строки по отдельности.")
        else {
            Text("Доходы · "+rubles(sums.income)+" · расходы · "+rubles(sums.expenses))
            Text("Исключено · "+rubles(sums.excluded))
            if(sums.unresolved.isNotEmpty()) Text("Требуют сверки и не вошли в суммы · "+sums.unresolved.size)
            if(sums.overlaps.isNotEmpty()) Text("Есть и в других обязательствах · "+sums.overlaps.size)
        }
        ReportPage(sources) {source->
            val cash=taxes.cash[source.document]
            val active=cash!=null && cash.revision.version==source.revision
            val prefix=when {
                !active->"Изменено или отменено"
                source.included->"Включено"
                else->"Исключено"
            }
            Text(prefix+" · "+rubles(source.amount)+" · "+source.reason)
            if(active) Text(dateLabel(cash.revision.day)+" · "+cash.revision.label)
            Text("Документ "+source.document+" · версия "+source.revision)
            if(sums?.overlaps?.contains(source.document)==true) Text("Есть в другом начислении")
        }
    }
    if(review.versions.size>1) {
        HorizontalDivider()
        Text("Версии начисления",style=MaterialTheme.typography.titleMedium)
        ReportPage(review.versions) {v->
            Text("№ "+v.version+" · "+dateLabel(v.changed)+" · "+rubles(v.total))
            Text(listOf(v.source,v.reason).filter {it.isNotBlank()}.joinToString(" · "))
        }
    }
}
