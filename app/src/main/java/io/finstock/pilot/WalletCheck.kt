package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

@Composable
internal fun WalletCheck(form:MigrationForm,rows:List<PmStatement>) {
    var open by remember {mutableStateOf(false)}
    var selected by remember {mutableStateOf(rows.first().id)}
    val accounts=remember(rows) {rows.associateBy {it.id}}
    val stale=form.staleAccounts(rows)
    val problems=rows.filter {row->row.id in stale || form.balances[row.id]?.let {!row.matches(it)}==true}
    val entered=rows.count {it.id in form.balances}
    OutlinedButton({open=!open}) {
        Text((if(open) "Свернуть счета" else "Сверить счета")+" · совпало "+(entered-problems.size)+" из "+rows.size)
    }
    if(problems.isNotEmpty()) {
        Text("Требуют проверки · "+problems.size+". Исправьте введённый остаток или очистите поле для ручной сверки.",
            color=MaterialTheme.colorScheme.error)
        TextButton({open=true;selected=problems.first().id}) {Text("К первому расхождению")}
    }
    if(!open) return
    Text("Сравните с остатком FinancePM на дату среза. Ввод необязателен. Значения для сверки не создают операций и не сохраняются после закрытия.")
    val index=rows.indexOfFirst {it.id==selected}.coerceAtLeast(0)
    val row=rows[index]
    Choice("Счёт",row.id,rows.map {it.id},{id->
        val item=accounts.getValue(id)
        item.name+" · "+item.currency+if(item.archived) " · в архиве" else ""
    }) {selected=it}
    key(row.id) {
        Text("Счёт "+(index+1)+" из "+rows.size+" · ID "+row.id)
        if(row.name!=row.original) Text("Название в источнике · "+row.original.ifBlank {"не указано"})
        Text("Начальный остаток · "+display(row.opening)+" "+row.currency)
        for((kind,flow) in row.flows) {
            val label=when(kind) {
                "Операция"->"Доходы и расходы"
                "Перевод"->"Переводы"
                else->kind
            }
            Text(label+" · "+flow.count)
            Text("Пришло "+flow.incoming.pmMoney()+" · ушло "+flow.outgoing.pmMoney()+" "+row.currency)
        }
        Text("Включено движений · "+row.posted+" из "+row.total)
        Text("В FinStock · "+display(row.closing)+" "+row.currency,style=MaterialTheme.typography.titleMedium)
        val value=form.balances[row.id].orEmpty()
        OutlinedTextField(value,{if(it.length<=32) form.compareBalance(row.id,it,row)},modifier=Modifier.testTag("pm-comparison"),singleLine=true,
            label={Text("В FinancePM, "+row.currency)})
        if(row.id in stale) Text("Введите остаток заново для текущего счёта.")
        else if(value.isNotBlank()) {
            val difference=row.difference(value)
            when {
                difference==null->Text("Укажите сумму с точностью до двух знаков.",color=MaterialTheme.colorScheme.error)
                difference.signum()==0->Text("Остатки совпали")
                else->Text("FinancePM минус FinStock · "+difference.pmMoney()+" "+row.currency,
                    color=MaterialTheme.colorScheme.error)
            }
        }
        if(row.skipped.isNotEmpty()) {
            var details by remember {mutableStateOf(false)}
            TextButton({details=!details}) {Text("Не учтено в остатке · "+row.skipped.size)}
            if(details) {
                val notes=remember(row) {row.skipped.map {"№ "+it.line+" · "+dateLabel(it.day)+" · "+it.reason}}
                ControlLines(notes)
            }
        }
        if(index>0) TextButton({selected=rows[index-1].id}) {Text("Предыдущий счёт")}
        if(index<rows.lastIndex) TextButton({selected=rows[index+1].id}) {Text("Следующий счёт")}
    }
}
