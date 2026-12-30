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
    } else if(selected.startsWith("Пары ")) {
        Text("Только проверенные пары. В разных валютах суммы могут различаться. Неактивные пары не входят в движение денег.")
    } else {
        Text("Сопоставление по разделу и ID. Отметка available=1 означает активную запись. Отличия в записи числа могут не менять сумму. Длинные значения сокращены.")
    }
    val lines=groups.getValue(selected)
    if(lines.isEmpty() && selected=="Замечания по переводам") Text("Замечаний по переводам нет")
    else if(lines.isEmpty() && selected.startsWith("Пары ")) Text("Проверенных пар нет")
    else key(selected) {ControlLines(lines)}
}
