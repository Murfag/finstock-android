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
        Checkbox(onlyOpen,{onlyOpen=it})
        Text("Только с остатком или без данных",Modifier.padding(top=10.dp))
    }
    key(through) {
        val loaded by rememberLoad<List<StatementReview>>(book,through) {
            withContext(Dispatchers.Default) {book.cardCalendar(through)}
        }
        val rows=loaded
        if(rows==null) LinearProgressIndicator()
        else {
            val visible=if(onlyOpen) rows.filter {it.needsReview} else rows
            if(rows.isEmpty()) Text("Нет выписок на эту дату.")
            else if(visible.isEmpty()) Text("Все указанные суммы внесены. Снимите фильтр для проверки сроков.")
            else key(onlyOpen) {
                ReportPage(visible) {row->
                    val c=row.terms
                    val title=row.wallet.name+" · "+dateLabel(c.end)
                    HorizontalDivider()
                    Text(title,style=MaterialTheme.typography.titleMedium)
                    StatementAmounts(row,through)
                    TextButton({open(c)}) {Text("Вся выписка · "+title)}
                }
            }
        }
    }
}

@Composable
internal fun StatementAmounts(row:StatementReview,through:String) {
    val c=row.terms
    Text("Период "+dateLabel(c.start)+" – "+dateLabel(c.end))
    Text("Зачислено на "+dateLabel(through)+" · "+display(row.credited)+" "+row.wallet.currency)
    Deadline("Обязательный платёж",row.mandatory,row.wallet.currency)
    Deadline("Для льготы",row.grace,row.wallet.currency)
}

@Composable
private fun Deadline(title:String,t:StatementTarget,currency:String) {
    val amount=t.amount?.let {display(it)+" "+currency} ?: "сумма неизвестна"
    val date=if(t.due.isEmpty()) "срок не указан" else "до "+dateLabel(t.due)+" включительно"
    Text(title+" · "+amount+" · "+date,style=MaterialTheme.typography.titleSmall)
    t.remaining?.let {Text("Осталось на выбранную дату · "+display(it)+" "+currency)}
    t.gap?.let {gap->
        if(gap==0L) Text("К "+dateLabel(t.due)+" сумма внесена")
        else Text("На "+dateLabel(t.due)+" не хватало "+display(gap)+" "+currency,
            color=MaterialTheme.colorScheme.error)
    }
}
