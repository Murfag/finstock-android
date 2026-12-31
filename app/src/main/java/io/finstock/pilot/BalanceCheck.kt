package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

// Compare an unsigned external figure with a displayed magnitude. No posting
// or auto-correction. Keep signed balances for accounts in PmStatement.
internal fun checkedAmount(text:String):Long? {
    val amount=text.trim()
    if(!amount.matches(Regex("[0-9]{1,17}([.,][0-9]{1,2})?"))) return null
    return runCatching {amount.replace(',','.').toBigDecimal().movePointRight(2).longValueExact()}.getOrNull()
}

internal fun balanceCheck(expected:Long,text:String,currency:String):String {
    if(text.isBlank()) return ""
    val actual=checkedAmount(text) ?: return "Проверьте сумму. Введите число без знака, максимум два дробных знака."
    val delta=actual-expected
    return if(delta==0L) "Совпадает" else "В источнике "+(if(delta>0) "больше на " else "меньше на ")+
        display(kotlin.math.abs(delta))+" "+currency
}

data class LoanControl(val id:String,val label:String,val signed:Long) {
    val amount get()=if(signed<0) Math.negateExact(signed) else signed
    fun matches(value:String)=checkedAmount(value)==amount
}

@Composable
internal fun LoanChecks(form:MigrationForm,loans:List<LoanControl>) {
    var expanded by remember {mutableStateOf(false)}
    val stale=form.loanAmounts.keys-loans.map {it.id}.toSet()
    val errors=loans.count {row->form.loanAmounts[row.id]?.let {!row.matches(it)}==true}+stale.size
    OutlinedButton({expanded=!expanded}) {
        Text("Сверить займы · "+loans.size+" · расхождений "+errors)
    }
    if(errors>0) Text("Исправьте или уберите контрольные суммы по займам.",color=MaterialTheme.colorScheme.error)
    if(!expanded) return
    Text("Укажите остаток без знака по каждому договору, который хотите проверить. Направление показано отдельно. Проводки не создаются.")
    for(id in stale) TextButton({form.checkLoan(id,"")}) {Text("Убрать сверку исключённого займа "+id)}
    key(loans) {
        ReportPage(loans) {row->
            val text=form.loanAmounts[row.id].orEmpty()
            val caption=when {row.signed>0 -> "Вам должны"; row.signed<0 -> "Вы должны"; else -> "Закрыт"}
            Text(row.label+" · "+caption+" · "+rubles(row.amount))
            Field(text,"Остаток по договору, ₽") {form.checkLoan(row.id,it)}
            if(text.isNotBlank()) Text(balanceCheck(row.amount,text,"₽"))
        }
    }
}
