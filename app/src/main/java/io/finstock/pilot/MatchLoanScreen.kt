package io.finstock.pilot

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class LoanChoices(val entries:List<LoanTransfer>?)

@Composable
internal fun MatchLoanScreen(book:Ledger,dao:Journal,account:Wallet,contract:Contract,date:String,
                             busy:Boolean,submit:(LoanTransfer,String)->Unit) {
    val loaded by rememberLoad<LoanChoices>(book,contract,date) {
        withContext(Dispatchers.IO) {
            try {LoanChoices(dao.loanTransfers(contract,date))}
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {LoanChoices(null)}
        }
    }
    val wallets=remember(book.wallets) {book.wallets.associateBy {it.id}}
    val title=account.name+" · срок "+dateLabel(date)
    val currency=account.currency
    Text("Погашение из журнала",style=MaterialTheme.typography.titleLarge)
    Text(title)
    Text("Счёт списания · "+wallets.getValue(contract.other).name)
    Text("Выберите перевод, который банк зачёл в этот срок. Привязка и её снятие не меняют счета и комиссию.")
    val result=loaded
    if(result==null) {
        LinearProgressIndicator()
        return
    }
    val choices=result.entries
    if(choices==null) {
        Text("Не удалось сверить договор. Откройте график заново.",color=MaterialTheme.colorScheme.error)
        return
    }
    if(choices.isEmpty()) {
        Text("Подходящих переводов нет. Проверьте счёт списания, дату договора и другие строки графика.")
        return
    }
    var query by remember {mutableStateOf("")}
    var selected by remember {mutableStateOf<LoanTransfer?>(null)}
    Field(query,"Поиск по сумме, дате, названию или заметке") {query=it}
    val rows=remember(choices,query) {
        val text=query.trim()
        choices.filter {item->
            val r=item.entry.revision
            text.isEmpty() || display(item.amount).contains(text.replace('.',',')) ||
                dateLabel(r.day).contains(text) || r.title.contains(text,true) || r.note.contains(text,true)
        }.sortedBy {it.linked==null}
    }
    if(rows.isEmpty()) Text("Совпадений нет")
    else key(query) {
        ReportPage(rows) {item->
            val payment=item.entry
            val from=wallets.getValue(payment.wallet)
            HorizontalDivider()
            Text(dateLabel(payment.revision.day)+" · "+display(item.amount)+" "+currency,
                style=MaterialTheme.typography.titleMedium)
            Text(from.name+" → "+account.name+" · № "+payment.creation)
            if(payment.revision.title.isNotBlank()) Text(payment.revision.title)
            if(payment.revision.note.isNotBlank()) Text(payment.revision.note)
            Text("Проценты и комиссия · "+display(payment.fee)+" "+currency)
            when {
                item.linked!=null->Text("Уже учтён в этой строке")
                from.archived->Text("Счёт списания в архиве.")
                item.amount>item.review.principalLeft->Text("Больше остатка по строке. Делить перевод между сроками нельзя.")
                !item.fits->Text("Первоначальная сумма перевода больше долга по графику.")
            }
            TextButton({selected=item},enabled=!busy && (item.linked!=null || item.fits && !from.archived)) {
                Text(if(item.linked==null) "Выбрать перевод" else "Снять привязку")
            }
        }
    }
    val choice=selected ?: return
    val attach=choice.linked==null
    val before=choice.review
    val after=remember(choice) {choice.preview()}
    var note by remember(choice) {mutableStateOf("")}
    AlertDialog(
        onDismissRequest={selected=null},
        title={Text(if(attach) "Учесть перевод в графике?" else "Исключить перевод из графика?")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(title)
                Text(dateLabel(choice.entry.revision.day)+" · "+display(choice.amount)+" "+currency)
                Text("Проценты и комиссия · "+display(choice.entry.fee)+" "+currency)
                Text("Остаток по строке · "+display(before.principalLeft)+" → "+display(after.principalLeft)+" "+currency)
                Text("Нехватка к сроку · "+display(before.deadlineGap)+" → "+display(after.deadlineGap)+" "+currency)
                for(line in contract.timing(date,choice.entry.revision.day)) Text(line)
                if(choice.entry.revision.day>java.time.LocalDate.now().toString()) Text("Платёж с будущей датой.")
                Text("Движения денег сохранятся.")
                if(choice.needsReason) Field(note,"Пояснение к изменению или расхождению") {if(it.length<=256) note=it}
            }
        },
        confirmButton={TextButton({selected=null;submit(choice,note)},
            enabled=!busy && (!choice.needsReason || note.isNotBlank())) {
            Text(if(attach) "Привязать перевод" else "Снять без отмены перевода")
        }},
        dismissButton={TextButton({selected=null}) {Text("Отмена")}}
    )
}
