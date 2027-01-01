package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun TaxComparisonView(db:PilotDb,state:Taxes,bill:TaxBill) {
    Text("История начисления",style=MaterialTheme.typography.titleLarge)
    Text(bill.name)
    var result by remember(db,state,bill) {mutableStateOf<TaxComparison?>(null)}
    var failed by remember(db,state,bill) {mutableStateOf(false)}
    LaunchedEffect(db,state,bill) {
        try {result=db.taxDao().compareEvidence(state,bill)}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {failed=true}
    }
    val check=result
    if(check==null) {
        Text(if(failed) "Не удалось сверить версии. Проверьте исходные операции." else "Загружаем сохранённые операции…")
        return
    }
    val previous=check.before
    if(previous!=null) {
        Text("Версии "+previous.bill.version+" → "+bill.version,style=MaterialTheme.typography.titleMedium)
        Text("Изменение начисления · "+requireNotNull(check.amountDelta).calendarMoney())
        Text("Изменение разницы доходов и расходов · "+requireNotNull(check.differenceDelta).calendarMoney())
        Text("Изменённых строк с учётом добавленных и убранных · "+check.changes)
        TaxMonthImpact(previous.bill,bill)
        val paid=state.paid(bill.id)
        if(paid>0L) {
            Text("Сравнение с учётом всех внесённых платежей · "+rubles(paid))
            for(h in listOf(previous.bill,bill)) Text("По версии "+h.version+" · "+taxBalanceLabel(h.total-paid))
            Text("Для обеих версий взяты одни и те же платежи из текущего журнала. Остаток на дату записи мог отличаться.")
        }
    }
    if(check.stale>0) Text("После версии "+bill.version+" изменено или отменено в журнале · "+check.stale,
        color=MaterialTheme.colorScheme.error)
    Text("Суммы ниже сохранены на момент каждой версии. Разница выбранных доходов и расходов служит для сверки.")
    for(item in listOfNotNull(previous,check.after)) {
        val h=item.bill
        HorizontalDivider()
        Text("Версия "+h.version+" · "+dateLabel(h.changed)+" · "+h.name,style=MaterialTheme.typography.titleMedium)
        Text(h.regime+" · "+h.direction+" · "+(if(h.business) "ИП" else "Личное"))
        Text(dateLabel(h.start)+" — "+dateLabel(h.end)+" · срок "+dateLabel(h.due))
        Text(h.source+" · "+h.rule)
        Text("Исходная сумма · "+rubles(h.amount))
        item.calculation?.let {trace->
            Text("Повторная сверка по сохранённым операциям · база "+rubles(trace.base))
            val rule=requireNotNull(approvedRules.byId(h.rule))
            for(line in rule.explanation(trace,item.income.longValueExact())) Text(line)
        }
        if(h.adjustment!=null) Text("Уточнённая сумма · "+rubles(h.adjustment))
        if(h.reason.isNotBlank()) Text("Причина · "+h.reason)
        Text("Итог версии "+h.version+" · "+rubles(h.total))
        Text(if(h.confirmed) "Сумма сверена с документом" else "Сумма не подтверждена")
        Text("Доходы · "+item.income.calendarMoney()+" · расходы · "+item.expenses.calendarMoney())
        Text("Разница · "+item.difference.calendarMoney()+" · исключено · "+item.excluded.calendarMoney())
    }
    HorizontalDivider()
    Text("Исходные операции",style=MaterialTheme.typography.titleMedium)
    if(check.rows.isEmpty()) {Text("В этих версиях операции не выбирали");return}
    val wallets=remember(state) {state.book.wallets.associate {it.id to it.name}}
    var filter by remember {mutableStateOf("Все строки")}
    val options=buildList {
        add("Все строки")
        if(previous!=null) add("Изменения между версиями")
        add("Изменено в журнале")
        add("В других обязательствах")
    }
    Choice("Показать",filter,options,{it}) {filter=it}
    val visible=remember(check,filter) {
        when(filter) {
            "Изменения между версиями"->check.rows.filter {it.changed}
            "Изменено в журнале"->check.rows.filter {it.needsCheck}
            "В других обязательствах"->check.rows.filter {it.otherBills.isNotEmpty()}
            else->check.rows
        }
    }
    Text("Показано · "+visible.size+" из "+check.rows.size)
    Text("Названия счетов и сведения о других обязательствах приведены на сегодня.")
    key(filter) {
        ReportPage(visible) {row->
            HorizontalDivider()
            Text((if(previous==null) "Операция" else row.status)+" · "+row.document.take(8),
                style=MaterialTheme.typography.titleMedium)
            for(entry in listOfNotNull(row.before,row.after)) {
                val line=entry.line
                Text("Начисление "+line.version+" · операция "+line.revision+" · "+dateLabel(entry.day))
                Text(listOf(entry.label,entry.title,wallets[entry.wallet].orEmpty(),
                    if(entry.business) "ИП" else "Личное").filter {it.isNotBlank()}.joinToString(" · "))
                Text((if(entry.kind==1) "Поступление" else "Расход")+" · "+entry.posting.toBigInteger().abs().calendarMoney())
                Text((if(line.included) "Включено" else "Исключено")+" · "+rubles(line.amount)+" · "+line.reason)
            }
            if(row.needsCheck) {
                val live=row.latest
                if(live==null) Text("В журнале операция отменена")
                else {
                    val currency=state.book.wallets.first {it.id==live.wallet}.currency
                    Text("Сейчас в журнале · версия "+live.revision.version+" · "+dateLabel(live.revision.day))
                    Text(listOf(live.revision.label,live.revision.title,wallets[live.wallet].orEmpty(),
                        display(live.amount)+" "+currency).filter {it.isNotBlank()}.joinToString(" · "))
                }
            }
            for((other,line) in row.otherBills) {
                Text("Также выбрано · "+other.name+" · "+rubles(line.amount)+" · операция "+line.revision)
                if(row.latest?.revision?.version!=line.revision) Text("Источник другого обязательства требует сверки")
            }
        }
    }
}
