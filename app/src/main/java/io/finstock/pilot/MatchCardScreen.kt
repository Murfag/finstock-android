package io.finstock.pilot

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class TransferList(val items:List<CardTransfer>?)

@Composable
internal fun MatchCardScreen(book:Ledger,dao:Journal,account:Wallet,c:Contract,busy:Boolean,
                            submit:(CardTransfer,String)->Unit) {
    val loaded by rememberLoad<TransferList>(book,c) {
        withContext(Dispatchers.IO) {
            try {TransferList(dao.cardTransfers(c))}
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {TransferList(null)}
        }
    }
    val names=remember(book.wallets) {book.wallets.associateBy {it.id}}
    val currency=account.currency
    val title=account.name+" · "+dateLabel(c.end)
    Text("Переводы из журнала",style=MaterialTheme.typography.titleLarge)
    Text("Выписка · "+title)
    Text("Выберите уже проведённый перевод. Привязка и её отмена меняют только расчёт по выписке. Остатки и комиссия сохраняются.")
    Text("Счёт списания · "+names.getValue(c.other).name+" · с "+dateLabel(c.start))
    val result=loaded
    if(result==null) {
        Text("Загрузка переводов…")
        LinearProgressIndicator()
        return
    }
    val options=result.items
    if(options==null) {
        Text("Не удалось проверить переводы. Откройте выписку заново.",color=MaterialTheme.colorScheme.error)
        return
    }
    if(options.isEmpty()) {
        Text("Подходящих переводов нет. Проверьте исходный счёт и другие выписки.")
        return
    }
    var query by remember {mutableStateOf("")}
    var selected by remember {mutableStateOf<CardTransfer?>(null)}
    val rows=remember(options,query) {
        val term=query.trim()
        options.filter {item->
            val row=item.entry
            term.isEmpty() || row.revision.title.contains(term,true) || row.revision.note.contains(term,true) ||
                display(item.amount).contains(term.replace('.',',')) || dateLabel(row.revision.day).contains(term)
        }
    }
    Field(query,"Поиск по дате, сумме, названию или заметке") {query=it}
    if(rows.isEmpty()) Text("Совпадений нет")
    else key(query) {
        ReportPage(rows) {item->
            val row=item.entry
            val from=names.getValue(row.wallet)
            HorizontalDivider()
            Text(dateLabel(row.revision.day)+" · "+display(item.amount)+" "+currency,
                style=MaterialTheme.typography.titleMedium)
            Text(from.name+" → "+account.name+" · № "+row.creation)
            if(row.revision.title.isNotBlank()) Text(row.revision.title)
            if(row.revision.note.isNotBlank()) Text(row.revision.note)
            if(row.fee>0) Text("Комиссия отдельно · "+display(row.fee)+" "+currency)
            if(item.linked!=null) Text("Учтён в этой выписке")
            val usable=item.linked!=null || !from.archived
            TextButton({selected=item},enabled=!busy && usable) {
                Text(if(item.linked==null) "Выбрать перевод" else "Снять привязку")
            }
        }
    }
    val choice=selected ?: return
    val attach=choice.linked==null
    var reason by remember(choice) {mutableStateOf("")}
    AlertDialog(
        onDismissRequest={selected=null},
        title={Text(if(attach) "Учесть перевод в выписке?" else "Убрать перевод из выписки?")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(title)
                Text(dateLabel(choice.entry.revision.day)+" · "+display(choice.amount)+" "+currency)
                Text("Зачислено по выписке · "+display(choice.progress.paid())+" → "+display(choice.paidAfter)+" "+currency)
                Text("Движения денег не изменятся.")
                HorizontalDivider()
                Text("Сколько не хватает к каждому сроку",style=MaterialTheme.typography.titleSmall)
                for(change in remember(choice) {choice.deadlineChanges()}) {
                    val due=if(change.day.isBlank()) "нет даты" else dateLabel(change.day)
                    val difference=when {
                        change.required==null -> "сумма не указана"
                        change.before==null || change.after==null -> "нужен срок"
                        else -> display(change.before)+" → "+display(change.after)+" "+currency
                    }
                    Text(change.label+" · "+due)
                    Text(difference)
                    if(change.before!=null && choice.entry.revision.day>change.day)
                        Text("Перевод позже срока",color=MaterialTheme.colorScheme.error)
                }
                if(choice.needsReason) {
                    Text("До обязательной суммы оставалось "+display(choice.expected)+" "+currency)
                    Field(reason,"Пояснение при расхождении") {if(it.length<=256) reason=it}
                }
            }
        },
        confirmButton={TextButton({
            selected=null
            submit(choice,reason)
        },enabled=!busy && (!choice.needsReason || reason.isNotBlank())) {
            Text(if(attach) "Привязать перевод" else "Снять без отмены перевода")
        }},
        dismissButton={TextButton({selected=null}) {Text("Отмена")}}
    )
}
