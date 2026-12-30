package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.text.selection.SelectionContainer

class MigrationForm {
    var day by mutableStateOf(todayLabel())
    var year by mutableStateOf("")
    var zone by mutableStateOf("Europe/Moscow")
    var place by mutableStateOf("Склад")
    var codes by mutableStateOf("")
    var raw by mutableStateOf("")
    var pm by mutableStateOf(false)
    var result by mutableStateOf<MigrationTrial?>(null)
    var archive by mutableStateOf(emptyList<SourceRow>())
    var edits by mutableStateOf(emptyMap<Int,String>())
    var ignored by mutableStateOf(emptySet<Int>())
    var approved by mutableStateOf(false)
    fun reset() {
        raw="";result=null;edits=emptyMap();ignored=emptySet();archive=emptyList();approved=false
    }
    fun options():Cutover {
        val map=codes.split(",").filterNot {it.isBlank()}.associate {
            val parts=it.split("=")
            require(parts.size==2)
            parts.first().trim() to parts.last().trim()
        }
        return Cutover(parseDate(day),year.takeUnless {it.isBlank()}?.toInt(),place,zone.trim(),map,ignored,edits)
    }
}
@Composable
fun ImportOptions(form:MigrationForm,choose:(Boolean)->Unit,archive:()->Unit) {
    Text("Перенос истории",style=MaterialTheme.typography.titleLarge)
    Text("Сначала FinancePM в пустой профиль. Затем блокнот. При переносе сверьте каждый счёт и остатки до подтверждения.")
    Field(form.day,"Дата среза ДД.ММ.ГГГГ") {form.day=it}
    Field(form.zone,"Часовой пояс FinancePM") {form.zone=it}
    Field(form.codes,"Коды валют по ID, например 10=RUB,20=USD") {form.codes=it}
    OutlinedButton({choose(true)}) {Text("Проверить financePM.data")}
    Field(form.year,"Год записей без года, если известен") {form.year=it}
    Field(form.place,"Склад начальных остатков") {form.place=it}
    OutlinedButton({choose(false)}) {Text("Проверить блокнот TXT (UTF-8)")}
    OutlinedButton(archive) {Text("Архив и спорные строки")}
}
@Composable
fun ReviewSources(form:MigrationForm,recheck:()->Unit,close:()->Unit) {
    val migration=form.result
    val rows=migration?.archive ?: form.archive
    val groups=remember(rows) {rows.groupingBy {it.type}.eachCount()}
    var filter by remember(rows) {mutableStateOf(if(REVIEW in groups) REVIEW else "Все")}
    var page by remember(rows) {mutableIntStateOf(0)}
    val filtered=remember(rows,filter) {rows.filter {filter=="Все" || it.type==filter}}
    val summaries=remember(rows) {historyTotals(rows)}
    var showSummary by remember(rows) {mutableStateOf(false)}
    val edit=migration!=null && !form.pm && !migration.trial.same
    Text("Контрольная ведомость",style=MaterialTheme.typography.titleLarge)
    migration?.totals?.forEach {Text(it)}
    Text(groups.entries.joinToString(" · ") {it.key+" "+it.value})
    if(migration!=null && !migration.trial.same) {
        Text("Строки на сверку останутся в архиве. Их суммы и количества не включены в остатки.")
        ToggleLabel("Сверены все счета, остатки и пропуски",form.approved) {form.approved=it}
    }
    if(summaries.isNotEmpty()) {
        OutlinedButton({showSummary=!showSummary}) {Text(if(showSummary) "Свернуть итоги" else "История выпуска по месяцам")}
        if(showSummary) {
            Text("По разобранным записям. Спорные строки и остатки исключены. На склад и прибыль не влияет.")
            summaries.forEach {Text(it)}
        }
    }
    Choice("Показать",filter,listOf("Все")+groups.keys,{it}) {filter=it;page=0}
    Text("Страница "+(page+1)+" из "+((filtered.size+9)/10))
    if(page>0) TextButton({page--}) {Text("Предыдущие")}
    for(row in filtered.drop(page*10).take(10)) key(row.source,row.line) {
        HorizontalDivider()
        Text("№ "+row.line+" · "+row.type+" "+row.day)
        SelectionContainer {Text(row.raw)}
        Text(row.note)
        if(edit && row.note.startsWith(BAG_REVIEW)) {
            for(material in listOf("ПВД","ПНД")) OutlinedButton({
                val body=cleanNote(form.edits[row.line] ?: row.raw).replaceFirst(Regex("""(?iu)^пакет(?:ы)?\s+"""),"")
                form.edits=form.edits+(row.line to (material+" "+body))
                form.ignored=form.ignored-row.line
                recheck()
            }) {Text("Материал · "+material)}
        }
        if(edit) {
            var expanded by remember {mutableStateOf(false)}
            TextButton({expanded=!expanded}) {Text("Исправить или исключить")}
            if(expanded) {
                var value by remember {mutableStateOf(form.edits[row.line] ?: row.raw)}
                OutlinedTextField(value,{if(it.length<=4096) value=it},singleLine=true,label={Text("Новая строка")})
                Button({form.edits=form.edits+(row.line to value);form.ignored=form.ignored-row.line;recheck()},enabled=value.isNotBlank()) {Text("Пересчитать")}
                TextButton({form.ignored=if(row.line in form.ignored) form.ignored-row.line else form.ignored+row.line;recheck()}) {
                    Text(if(row.line in form.ignored) "Вернуть строку" else "Исключить из наличия")
                }
            }
        }
    }
    if(filtered.size>(page+1)*10) TextButton({page++}) {Text("Следующие")}
    if(migration==null) TextButton(close) {Text("Закрыть архив")}
}
