package io.finstock.pilot

import androidx.room.*
import java.time.LocalDate
import java.security.MessageDigest

@Entity(primaryKeys=["source","line"])
data class SourceRow(val source:String,val line:Int,val day:String,val type:String,val raw:String,val note:String="")
@Dao
interface SourceDao {
    @Query("SELECT * FROM SourceRow ORDER BY source,line") suspend fun rows():List<SourceRow>
    @Insert suspend fun store(rows:List<SourceRow>)
}
fun digestSource(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") {"%02x".format(it)}
data class RollInput(val kg:String,val metres:String)
data class NoteRow(val line:Int,val raw:String,val type:String,val day:String="",val product:String="",
    val width:String="",val gauge:String="",val price:String="",val rolls:List<RollInput> = emptyList(),
    val issue:String="") {
    fun total()=rolls.fold(java.math.BigDecimal.ZERO) {a,r->a+number(r.kg)}.label()
}
private const val NUM="[0-9]+(?:[.,][0-9]+)?"
private val dimensions=Regex("""($NUM)\s*см\s*($NUM)\s*мк(?:м)?""",RegexOption.IGNORE_CASE)
private val asking=Regex("""($NUM)\s*(?:р\.?|₽|\.(?=/кг))(?:\s*[/\.]?\s*кг)?""",RegexOption.IGNORE_CASE)
private val reel=Regex("""($NUM)\s*(?:кг)?\s*(?:\(\s*($NUM)\s*м\s*\))?""",RegexOption.IGNORE_CASE)
private val heading=Regex("""(?iu)(?:пнд|пвд|рукав|полурукав|полотно|пакет)""")
private val dateMark=Regex("""([0-9]{1,2})[.]([0-9]{1,2})(?:[.]([0-9]{4}))?""")
const val PRESENT="Остатки"
const val ARCHIVE="История выпуска"
const val REVIEW="На сверку"
const val GUIDE="Справочно"

fun notebook(raw:String,year:Int?):List<NoteRow> {
    require(raw.length<=500000 && year?.let {it in 1900..2200}!=false)
    val result=mutableListOf<NoteRow>()
    var group=""
    var history=false
    var guide=false
    var day=""
    var product=""
    for((i,source) in raw.lineSequence().withIndex()) {
        require(source.length<=4096 && i<=10000)
        val t=source.replace("&#x20;"," ").replace("\\","").replace(Regex("""^\s*\[[ xXхХ]?\]\s*"""),"").trim().replace('c','с')
        if(t.isBlank()) continue
        val date=dateMark.matchEntire(t)
        val spec=dimensions.find(t)
        val pos=i+1
        if(date!=null) {
            history=true
            val y=date.groupValues[3].toIntOrNull() ?: year
            day=runCatching {LocalDate.of(requireNotNull(y),date.groupValues[2].toInt(),date.groupValues[1].toInt()).toString()}.getOrDefault("")
            result.add(NoteRow(pos,source,if(day.isEmpty()) REVIEW else GUIDE,day,issue=if(day.isEmpty()) "Проверьте год и дату" else "Дата"))
            continue
        }
        if(history) {
            if(spec!=null) product=spec.value
            val odd=day.isBlank() || t.contains("остат",true) || t.contains("ост.",true) || t.contains(Regex("""[-−]\s*\d+\s*шт"""))
            result.add(NoteRow(pos,source,if(odd) REVIEW else ARCHIVE,day,product,issue=if(odd) "Дата, расход или остаток требуют сверки" else "Без движений"))
            continue
        }
        if(t.contains("м/кг",true) || t.contains("отрез",true) || t.matches(Regex("""\d+\s*мк(?:м)?:?"""))) guide=true
        if(guide || t.startsWith("✅")) {result.add(NoteRow(pos,source,GUIDE));continue}
        if(spec==null) {
            val label=heading.containsMatchIn(t) && t.none(Char::isDigit)
            if(label) group=t
            result.add(NoteRow(pos,source,if(label) GUIDE else REVIEW,issue=if(label) "Группа" else "Не определены характеристики"))
            continue
        }
        val name=t.take(spec.range.first).trim().ifBlank {group}
        val price=asking.find(t,spec.range.last+1)
        if(price==null) {result.add(NoteRow(pos,source,REVIEW,issue="Нет цены или состава"));continue}
        val rest=t.substring(price.range.last+1).trim().trimStart(' ','-')
        val found=reel.findAll(rest).toList()
        val remains=reel.replace(rest,"").trim(' ','.',';',':','*',',')
        val ok=number(spec.groupValues[1]).signum()>0 && number(spec.groupValues[2]).signum()>0 && found.isNotEmpty() && remains.isEmpty() && !Regex("""\d\s+\d""").containsMatchIn(rest) &&
            (name.contains("ПНД",true) || name.contains("ПВД",true)) && rest.contains("кг",true) &&
            found.all {r->runCatching {number(r.groupValues[1],4).signum()>0 && (r.groupValues[2].isBlank() || number(r.groupValues[2]).signum()>0)}.getOrDefault(false)}
        val values=if(ok) found.map {RollInput(it.groupValues[1],it.groupValues[2])} else emptyList()
        result.add(NoteRow(pos,source,if(ok) PRESENT else REVIEW,product=name,width=spec.groupValues[1],gauge=spec.groupValues[2],
            price=price.groupValues[1],rolls=values,issue=if(ok) "" else "Уточните материал, веса и длины"))
    }
    require(result.isNotEmpty())
    return result
}
