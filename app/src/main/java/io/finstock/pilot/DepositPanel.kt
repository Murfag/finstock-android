package io.finstock.pilot

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun DepositCloseDialog(quote:DepositClosure,dismiss:()->Unit,submit:()->Unit) {
    val currency=quote.source.currency
    val missing=quote.unsettled
    AlertDialog(onDismissRequest=dismiss,
        title={Text(if(quote.ready) "Закрыть вклад и отправить счёт в архив?" else "Сначала проверьте вклад")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(quote.source.name+" · "+dateLabel(quote.day))
                if(quote.periods.isEmpty()) Text("Ставки не указаны. Сверьте проценты самостоятельно.")
                else {
                    val received=quote.periods.filter {it.paidDay!=null && it.paidDay<=quote.day}
                    Text("Подтверждено процентов к дате возврата · "+display(received.sumOf {it.actual ?: 0L})+" "+currency)
                    Text("Уже зачисленные проценты повторно не начисляются.")
                }
                if(quote.draftPending) Text("Сохраните или отмените черновик операции.")
                quote.later?.let {Text("Есть движение или выплата процентов после даты возврата · "+dateLabel(it))}
                if(missing.isNotEmpty()) {
                    Text("Осталось сверить выплат · "+missing.size)
                    missing.take(3).forEach {Text(dateLabel(it.date)+" · план "+display(it.expected)+" "+currency)}
                    if(missing.size>3) Text("Все периоды доступны в карточке вклада.")
                }
                if(quote.ready) Text("Перевод на счёт «"+quote.target.name+"» · "+display(quote.amount)+" "+currency)
            }
        },
        confirmButton={if(quote.ready) TextButton(submit) {Text("Закрыть")}},
        dismissButton={TextButton(dismiss) {Text("Назад")}})
}

@Composable
fun DepositPanel(c:Contract,book:Ledger,account:Wallet,target:Wallet,busy:Boolean,finish:(Contract,Long)->Unit) {
    val now=LocalDate.now().toString()
    val today=maxOf(now,c.start)
    var asOf by remember(c) {mutableStateOf(dateLabel(today))}
    Field(asOf,"Дата сверки процентов") {asOf=it}
    if(today>c.end) {
        val atMaturity=asOf==dateLabel(c.end)
        TextButton({asOf=dateLabel(if(atMaturity) today else c.end)}) {
            Text(if(atMaturity) "Сверить на сегодня" else "Сверить на конец срока")
        }
    }
    val forecast by rememberLoad<Pair<String,InterestReview?>>(c,book,asOf) {
        val requested=asOf
        requested to withContext(Dispatchers.Default) {
            runCatching {
                val day=parseDate(requested)
                c.interestReview(book.depositSnapshot(day),day)
            }.getOrNull()
        }
    }
    val result=forecast?.takeIf {it.first==asOf}
    val review=result?.second
    val f=review?.totals
    if(result==null) LinearProgressIndicator()
    else if(f==null) Text("Проверьте дату, начало договора и интервалы ставок.")
    else {
        fun amount(value:Long)=display(value)+" "+account.currency
        Text("Остаток на дату · "+amount(f.balance))
        Text("Начислено по плану · "+amount(f.planned))
        Text("Получено к этой дате · "+amount(f.received))
        if(f.afterTerm!=0L) Text("Из них после окончания срока · "+amount(f.afterTerm))
        if(f.variance!=0L) {
            Text("План по подтверждённым выплатам · "+amount(f.matchedPlan))
            Text("Факт минус план по этим выплатам · "+amount(f.variance))
        }
        if(f.due!=0L) Text("Завершённые периоды без подтверждения · "+amount(f.due))
        if(f.future!=0L) Text("План по будущим датам выплат · "+amount(f.future))
        if(f.atEnd==null) Text("Расчёт процентов заканчивается "+dateLabel(c.end)+". Поздние зачисления учтены по дате поступления.")
        else {
            Text("На вкладе к концу срока · "+amount(f.atEnd))
            Text(if(c.capitalise) "С учётом капитализации, без последующих пополнений и снятий." else
                "При неизменном остатке. Проценты зачисляются отдельно на счёт "+target.name+".")
        }
        key(c,book,asOf) {
            val periods=requireNotNull(review).periods
            var expanded by remember {mutableStateOf(false)}
            var offset by remember {mutableStateOf(0)}
            OutlinedButton({expanded=!expanded}) {
                Text(if(expanded) "Скрыть периоды" else "Выплаты на дату сверки")
            }
            if(expanded) {
                val through=parseDate(asOf)
                Text("План за полные периоды. Будущие операции исключены. Зачислить проценты здесь нельзя.")
                val stop=minOf(offset+6,periods.size)
                Text("Периоды "+(offset+1)+"–"+stop+" из "+periods.size)
                if(offset>0) TextButton({offset-=6}) {Text("Предыдущие периоды")}
                for(i in offset until stop) {
                    val period=periods[i]
                    HorizontalDivider()
                    Text(dateLabel(period.date)+" · "+period.paymentState(through))
                    Text("План выплаты · "+amount(period.expected))
                    if(period.actual!=null) {
                        Text("Зачислено "+dateLabel(requireNotNull(period.paidDay))+" · "+amount(period.actual))
                        Text("Отклонение · "+amount(period.actual-period.expected))
                        if(period.expected!=period.recalculated)
                            Text("По текущим условиям · "+amount(period.recalculated))
                    }
                }
                if(stop<periods.size) TextButton({offset=stop}) {Text("Следующие периоды")}
            }
        }
    }
    if(now>=c.start && c.start<c.end) EarlyForm(c,book,account,target,busy,finish)
}

@Composable
private fun EarlyForm(c:Contract,book:Ledger,account:Wallet,target:Wallet,busy:Boolean,finish:(Contract,Long)->Unit) {
    var open by remember(c) {mutableStateOf(false)}
    OutlinedButton({open=!open},enabled=!busy) {Text(if(open) "Свернуть досрочное закрытие" else "Закрыть досрочно по выписке")}
    if(!open) return
    var date by remember {mutableStateOf("")}
    var terms by remember {mutableStateOf("")}
    var actual by remember {mutableStateOf("")}
    var note by remember {mutableStateOf("")}
    var confirmation by remember {mutableStateOf<Pair<Contract,Long>?>(null)}
    var error by remember {mutableStateOf(false)}
    Text("Укажите фактические условия от открытия до дня расторжения включительно. Сначала сверьте прежние выплаты. При удержаниях внесите их отдельно до закрытия.")
    if(c.payoutEnds().isNotEmpty()) Text("Промежуточные даты до расторжения сохранятся. Заключительный период закончится в день расторжения.")
    Field(date,"Дата расторжения") {date=it}
    OutlinedTextField(terms,{terms=it.take(32000)},Modifier.fillMaxWidth(),minLines=2,
        label={Text("Новые интервалы и ставки")},placeholder={Text("01.01.2026 15.01.2026 0,1")})
    Field(actual,"Последняя выплата процентов по выписке") {actual=it}
    Field(note,"Основание пересчёта") {note=it}
    if(error) Text("Проверьте дату, ставки, остаток, пояснение и предыдущие выплаты.",color=MaterialTheme.colorScheme.error)
    Button({
        confirmation=runCatching {
            val revised=c.termination(parseDate(date),terms,note)
            val amount=if(actual.matches(Regex("0([,.]0{1,2})?"))) 0L else minor(actual)
            revised.validate(book)
            val periods=revised.projection(book)
            require(periods.dropLast(1).all {it.actual!=null || it.expected==0L})
            require(periods.last().actual==null && (amount>0 || periods.last().expected==0L))
            require(book.balances.getValue(c.wallet)>0)
            Math.addExact(book.balances.getValue(c.wallet),amount)
            revised to amount
        }.getOrNull()
        error=confirmation==null
    },enabled=!busy) {Text("Сверить возврат")}
    confirmation?.let { (row,amount)->
        AlertDialog(onDismissRequest={confirmation=null},title={Text("Подтвердить расторжение?")},
            text={Text("План последней выплаты "+display(row.projection(book).last().expected)+
                ", по выписке "+display(amount)+". На счёт "+target.name+" поступит всего "+
                display(Math.addExact(book.balances.getValue(c.wallet),amount))+" "+account.currency+
                ". Счёт будет в архиве. Прежние условия останутся в истории.")},
            confirmButton={TextButton({confirmation=null;finish(row,amount)},enabled=!busy) {Text("Подтвердить закрытие")}},
            dismissButton={TextButton({confirmation=null}) {Text("Назад")}})
    }
}

@Composable
internal fun InterestDetails(c:Contract,book:Ledger,period:ModelPeriod,currency:String) {
    val result by rememberLoad<Pair<String,List<InterestDay>?>>(c,book,period) {
        period.date to withContext(Dispatchers.Default) {
            runCatching {c.interestDays(book,period)}.getOrNull()
        }
    }
    val loaded=result?.takeIf {it.first==period.date}
    if(loaded==null) {LinearProgressIndicator();return}
    val days=loaded.second
    if(days==null) {
        Text("Не удалось сверить расчёт с текущими данными. Откройте договор заново.",color=MaterialTheme.colorScheme.error)
        return
    }
    fun amount(value:Long)=display(value)+" "+currency
    Text("Расчёт с "+dateLabel(days.first().date.toString())+" по "+dateLabel(period.date),style=MaterialTheme.typography.titleMedium)
    Text(if(c.minimum) "Для всех дней взят минимальный остаток за период выплаты." else "Проценты от остатка каждого дня.")
    Text(if(c.daily) "Округление каждый день." else "Округление при выплате. Нарастающий итог показан до копеек для сверки. Строки не складываются.")
    Text("Итог по текущим данным · "+amount(period.recalculated))
    period.actual?.let {actual->
        Text("При сверке ожидалось · "+amount(period.expected))
        Text("Получено · "+amount(actual)+" · "+dateLabel(requireNotNull(period.paidDay)))
    }
    Text("Движения учтены по дате влияния на остаток. Подтверждённая капитализация входит в движения следующего дня.")
    ReportPage(days) {row->
        HorizontalDivider()
        Text(dateLabel(row.date.toString())+" · "+row.percent.replace('.',',')+"% годовых · дней в году "+row.yearDays)
        if(row.movement!=0L) Text("Движения за день · "+amount(row.movement))
        if(row.projectedCredit!=0L) Text("Капитализация по плану · "+amount(row.projectedCredit))
        Text("Остаток · "+amount(row.balance))
        Text("База начисления · "+amount(row.basis))
        row.roundedDaily?.let {Text("Начислено за день · "+amount(it))}
        Text("С начала периода · "+amount(row.cumulative))
    }
}
