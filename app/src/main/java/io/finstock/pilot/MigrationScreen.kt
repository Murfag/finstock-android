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
    var loans by mutableStateOf(emptySet<Int>())
    var approved by mutableStateOf(false)
    fun reset() {
        loans=emptySet();raw="";result=null;edits=emptyMap();ignored=emptySet();archive=emptyList();approved=false
    }
    fun options():Cutover {
        val map=codes.split(",").filterNot {it.isBlank()}.associate {
            val parts=it.split("=")
            require(parts.size==2)
            parts.first().trim() to parts.last().trim()
        }
        return Cutover(parseDate(day),year.takeUnless {it.isBlank()}?.toInt(),place,zone.trim(),map,ignored,edits,loans)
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
internal fun SourceRow.archiveSection()=if(type==GUIDE && note.substringBefore(" · ")==SHOP_SETTINGS) SHOP_SETTINGS else type

internal fun filterSources(rows:List<SourceRow>,section:String,query:String):List<SourceRow> {
    val term=query.trim()
    return rows.filter {
        (section=="Все" || it.archiveSection()==section) &&
            (term.isEmpty() || it.raw.contains(term,true) || it.note.contains(term,true) || it.day.contains(term))
    }
}

@Composable
fun ReviewSources(form:MigrationForm,recheck:()->Unit,close:()->Unit) {
    val migration=form.result
    val rows=migration?.archive ?: form.archive
    val groups=remember(rows) {rows.groupingBy {it.archiveSection()}.eachCount()}
    var filter by remember(rows) {mutableStateOf(if(LOAN_REVIEW in groups) LOAN_REVIEW else if(REVIEW in groups) REVIEW else "Все")}
    var page by remember(rows) {mutableIntStateOf(0)}
    var query by remember(rows) {mutableStateOf("")}
    val filtered=remember(rows,filter,query) {filterSources(rows,filter,query)}
    val summaries=remember(rows) {historyTotals(rows)}
    var showSummary by remember(rows) {mutableStateOf(false)}
    val edit=migration!=null && !form.pm && !migration.trial.same
    Text("Контрольная ведомость",style=MaterialTheme.typography.titleLarge)
    if(migration!=null) {
        val split=migration.totals.indexOf("После переноса")
        var mode by remember(migration) {mutableStateOf("Изменения")}
        Choice("Сравнение",mode,listOf("Изменения","До переноса","После переноса"),{it}) {mode=it}
        val lines=remember(migration,mode) {
            when(mode) {
                "До переноса" -> migration.totals.subList(1,split)
                "После переноса" -> migration.totals.drop(split+1)
                else -> migration.changes
            }
        }
        key(mode) { ControlLines(lines) }
    }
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
    Field(query,"Поиск по тексту, примечанию или дате ГГГГ-ММ-ДД") {query=it;page=0}
    Text(if(filtered.isEmpty()) "Совпадений нет" else "Строк "+filtered.size+" · страница "+(page+1)+" из "+((filtered.size+9)/10))
    if(page>0) TextButton({page--}) {Text("Предыдущие")}
    for(row in filtered.drop(page*10).take(10)) key(row.source,row.line) {
        HorizontalDivider()
        Text("№ "+row.line+" · "+row.type+" "+row.day)
        SelectionContainer {Text(row.raw)}
        Text(row.note)
        if(form.pm && migration!=null && !migration.trial.same && (row.type==LOAN_REVIEW || row.line in form.loans)) {
            Text("При выборе появится отдельный расчётный кошелёк. Выдача и возврат пройдут переводами без доходов и расходов. Сверьте исходную сумму и остаток. Закрытый кошелёк попадёт в архив.")
            OutlinedButton({
                form.loans=if(row.line in form.loans) form.loans-row.line else form.loans+row.line
                recheck()
            }) {Text(if(row.line in form.loans) "Убрать заём из расчёта" else "Включить заём в расчёт")}
        }
        if(edit) {
            val variants=remainderChoices(row,form.edits[row.line] ?: row.raw)
            if(variants.isNotEmpty()) {
                Text("Что означает первый вес? В архив попадёт только расход. Остаток не добавится на склад.")
                for(option in variants) OutlinedButton({
                    form.edits=form.edits+(row.line to option.corrected)
                    form.ignored=form.ignored-row.line
                    recheck()
                }) {Text(option.caption)}
            }
            if(row.line in form.edits) TextButton({
                form.edits=form.edits-row.line
                recheck()
            }) {Text("Вернуть исходный текст")}
        }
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

@Composable
internal fun ControlLines(lines:List<String>) {
    if(lines.isEmpty()) {
        Text("Изменений в ведомости нет")
        return
    }
    var query by remember(lines) {mutableStateOf("")}
    var page by remember(lines) {mutableIntStateOf(0)}
    if(lines.size>10) Field(query,"Поиск в ведомости") {query=it;page=0}
    val matching=remember(lines,query) {
        if(query.isBlank()) lines else lines.filter {it.contains(query.trim(),ignoreCase=true)}
    }
    Text("Строк · "+matching.size+" из "+lines.size)
    if(page>0) TextButton({page--}) {Text("Назад по ведомости")}
    val start=page*10
    for(i in start until minOf(start+10,matching.size)) {
        SelectionContainer { Text(matching[i]) }
        HorizontalDivider()
    }
    if(start+10<matching.size) TextButton({page++}) {Text("Дальше по ведомости")}
}
