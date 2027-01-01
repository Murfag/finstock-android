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
    LoanBreakdown(contract,account,report)
}

@Composable
internal fun LoanBreakdown(contract:Contract,account:Wallet,report:LoanCutoff,open:((Posted)->Unit)?=null) {
    val through=report.through
    var missedOnly by rememberSaveable(through,contract.wallet) {mutableStateOf(false)}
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
    Text("План процентов по всему графику · "+money(report.plannedInterest))
    Text("Проценты в графике указаны по договору. В платеже проценты и комиссия записаны одной суммой.")
    if(report.excess.signum()>0)
        Text("Сверх графика · "+money(report.excess)+". Излишек не переносится на другие сроки.")
    if(report.later>0) Text("Платежей после выбранной даты · "+report.later+". Они исключены из сверки.")
    UnlinkedLoanPanel(account,report.unlinked,open)
    ToggleLabel("Только недоплаты к сроку · "+report.missed.size,missedOnly) {missedOnly=it}
    if(missedOnly && report.missed.isEmpty()) Text("По наступившим срокам недоплат не было.")
    else key(through,missedOnly) {
        ReportPage(if(missedOnly) report.missed else report.rows) {line->
            HorizontalDivider()
            Text("Срок "+dateLabel(line.plan.date)+" · план "+money(line.plan.principal.toBigInteger()))
            Text("План процентов · "+money(line.plan.interest.toBigInteger())+
                " · проценты и комиссии по операциям · "+money(line.fees))
            Text("Зачислено · "+money(line.paid)+" · осталось "+money(line.outstanding))
            line.gapAtDue?.let {Text("Не хватало в срок · "+money(it.toBigInteger()))}
            line.completed?.let {day->
                Text("Основной долг по строке погашен "+dateLabel(day))
                for(hint in contract.timing(line.plan.date,day)) Text(hint)
            }
            if(line.excess.signum()>0) Text("Излишек по строке · "+money(line.excess))
            if(line.later>0) Text("Исключено более поздних платежей · "+line.later)
            for(entry in line.payments) {
                val label=dateLabel(entry.revision.day)+" · основной долг "+money(requireNotNull(entry.received).toBigInteger())+
                    " · проценты и комиссия "+money(entry.fee.toBigInteger())
                if(open==null) Text(label) else TextButton({open(entry)}) {Text(label)}
            }
        }
    }
}

@Composable
internal fun BankLoanSummary(loan:BankLoan,open:()->Unit) {
    val report=loan.cutoff
    if(loan.unlinked.isNotEmpty()) {
        val sum=loan.unlinked.sumOf {it.credit.toBigInteger()}.toBigDecimal(2).toPlainString().replace('.',',')
        Text(loan.wallet.name+" · вне графика "+sum+" "+loan.wallet.currency+" · переводов "+loan.unlinked.size)
    }
    if(report==null) {
        Text(loan.wallet.name+" · нужны данные договора")
        if(loan.unlinked.isNotEmpty()) TextButton(open) {Text(loan.wallet.name+" · переводы без графика")}
        return
    }
    fun amount(value:BigInteger)=value.toBigDecimal(2).toPlainString().replace('.',',')+" "+loan.wallet.currency
    TextButton(open) {Text(loan.wallet.name+" · график кредита")}
    Text("Основной долг · "+amount(report.outstanding))
    if(report.overdue.signum()>0) Text("В том числе просрочено · "+amount(report.overdue))
    val first=report.earliestOpen
    if(first==null) Text("Основной долг по графику погашен")
    else {
        Text("Первый непогашенный срок · "+dateLabel(first.plan.date)+" · "+amount(first.outstanding))
        Text("Проценты по плану за этот срок · "+amount(first.plan.interest.toBigInteger()))
        Text("Уже внесено процентов и комиссий за этот срок · "+amount(first.fees))
    }
    if(report.excess.signum()>0) Text("Сверх графика · "+amount(report.excess))
}

@Composable
internal fun UnlinkedLoanPanel(account:Wallet,rows:List<UnlinkedLoanTransfer>,open:((Posted)->Unit)?) {
    if(rows.isEmpty()) return
    val total=remember(rows) {rows.sumOf {it.credit.toBigInteger()}.toBigDecimal(2).toPlainString().replace('.',',')}
    Text("Зачислено вне графика · "+total+" "+account.currency,style=MaterialTheme.typography.titleMedium)
    Text("Эти переводы уже изменили баланс счёта. Срок погашения не выбран. Сверьте выписку перед новой оплатой.")
    Text("Для привязки подходящего перевода откройте срок в банковских продуктах и выберите «Переводы из журнала».")
    ReportPage(rows) {row->
        val entry=row.entry
        val title=dateLabel(entry.revision.day)+" · без привязки "+display(row.credit)+" "+account.currency
        if(open==null) Text(title) else TextButton({open(entry)}) {Text(title)}
        Text(row.source.name+" · комиссия "+display(entry.fee)+" "+row.source.currency+" · "+entry.revision.document.take(8))
    }
}
