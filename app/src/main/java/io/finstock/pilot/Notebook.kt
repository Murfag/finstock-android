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
    val issue:String="",val bag:BagInput?=null) {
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

private val made=Regex("""(\d+)\s*шт\.?\s*($NUM)\s*см""",RegexOption.IGNORE_CASE)
private val mass=Regex("""($NUM)\s*кг""",RegexOption.IGNORE_CASE)
private val scrap=Regex("""(?iu)остаток|ост\.""")
private val reference=Regex("""(?iu)отрез|припой|скорость|намотка|м/кг|°""")
private val separators=Regex("""[+;(),.\s]""")

internal data class PastSize(val pieces:Int,val cm:java.math.BigDecimal)
internal data class PastRun(val kg:java.math.BigDecimal,val sizes:List<PastSize>) {
    val pieces=sizes.sumOf {it.pieces.toLong()}
    val metres=sizes.fold(java.math.BigDecimal.ZERO) {sum,size->sum+size.cm*size.pieces.toBigDecimal()}.movePointLeft(2)
}
private fun pastRun(value:String):PastRun {
    val body=dimensions.replaceFirst(value,"").trim()
    val m=mass.findAll(body).single()
    val kg=number(m.groupValues[1],4)
    val products=made.findAll(body).toList()
    require(kg.signum()>0 && products.isNotEmpty() && m.range.first<products.first().range.first)
    require(separators.replace(mass.replace(made.replace(body,""),""),"").isEmpty())
    val sizes=products.map {part->
        val count=part.groupValues[1].toInt()
        val cm=number(part.groupValues[2])
        require(count>0 && cm.signum()>0)
        PastSize(count,cm)
    }
    return PastRun(kg,sizes)
}

// Rebuild the summary from the archived text, including explicit corrections.
// Each run contributes its mass exactly once, even when it yielded several sizes.
internal fun historyTotals(rows:List<SourceRow>):List<String> {
    val archive=rows.filter {it.type==ARCHIVE && it.source.startsWith("note-")}
    if(archive.isEmpty()) return emptyList()
    val months=archive.groupBy {it.day.take(7)}.toSortedMap()
    return months.map { (month,entries)->
        val runs=entries.mapNotNull {row->runCatching {
            LocalDate.parse(row.day)
            pastRun(cleanNote(row.note.substringAfter(" · Исправлено на ",row.raw)))
        }.getOrNull()}
        val kg=runs.fold(java.math.BigDecimal.ZERO) {sum,x->sum+x.kg}
        val m=runs.fold(java.math.BigDecimal.ZERO) {sum,x->sum+x.metres}
        val lost=entries.size-runs.size
        month+" · записей "+runs.size+" · "+kg.label()+" кг · "+runs.sumOf {it.pieces}+
            " шт · "+m.label()+" м без припусков"+if(lost==0) "" else " · не разобрано "+lost
    }
}

private fun outputHistory(line:Int,source:String,t:String,day:String,product:String):NoteRow {
    val body=dimensions.replaceFirst(t,"").trim()
    if(body.isBlank()) return NoteRow(line,source,GUIDE,day,product,issue="Параметры выпуска")
    val parts=made.findAll(body).toList()
    val masses=mass.findAll(body).toList()
    val tail=scrap.containsMatchIn(body)
    val leftover=separators.replace(scrap.replace(mass.replace(made.replace(body,""),""),""),"")
    if(masses.size>1 && !tail && parts.isEmpty() && body.contains('+') &&
        body.split('+').all {mass.matches(it.trim())}) {
        val weights=runCatching {masses.map {number(it.groupValues[1],4).also {v->require(v.signum()>0)}}}.getOrNull()
        if(weights!=null) return NoteRow(line,source,REVIEW,day,product,issue=
            "Отдельные рулоны · "+weights.size+" экз. · "+weights.joinToString(" + ") {it.label()}+" кг · "+
            "всего "+weights.reduce {a,b->a+b}.label()+" кг. Уточните выпуск, без движений")
    }
    val why=when {
        day.isBlank()->"Нужна дата выпуска"
        product.isBlank()->"Нет подтверждённых размеров материала"
        tail->"Сверьте расход и остаток отдельно"
        masses.size!=1->"Уточните массу каждого рулона и его выход"
        parts.isEmpty()->"Не указан фактический выпуск"
        leftover.isNotEmpty()->"Проверьте знак, единицы и дополнительные данные"
        else->null
    }
    fun review(message:String)=NoteRow(line,source,REVIEW,day,product,issue=message+" · без движений")
    if(why!=null) return review(why)
    return runCatching {
        val run=pastRun(t)
        val sizes=run.sizes.joinToString(" + ") {it.pieces.toString()+" шт × "+it.cm.label()+" см"}
        val text=listOf(product,run.kg.label()+" кг",sizes,"Всего "+run.pieces+" шт",
            run.metres.label()+" м без припусков","Без движений").joinToString(" · ")
        NoteRow(line,source,ARCHIVE,day,product,issue=text)
    }.getOrElse {review("Некорректная масса, длина или количество")}
}

fun notebook(raw:String,year:Int?):List<NoteRow> {
    require(raw.length<=500000 && year?.let {it in 1900..2200}!=false)
    val result=mutableListOf<NoteRow>()
    var group=""
    var history=false
    var guide=false
    var day=""
    var product=""
    val lines=raw.lines()
    var continuation:Int?=null
    for((i,source) in lines.withIndex()) {
        require(source.length<=4096 && i<=10000)
        val t=cleanNote(source)
        if(i+1==continuation) {
            result.add(NoteRow(i+1,source,GUIDE,issue="Продолжение строки с количеством пакетов"))
            continue
        }
        if(t.isBlank()) continue
        val date=dateMark.matchEntire(t)
        val spec=dimensions.find(t)
        val pos=i+1
        if(date!=null) {
            history=true
            product=""
            val y=date.groupValues[3].toIntOrNull() ?: year
            day=runCatching {LocalDate.of(requireNotNull(y),date.groupValues[2].toInt(),date.groupValues[1].toInt()).toString()}.getOrDefault("")
            result.add(NoteRow(pos,source,if(day.isEmpty()) REVIEW else GUIDE,day,issue=if(day.isEmpty()) "Проверьте год и дату" else "Дата"))
            continue
        }
        if(history) {
            if(reference.containsMatchIn(t) || (heading.containsMatchIn(t) && t.none(Char::isDigit))) {
                product=""
                result.add(NoteRow(pos,source,GUIDE,issue="Справочная запись"))
            } else {
                if(spec!=null) product=spec.value
                result.add(outputHistory(pos,source,t,day,product))
            }
            continue
        }
        if(spec==null && t.contains("м/кг",true) || t.contains("отрез",true) || t.matches(Regex("""\d+\s*мк(?:м)?:?"""))) guide=true
        if(guide || t.startsWith("✅")) {result.add(NoteRow(pos,source,GUIDE));continue}
        val bag=bagNote(lines,i,group)
        if(bag!=null) {
            continuation=bag.bag?.continuation
            result.add(bag)
            continue
        }
        if(spec==null) {
            val label=heading.containsMatchIn(t) && t.none(Char::isDigit)
            if(label) group=t
            result.add(NoteRow(pos,source,if(label) GUIDE else REVIEW,issue=if(label) "Группа" else "Не определены характеристики"))
            continue
        }
        val name=t.take(spec.range.first).trim().ifBlank {group}
        val price=asking.find(t,spec.range.last+1)
        if(price==null || t.substring(spec.range.last+1,price.range.first).trim(' ','-').isNotEmpty()) {result.add(NoteRow(pos,source,REVIEW,issue="Нет цены или состава"));continue}
        val rest=t.substring(price.range.last+1).trim().removePrefix("- ").trim()
        val found=reel.findAll(rest).toList()
        val remains=reel.replace(rest,"").trim(' ','.',';',':','*',',')
        val ok=runCatching {number(price.groupValues[1],2).signum()>0 && number(spec.groupValues[1]).signum()>0 && number(spec.groupValues[2]).signum()>0 && found.isNotEmpty() && remains.isEmpty() &&
            found.zipWithNext().all { (a,b)->rest.substring(a.range.last+1,b.range.first).any {it in ";:"} || a.value.trim().endsWith(")") || a.value.trim().endsWith("кг",true) && b.value.contains("кг",true) } && !Regex("""\d\s+\d""").containsMatchIn(rest) &&
            (name.contains("ПНД",true) || name.contains("ПВД",true)) && rest.contains("кг",true) &&
            found.all {r->runCatching {number(r.groupValues[1],4).signum()>0 && (r.groupValues[2].isBlank() || number(r.groupValues[2]).signum()>0)}.getOrDefault(false)}
        }.getOrDefault(false)
        val values=if(ok) found.map {RollInput(it.groupValues[1],it.groupValues[2])} else emptyList()
        result.add(NoteRow(pos,source,if(ok) PRESENT else REVIEW,product=name,width=spec.groupValues[1],gauge=spec.groupValues[2],
            price=price.groupValues[1],rolls=values,issue=if(ok) "" else "Уточните материал, веса и длины"))
    }
    require(result.isNotEmpty())
    return result
}
