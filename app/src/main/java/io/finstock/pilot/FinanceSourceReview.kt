package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFocusManager
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun FinanceSourceReview(report:PmComparison) {
    Text("Сравнение выгрузок FinancePM",style=MaterialTheme.typography.headlineSmall)
    Text("Выбранный файл сравнивается с исходной выгрузкой, сохранённой при переносе. Убедитесь, что это один профиль. Изменения журнала FinStock сюда не входят.")
    Text("Совпало · "+report.matched+" · изменено · "+report.changed.size+
        " · добавлено · "+report.added.size+" · отсутствует · "+report.missing.size)
    if(report.orderChanged.isNotEmpty())
        Text("Изменился порядок общих записей · "+report.orderChanged.joinToString())
    if(report.anonymous>0)
        Text("Записи без ID сопоставлены только по полному совпадению полей с учётом повторов.")
    Text("Данные не меняются. Загрузки и объединения записей здесь нет.")
    var dated by remember(report) {mutableStateOf(false)}
    if(report.cutoff.isNotEmpty()) {
        OutlinedButton({dated=!dated}) {Text(if(dated) "К сравнению всего файла" else "Сверить счета на дату")}
        if(dated) {
            FinanceDayReview(report.cutoff)
            return
        }
    }
    val before=report.originalTransfers
    val after=report.selectedTransfers
    Text("Проверка переводов",style=MaterialTheme.typography.titleMedium)
    fun summary(title:String,r:PmTransferReview)=title+" · активных пар "+r.active+
        " · неактивных "+r.inactive+" · замечаний "+r.problems.size
    Text(summary("Исходный файл",before))
    Text(summary("Выбранный файл",after))
    val problems=remember(report) {
        before.problems.map {"Исходный файл · "+it}+after.problems.map {"Выбранный файл · "+it}
    }
    if(problems.isNotEmpty())
        Text("Проверьте связи переводов. Для затронутых счетов разница движений не показана.",
            color=MaterialTheme.colorScheme.error)
    val groups=linkedMapOf("Счета" to report.wallets,
        "Замечания по переводам" to problems,
        "Переводы по счетам исходного файла" to before.accounts,
        "Переводы по счетам выбранного файла" to after.accounts,
        "Пары исходного файла" to before.entries,
        "Пары выбранного файла" to after.entries,
        "Изменено" to report.changed,
        "Добавлено" to report.added,"Отсутствует" to report.missing)
    var selected by remember(report) {mutableStateOf(if(problems.isEmpty()) "Счета" else "Замечания по переводам")}
    Choice("Раздел",selected,groups.keys.toList(),{it}) {selected=it}
    if(selected=="Счета") {
        Text("Разница считается как новый файл минус исходный. Для каждого счёта учтены все активные зачисления за вычетом списаний, включая переводы и займы, без ограничения по дате. Это проверка двух файлов, а не расчёт прибыли.")
    } else if(selected=="Замечания по переводам") {
        Text("Номера строк относятся к указанному файлу. Если связь потеряна, каждая неподтверждённая сторона показана отдельно. Сверьте операции в FinancePM и создайте новую выгрузку.")
    } else if(selected.startsWith("Переводы по счетам")) {
        TransferTotalsNote()
    } else if(selected.startsWith("Пары ")) {
        Text("Только проверенные пары. В разных валютах суммы могут различаться. Неактивные пары не входят в движение денег.")
    } else {
        Text("Сопоставление по разделу и ID. Отметка available=1 означает активную запись. Отличия в записи числа могут не менять сумму. Длинные значения сокращены.")
    }
    val lines=groups.getValue(selected)
    if(lines.isEmpty() && selected=="Замечания по переводам") Text("Замечаний по переводам нет")
    else if(lines.isEmpty() && selected.startsWith("Пары ")) Text("Проверенных пар нет")
    else if(lines.isEmpty() && selected.startsWith("Переводы по счетам")) Text("Нет проверенных активных переводов")
    else key(selected) {ControlLines(lines)}
}

@Composable
internal fun FinanceDayReview(pairs:List<PmAccountPair>) {
    var date by remember {mutableStateOf(dateLabel(LocalDate.now().toString()))}
    var zone by remember {mutableStateOf("Europe/Moscow")}
    val focus=LocalFocusManager.current
    var applied by remember(pairs) {mutableStateOf<Pair<LocalDate,ZoneId>?>(null)}
    Text("Укажите день включительно и часовой пояс исходного журнала. Проверьте их перед расчётом.")
    Field(date,"Дата среза ДД.ММ.ГГГГ") {date=it;applied=null}
    Field(zone,"Часовой пояс FinancePM") {zone=it;applied=null}
    val day=runCatching {LocalDate.parse(parseDate(date))}.getOrNull()
    val tz=runCatching {ZoneId.of(zone.trim())}.getOrNull()
    if(day==null || tz==null) Text("Проверьте дату и часовой пояс.",color=MaterialTheme.colorScheme.error)
    Button({focus.clearFocus();applied=requireNotNull(day) to requireNotNull(tz)},enabled=day!=null && tz!=null) {
        Text("Сравнить остатки")
    }
    val selection=applied ?: return
    key(selection) {
        val result by rememberLoad<List<PmDayReview>>(pairs,selection) {
            withContext(Dispatchers.Default) {pairs.onDay(selection.first,selection.second)}
        }
        val rows=result
        if(rows==null) LinearProgressIndicator()
        else {
            Text("По "+dateLabel(selection.first.toString())+" · "+selection.second.id+
                " · счетов "+rows.size+" · требуют сверки "+rows.count {it.problem.isNotEmpty()})
            Text("Разница между выбранным и исходным файлом. Учтены начальные остатки и активные движения, включая переводы и займы, даже если они остались в архиве. У каждого счёта своя валюта.")
            if(rows.any {it.problem.isNotEmpty()})
                Text("Сомнительные итоги скрыты. Спорная пара перевода в любой части файла требует проверки обоих счетов.",color=MaterialTheme.colorScheme.error)
            var changes by remember {mutableStateOf(false)}
            var events by remember {mutableStateOf(false)}
            TextButton({events=!events}) {Text(if(events) "К итогам по счетам" else "Отличия движений по ID")}
            if(events) {
                Text("Сравниваются суммы со знаком и время по ID внутри каждого счёта. «Нет в срезе» также возможно при смене счёта, статуса или даты. Для остальных полей откройте сравнение всего файла.")
                val details=remember(rows) {rows.flatMap {row->row.details.map {row.title+"\n"+it}}}
                if(details.isEmpty()) Text("У проверенных счетов отличий движений нет")
                else ControlLines(details)
            } else {
                TextButton({changes=!changes}) {Text(if(changes) "Все счета" else "Только различия и спорные счета")}
                val summaries=remember(rows,changes) {
                    rows.filter {!changes || it.different}.map {it.summary()}
                }
                key(changes) {ControlLines(summaries)}
            }
        }
    }
}

@Composable
private fun TransferTotalsNote() {
    Text("Только проверенные активные переводы за весь файл. Каждая сумма указана в валюте своего счёта. Начальные остатки, прочие движения и спорные пары исключены. Эти суммы не показывают остаток счёта.")
}

@Composable
internal fun FinanceTransferReview(report:PmTransferReview) {
    Text("Переводы в файле FinancePM",style=MaterialTheme.typography.headlineSmall)
    Text("Проверяется один файл JSON версии 2. Журнал не меняется. Коды валют взяты из файла, ручные уточнения и дата среза не применяются.")
    Text("Активных пар "+report.active+" · неактивных "+report.inactive+" · замечаний "+report.problems.size)
    if(report.problems.isNotEmpty())
        Text("Не все пары прошли проверку. Итоги по счетам неполные. Сверьте ID и строки с исходной выгрузкой.",
            color=MaterialTheme.colorScheme.error)
    val groups=linkedMapOf("Замечания" to report.problems,"Проверенные пары" to report.entries,
        "По счетам" to report.accounts)
    var selected by remember(report) {mutableStateOf(if(report.problems.isEmpty()) "Проверенные пары" else "Замечания")}
    Choice("Раздел",selected,groups.keys.toList(),{it}) {selected=it}
    if(selected=="По счетам") TransferTotalsNote()
    val lines=groups.getValue(selected)
    if(lines.isEmpty()) Text(when(selected) {
        "Замечания" -> "Замечаний по переводам нет"
        "По счетам" -> "Нет проверенных активных переводов"
        else -> "Проверенных пар нет"
    }) else key(selected) {ControlLines(lines)}
}
