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
    val groups=linkedMapOf("Счета" to report.wallets,"Изменено" to report.changed,
        "Добавлено" to report.added,"Отсутствует" to report.missing)
    var selected by remember(report) {mutableStateOf("Счета")}
    Choice("Раздел",selected,groups.keys.toList(),{it}) {selected=it}
    if(selected=="Счета") {
        Text("Разница считается как новый файл минус исходный. Для каждого счёта учтены все активные зачисления за вычетом списаний, включая переводы и займы, без ограничения по дате. Это проверка двух файлов, а не расчёт прибыли.")
    } else {
        Text("Сопоставление по разделу и ID. Отметка available=1 означает активную запись. Отличия в записи числа могут не менять сумму. Длинные значения сокращены.")
    }
    key(selected) {ControlLines(groups.getValue(selected))}
}
