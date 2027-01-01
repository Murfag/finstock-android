package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

data class RateEdit(val start:String,val end:String,val percent:String,val reason:String)
data class RateQuote(val prior:Contract,val next:Contract,val edit:RateEdit,
    val before:List<ModelPeriod>,val after:List<ModelPeriod>)

internal fun Contract.quoteRate(book:Ledger,edit:RateEdit):RateQuote {
    require(type in listOf(SAVINGS,DEPOSIT) && terms.isNotBlank())
    require(edit.start in start..end && edit.end in edit.start..end && edit.reason.isNotBlank())
    require(edit.percent.matches(Regex("[0-9]{1,4}([.,][0-9]{1,8})?")))
    val from=LocalDate.parse(edit.start)
    val until=LocalDate.parse(edit.end)
    val before=projection(book)
    require(before.none {it.actual!=null && it.date>=edit.start})
    val spans=rates().sortedBy {it.start}
    val nextTerms=buildList<RateSpan> {
        for(rate in spans) {
            if(rate.end<from || rate.start>until) add(rate)
            else {
                if(rate.start<from) add(rate.copy(end=from.minusDays(1)))
                if(rate.end>until) add(rate.copy(start=until.plusDays(1)))
            }
        }
        add(RateSpan(from,until,edit.percent))
    }.sortedBy {it.start}
    val updated=copy(version=Math.incrementExact(version),comment=edit.reason.trim(),
        terms=payoutTerms(nextTerms.joinToString("\n") {dateLabel(it.start.toString())+" "+dateLabel(it.end.toString())+" "+it.percent},payoutEnds()))
    updated.validate(book)
    return RateQuote(this,updated,edit,before,updated.projection(book))
}

@Composable
internal fun RateChange(c:Contract,book:Ledger,unit:String,busy:Boolean,save:(RateQuote)->Unit) {
    var open by remember(c) {mutableStateOf(false)}
    OutlinedButton({ open=!open },enabled=!busy) {Text(if(open) "Скрыть изменение ставки" else "Изменить ставку на период")}
    if(!open) return
    var first by remember(c) {mutableStateOf(dateLabel(LocalDate.now().toString().coerceIn(c.start,c.end)))}
    var last by remember(c) {mutableStateOf(dateLabel(c.end))}
    var rate by remember(c) {mutableStateOf("")}
    var note by remember(c) {mutableStateOf("")}
    Text("Укажите обе даты включительно. До и после периода сохранятся прежние ставки.")
    Field(first,"Начало изменения") {first=it}
    Field(last,"По дату") {last=it}
    Field(rate,"Ставка за год, %") {rate=it}
    Field(note,"Основание изменения") {note=it}
    if(rate.isBlank() || note.isBlank()) return
    val change=runCatching {RateEdit(parseDate(first),parseDate(last),rate.trim(),note)}.getOrNull()
    if(change==null) {Text("Проверьте даты");return}
    key(change,c,book) {
        val quote by produceState<Result<RateQuote>?>(null) {
            value=withContext(Dispatchers.Default) {runCatching {c.quoteRate(book,change)}}
        }
        val result=quote
        val current=result?.getOrNull()
        if(result==null) LinearProgressIndicator()
        else if(current==null) Text("Проверьте ставку и даты договора. Изменять ставку можно после последнего сверенного периода.")
        else {
            for((a,b) in current.before.zip(current.after)) if(a.expected!=b.expected)
                Text(dateLabel(a.date)+" · "+display(a.expected)+" → "+display(b.expected)+" "+unit)
            if(current.before==current.after) Text("Суммы по графику не изменятся.")
            Text("Новая версия условий сохранит историю и не создаст зачисления.")
            Button({save(current)},enabled=!busy) {Text("Применить ставку")}
        }
    }
}
