package io.finstock.pilot

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StatementCalendar(book:Ledger,open:(Contract)->Unit) {
    val focus=LocalFocusManager.current
    var through by rememberSaveable {mutableStateOf(LocalDate.now().toString())}
    var raw by rememberSaveable {mutableStateOf(dateLabel(through))}
    var onlyOpen by rememberSaveable {mutableStateOf(false)}
    var onlyMissed by rememberSaveable {mutableStateOf(false)}
    val date=runCatching {parseDate(raw)}.getOrNull()
    Text("Сроки по всем картам",style=MaterialTheme.typography.titleLarge)
    Field(raw,"На дату · ДД.ММ.ГГГГ") {raw=it}
    Row {
        Button({focus.clearFocus();through=requireNotNull(date)},enabled=date!=null) {Text("Показать сроки")}
        TextButton({
            focus.clearFocus()
            through=LocalDate.now().toString()
            raw=dateLabel(through)
        }) {Text("Сегодня")}
    }
    if(date==null) Text("Проверьте дату.",color=MaterialTheme.colorScheme.error)
    if(date!=through) return
    Text("По "+dateLabel(through)+" включительно · действующие карты. Период уже начался. Используются последние исправления выписок.")
    Text("Учтены только привязанные зачисления без комиссий. Суммы для двух сроков не складываются. Условия льготы сверьте с банком.")
    Row {
        Checkbox(onlyOpen,{onlyOpen=it;if(it) onlyMissed=false})
        Text("Только с остатком или без данных",Modifier.padding(top=10.dp))
    }
    ToggleLabel("Была недоплата в срок, включая погашенные",onlyMissed) {
        onlyMissed=it
        if(it) onlyOpen=false
    }
    key(through) {
        val loaded by rememberLoad<CardOverview>(book,through) {
            withContext(Dispatchers.Default) {book.cardOverview(through)}
        }
        val overview=loaded
        if(overview==null) LinearProgressIndicator()
        else {
            val rows=overview.periods
            PendingCardCredits(overview.pending,through)
            val visible=when {
                onlyMissed -> rows.filter {it.missedDeadline}
                onlyOpen -> rows.filter {it.needsReview}
                else -> rows
            }
            if(rows.isEmpty()) Text("Нет выписок на эту дату.")
            else if(visible.isEmpty() && onlyMissed) Text("По известным суммам и наступившим срокам недоплат нет.")
            else if(visible.isEmpty()) Text("Все указанные суммы внесены. Снимите фильтр для проверки сроков.")
            else key(onlyOpen,onlyMissed) {
                ReportPage(visible) {row->
                    val c=row.terms
                    val title=row.wallet.name+" · "+dateLabel(c.end)
                    HorizontalDivider()
                    Text(title,style=MaterialTheme.typography.titleMedium)
                    StatementAmounts(row,through)
                    key(row.wallet.id,c.end,c.version,through,row.payments) {BankCheck(row,through)}
                    TextButton({open(c)}) {Text("Вся выписка · "+title)}
                }
            }
        }
    }
}

@Composable
private fun BankCheck(row:StatementReview,through:String) {
    var show by remember {mutableStateOf(false)}
    TextButton({show=!show}) {Text(if(show) "Скрыть сверку" else "Сверить зачисления с банком")}
    if(!show) return
    Text("Сравните сумму всех зачислений по этой выписке с начала периода до каждой даты включительно. Сверка временная, платежи не создаются.")
    if(row.days.isNotEmpty()) {
        Text("Зачисления за день и с начала выписки без комиссий",style=MaterialTheme.typography.titleSmall)
        ReportPage(row.days) {day->
            Text(dateLabel(day.date)+" · за день "+display(day.amount)+" · всего "+display(day.total)+" "+row.wallet.currency)
        }
    }
    val totals=remember(row,through) {
        buildMap {
            put(through,row.credited)
            for(target in listOf(row.mandatory,row.grace)) row.creditedAt(target,through)?.let {put(target.due,it)}
        }.toSortedMap()
    }
    for((day,amount) in totals) key(day) {
        var raw by remember {mutableStateOf("")}
        val currency=row.wallet.currency
        Text("По "+dateLabel(day)+" · "+display(amount)+" "+currency)
        Field(raw,"Зачислено по данным банка, "+currency) {raw=it}
        if(raw.isNotBlank()) Text(balanceCheck(amount,raw,currency))
    }
}

@Composable
internal fun StatementAmounts(row:StatementReview,through:String) {
    val c=row.terms
    Text("Период "+dateLabel(c.start)+" – "+dateLabel(c.end))
    Text("Зачислено на "+dateLabel(through)+" · "+display(row.credited)+" "+row.wallet.currency)
    Deadline("Обязательный платёж",row.mandatory,row.wallet.currency,row.days.firstOrNull {it.metMandatory}?.date)
    Deadline("Для льготы",row.grace,row.wallet.currency,row.days.firstOrNull {it.metGrace}?.date)
}

@Composable
private fun Deadline(title:String,t:StatementTarget,currency:String,met:String?) {
    val amount=t.amount?.let {display(it)+" "+currency} ?: "сумма неизвестна"
    val date=if(t.due.isEmpty()) "срок не указан" else "до "+dateLabel(t.due)+" включительно"
    Text(title+" · "+amount+" · "+date,style=MaterialTheme.typography.titleSmall)
    t.remaining?.let {Text("Осталось на выбранную дату · "+display(it)+" "+currency)}
    t.completion(met)?.let {Text(it)}
    t.gap?.let {gap->
        if(gap==0L) Text("К "+dateLabel(t.due)+" сумма внесена")
        else Text("На "+dateLabel(t.due)+" не хватало "+display(gap)+" "+currency,
            color=MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun PendingCardCredits(groups:List<CardCredits>,through:String,open:((Posted)->Unit)?=null) {
    if(groups.isEmpty()) return
    Text("Переводы без выписки",style=MaterialTheme.typography.titleMedium)
    Text("Баланс карты уже изменился. Эти зачисления не уменьшают суммы по выпискам. Перед повторной оплатой сверьте их с банком.")
    Text("Чтобы привязать подходящий перевод, откройте выписку в банковских продуктах и выберите «Переводы из журнала».")
    ReportPage(groups) {group->
        val account=group.wallet
        var show by rememberSaveable(through,account.id) {mutableStateOf(false)}
        TextButton({show=!show}) {
            Text(account.name+" · без выписки "+group.total+" "+account.currency+" · переводов "+group.entries.size)
        }
        if(show) {
            Text("С "+dateLabel(group.start)+" по "+dateLabel(through)+" включительно")
            key(account.id,through) {
                ReportPage(group.entries) {item->
                    val tx=item.entry
                    val label=dateLabel(tx.revision.day)+" · без выписки "+display(item.credit)+" "+account.currency
                    if(open==null) Text(label) else TextButton({open(tx)}) {Text(label)}
                    Text(item.source.name+" · комиссия "+display(tx.fee)+" "+item.source.currency+" · "+tx.revision.document.take(8))
                }
            }
        }
    }
}
