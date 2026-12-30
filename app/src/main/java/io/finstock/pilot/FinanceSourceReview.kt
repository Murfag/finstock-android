package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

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
