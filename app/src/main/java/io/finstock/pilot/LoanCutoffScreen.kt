package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalFocusManager
import java.math.BigInteger
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LoanCutoffScreen(contract:Contract,book:Ledger,account:Wallet) {
    val focus=LocalFocusManager.current
    var through by rememberSaveable {mutableStateOf(maxOf(contract.start,LocalDate.now().toString()))}
    var input by rememberSaveable {mutableStateOf(dateLabel(through))}
    var missedOnly by rememberSaveable {mutableStateOf(false)}
    val parsed=runCatching {parseDate(input)}.getOrNull()
    val valid=parsed!=null && parsed>=contract.start
    Text(account.name+" · график на дату",style=MaterialTheme.typography.titleLarge)
    Field(input,"Дата сверки · ДД.ММ.ГГГГ") {input=it}
    Button({focus.clearFocus();through=requireNotNull(parsed)},enabled=valid) {Text("Сверить график")}
    if(!valid) Text("Укажите дату с "+dateLabel(contract.start)+".",color=MaterialTheme.colorScheme.error)
    if(parsed!=through) return
    val result by key(through,book) {
        rememberLoad<LoanCutoff>(book,through) {
            withContext(Dispatchers.Default) {contract.loanCutoff(book,through)}
        }
    }
    val report=result
    if(report==null) {
        LinearProgressIndicator()
        return
    }
    fun money(n:BigInteger)=n.toBigDecimal(2).toPlainString().replace('.',',')+" "+account.currency
    Text("По "+dateLabel(through)+" включительно · версия договора "+contract.version)
    Text("Учтены привязанные платежи с последними исправлениями. Остаток счёта может отличаться.")
    Text("Остаток основного долга · "+money(report.outstanding),style=MaterialTheme.typography.titleMedium)
    Text("Просрочено по графику · "+money(report.overdue))
    Text("Срок в выбранный день · "+money(report.dueToday))
    Text("Будущие сроки · "+money(report.upcoming))
    report.next?.let {Text("Следующий срок · "+dateLabel(it.plan.date)+" · "+money(it.outstanding))}
    Text("Погашено по операциям · "+money(report.paid))
    Text("Проценты и комиссии · "+money(report.fees))
    if(report.excess.signum()>0)
        Text("Сверх графика · "+money(report.excess)+". Излишек не переносится на другие сроки.")
    if(report.later>0) Text("Платежей после выбранной даты · "+report.later+". Они исключены из сверки.")
    ToggleLabel("Только недоплаты к сроку · "+report.missed.size,missedOnly) {missedOnly=it}
    if(missedOnly && report.missed.isEmpty()) Text("По наступившим срокам недоплат не было.")
    else key(through,missedOnly) {
        ReportPage(if(missedOnly) report.missed else report.rows) {line->
            HorizontalDivider()
            Text("Срок "+dateLabel(line.plan.date)+" · план "+money(line.plan.principal.toBigInteger()))
            Text("Зачислено · "+money(line.paid)+" · осталось "+money(line.outstanding))
            line.gapAtDue?.let {Text("Не хватало в срок · "+money(it.toBigInteger()))}
            line.completed?.let {day->
                Text("Основной долг по строке погашен "+dateLabel(day))
                for(hint in contract.timing(line.plan.date,day)) Text(hint)
            }
            if(line.excess.signum()>0) Text("Излишек по строке · "+money(line.excess))
            if(line.later>0) Text("Исключено более поздних платежей · "+line.later)
            for(entry in line.payments) {
                Text(dateLabel(entry.revision.day)+" · основной долг "+money(requireNotNull(entry.received).toBigInteger())+
                    " · проценты и комиссия "+money(entry.fee.toBigInteger()))
            }
        }
    }
}
