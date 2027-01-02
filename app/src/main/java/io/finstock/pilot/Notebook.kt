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
// Before the first date, keep the existing boundary for old stock lists.
private val uncertainDate=Regex("""(?:\d{1,2}[.]\d{1,2}[.]\d{0,3}|\d{1,2}[-/]\d{1,2}(?:[-/]\d{2,4})?|\d{4}[-/]\d{1,2}[-/]\d{1,2})""")
// Only plain D.M and D.M.YYYY are authoritative. A calendar-like
// heading can stop inheritance, but can never supply a date on its own.
// Match the entire line so decimals with material units stay quantities.
private val headingSpaces=Regex("""[\s\u00A0\u202F]+""")
private val calendarHeading=Regex(
    """(?iu)(?:дата *:? *)?(?:\d{1,2} *[./-] *\d{1,2}(?: *[./-] *\d{0,4}| +\d{4})?""" +
    """|\d{4} *[./-] *\d{1,2} *[./-] *\d{1,2})(?: *г\.?)?""" +
    """(?: *[:;]| +\d{1,2}:\d{2}(?::\d{2})?| *[-–—]? *\(?смена *№? *\d+\)?)?"""
)
internal fun notebookDateBoundary(text:String)=
    dateMark.matches(text) || calendarHeading.matches(headingSpaces.replace(text," ").trim())
const val PRESENT="Остатки"
const val ARCHIVE="История выпуска"
internal const val MASS_ARCHIVE="Расход без данных о выпуске"
const val REVIEW="На сверку"
const val GUIDE="Справочно"

const val LENGTH_GUIDE="Справочник метража"
const val SHOP_SETTINGS="Настройки производства"
const val CUSTOMER_TEXT="Черновики сообщений"

private val guideGauge=Regex("""(?iu)^\d+\s*мк(?:м)?:?$""")
private val guideEntry=Regex("""(?iu)м\s*[/\.]\s*кг|намотка""")
private val settingsLine=Regex("""(?iu)отрез|припой|скорость|°""")
private val messageStart=Regex("""(?iu)^(?:добрый день|здравствуйте|доброе утро|добрый вечер)(?:[\s!,.]|$)""")
private val quoteLine=Regex("""(?iu)^\d+\s*[*хx×]\s*\d+\s*=""")
private val guidePrice=Regex("""(?iu)^если\s+\d+(?:[,.]\d+)?\s*(?:р\.?|₽)/кг""")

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
    // A separator before the first weight can be an omitted leading zero.
    // Never turn ".5 kg" into five kilograms by discarding the dot.
    require(body.take(m.range.first).none {it=='.' || it==','})
    val kg=number(m.groupValues[1],4)
    val products=made.findAll(body).toList()
    require(kg.signum()>0 && products.isNotEmpty() && m.range.first<products.first().range.first)
    require(separators.replace(mass.replace(made.replace(body,""),""),"").isEmpty())
    // A decimal mark immediately before a count in parentheses (or after
    // a semicolon) cannot be dropped. Preserve commas between full terms.
    var end=m.range.last+1
    val sizes=products.map {part->
        val gap=body.substring(end,part.range.first).trim()
        require(gap=="," || (!gap.endsWith('.') && !gap.endsWith(',')))
        end=part.range.last+1
        val count=part.groupValues[1].toInt()
        val cm=number(part.groupValues[2])
        require(count>0 && cm.signum()>0)
        PastSize(count,cm)
    }
    return PastRun(kg,sizes)
}

internal data class MaterialSize(val width:String,val gauge:String)
internal fun materialSize(value:String):MaterialSize? {
    val spec=dimensions.matchEntire(value.trim()) ?: return null
    return runCatching {
        fun positive(index:Int)=number(spec.groupValues[index]).also {require(it.signum()>0)}.label()
        MaterialSize(positive(1),positive(2))
    }.getOrNull()
}

internal fun recordedRun(row:SourceRow):PastRun?=runCatching {
    LocalDate.parse(row.day)
    pastRun(cleanNote(row.note.substringAfter(" · Исправлено на ",row.raw)))
}.getOrNull()

// Rebuild the summary from the archived text, including explicit corrections.
// Each run contributes its mass exactly once, even when it yielded several sizes.
internal fun historyTotals(rows:List<SourceRow>):List<String> {
    val archive=rows.filter {it.type==ARCHIVE && it.source.startsWith("note-")}
    if(archive.isEmpty()) return emptyList()
    val months=archive.groupBy {it.day.take(7)}.toSortedMap()
    return months.map { (month,entries)->
        val runs=entries.mapNotNull(::recordedRun)
        val kg=runs.fold(java.math.BigDecimal.ZERO) {sum,x->sum+x.kg}
        val m=runs.fold(java.math.BigDecimal.ZERO) {sum,x->sum+x.metres}
        val lost=entries.size-runs.size
        month+" · записей "+runs.size+" · "+kg.label()+" кг · "+runs.sumOf {it.pieces}+
            " шт · "+m.label()+" м без припусков"+if(lost==0) "" else " · не разобрано "+lost
    }
}

// Only accept a single labelled weight or a plus-separated list with a
// unit on every weight. Neither a remainder nor a piece count is a weight.
internal fun archiveWeights(text:String):List<java.math.BigDecimal> {
    val value=cleanNote(text)
    val size=dimensions.find(value)
    return runCatching {
        if(size!=null) {
            require(size.range.first==0)
            require(number(size.groupValues[1]).signum()>0 && number(size.groupValues[2]).signum()>0)
        }
        val body=dimensions.replaceFirst(value,"").trim()
        body.split('+').map {part->
            val m=requireNotNull(mass.matchEntire(part.trim()))
            number(m.groupValues[1],4).also {require(it.signum()>0)}
        }
    }.getOrDefault(emptyList())
}

// Allow a proposed edit only for a dated list with an explicit kilogram
// marker. The edited row must still pass the ordinary consumption review.
private const val CHECK_UNITS="Уточните единицы веса рулонов"
private val possibleWeight=Regex("""($NUM)\s*(кг)?""",RegexOption.IGNORE_CASE)
private fun missingUnits(value:String):UsageChoice? {
    if('+' !in value) return null
    val size=dimensions.find(value)
    if(size!=null && (size.range.first!=0 || materialSize(size.value)==null)) return null
    val body=if(size==null) value else value.drop(size.range.last+1)
    val parts=body.split('+').map {possibleWeight.matchEntire(it.trim()) ?: return null}
    val labelled=parts.count {it.groupValues[2].isNotEmpty()}
    if(labelled==0 || labelled==parts.size) return null
    val prefix=if(size==null) "" else size.value+" "
    val corrected=prefix+parts.joinToString(" + ") {it.groupValues[1]+" кг"}
    if(corrected.length>4096) return null
    val weights=archiveWeights(corrected)
    if(weights.size!=parts.size) return null
    return UsageChoice("Указать кг у всех · "+weights.size+" рул. · "+weights.reduce {a,b->a+b}.label()+" кг",corrected)
}

private fun weightSummary(weights:List<java.math.BigDecimal>)=
    weights.size.toString()+" экз. · "+weights.joinToString(" + ") {it.label()}+" кг · всего "+
        weights.reduce {a,b->a+b}.label()+" кг"

internal fun archivedMassTotals(rows:List<SourceRow>):List<String> =
    rows.filter {it.type==MASS_ARCHIVE && it.source.startsWith("note-")}.groupBy {it.day.take(7)}
        .toSortedMap().map { (month,entries)->
            val batches=entries.map {row->
                archiveWeights(row.note.substringAfter(" · Исправлено на ",row.raw))
            }
            val weights=batches.flatten()
            val unreadable=batches.count {it.isEmpty()}
            val total=weights.fold(java.math.BigDecimal.ZERO) {a,b->a+b}
            month+" · "+weights.size+" экз. · "+total.label()+" кг · выпуск неизвестен"+
                if(unreadable==0) "" else " · не разобрано "+unreadable
        }

private fun outputHistory(line:Int,source:String,t:String,day:String,product:String):NoteRow {
    val body=dimensions.replaceFirst(t,"").trim()
    if(body.isBlank()) return NoteRow(line,source,GUIDE,day,product,issue="Параметры выпуска")
    val parts=made.findAll(body).toList()
    val masses=mass.findAll(body).toList()
    val tail=scrap.containsMatchIn(body)
    val leftover=separators.replace(scrap.replace(mass.replace(made.replace(body,""),""),""),"")
    val weights=archiveWeights(t)
    if(weights.isNotEmpty() && product.isNotBlank() && day.isNotBlank()) {
        val message=if(weights.size==1) "Не указан фактический выпуск" else "Отдельные рулоны"
        return NoteRow(line,source,REVIEW,day,product,issue=message+" · "+product+" · "+
            weightSummary(weights)+" · уточните расход, без движений")
    }
    val why=when {
        day.isBlank()->"Нужна дата выпуска"
        product.isBlank()->"Нет подтверждённых размеров материала"
        tail->"Сверьте расход и остаток отдельно"
        missingUnits(t)!=null->CHECK_UNITS+" · "+product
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

// The stock label can name several properties at once. Match whole words
// before interpreting prefixes, so "рукав" cannot match inside "полурукав".
internal data class FilmLabel(val fields:Map<String,String>,val issue:String="")
private val labelWords=Regex("""\p{L}+""")
private val whiteFilm=Regex("бел(ый|ая|ое|ые|ого|ой|ых)?")
private val greenFilm=Regex("зелен(ый|ая|ое|ые|ого|ой|ых)?")
private val compoundLabel=Regex("""(?<!\p{L})(полу|не)[\s-]+(?=прозрач|рукав)""")
internal fun filmLabel(name:String):FilmLabel {
    val fields=mutableMapOf<String,String>()
    val label=compoundLabel.replace(name.lowercase().replace('ё','е')) {it.groupValues[1]}
    for(token in labelWords.findAll(label)) {
        val word=token.value
        val (key,value)=when {
            word.startsWith("полупрозрач")->"clarity" to "Полупрозрачная"
            word.startsWith("непрозрач")->"clarity" to "Непрозрачная"
            word.startsWith("прозрач")->"clarity" to "Прозрачная"
            whiteFilm.matches(word)->"colour" to "Белая"
            greenFilm.matches(word)->"colour" to "Зелёная"
            word.startsWith("первич")->"grade" to "Первичное"
            word.startsWith("вторич")->"grade" to "Вторичное"
            word=="полурукав"->"shape" to "Полурукав"
            word=="рукав"->"shape" to "Рукав"
            word=="полотно"->"shape" to "Полотно"
            else->continue
        }
        val old=fields.put(key,value)
        if(old!=null && old!=value) return FilmLabel(emptyMap(),"Уточните характеристику плёнки · $old или $value")
    }
    return FilmLabel(fields)
}


private const val SPLIT_WEIGHT="Пробел внутри веса"
private const val BAD_WEIGHT="Уточните материал, веса и длины"
private val spacedKg=Regex("""(?:^|[;:])\s*(\d+)[\s\u00A0\u202F]+(\d+)\s*кг(?=\s*(?:[;:]|[.*]?$))""",RegexOption.IGNORE_CASE)
private val splitDigits=Regex("""\d[\s\u00A0\u202F]+\d""")
private val filmMaterial=Regex("""(?iu)(?<!\p{L})(?:ПВД|ПНД)(?!\p{L})""")

private data class ReadRolls(val values:List<RollInput> = emptyList(),val issue:String=BAD_WEIGHT)
private fun readRolls(rest:String):ReadRolls {
    val found=reel.findAll(rest).toList()
    // A semicolon or colon starts another roll. Commas between two
    // explicitly labelled weights, such as "2кг,3кг", are still valid.
    val ambiguous=found.indices.any {k->
        val start=if(k==0) 0 else found[k-1].range.last+1
        val gap=rest.substring(start,found[k].range.first).trim()
        val separator=gap.indexOfLast {it==';' || it==':'}
        val lead=gap.substring(separator+1).trim()
        (lead.contains('.') || lead.contains(',')) &&
            !(k>0 && gap=="," && found[k-1].value.contains("кг",true) &&
                found[k].value.contains("кг",true))
    }
    if(ambiguous) return ReadRolls(issue="Уточните вес рулона. Для доли килограмма укажите ноль перед запятой, например 0,5 кг")
    val remains=reel.replace(rest,"").trim(' ','.',';',':','*',',')
    val ok=runCatching {found.isNotEmpty() && remains.isEmpty() &&
        found.zipWithNext().all { (a,b)->rest.substring(a.range.last+1,b.range.first).any {it in ";:"} || a.value.trim().endsWith(")") || a.value.trim().endsWith("кг",true) && b.value.contains("кг",true) } && !splitDigits.containsMatchIn(rest) &&
        rest.contains("кг",true) &&
        found.all {r->runCatching {number(r.groupValues[1],4).signum()>0 && (r.groupValues[2].isBlank() || number(r.groupValues[2]).signum()>0)}.getOrDefault(false)}
    }.getOrDefault(false)
    if(!ok) return ReadRolls()
    return ReadRolls(found.map {RollInput(it.groupValues[1],it.groupValues[2])},"")
}

private fun afterPrice(line:String,price:MatchResult)=line.substring(price.range.last+1).trim().removePrefix("- ").trim()

// Offer both readings only when the *entire* list becomes valid in each case.
// A length next to a split weight could belong to either roll. Leave it for manual review.
private fun weightOptions(line:String,price:MatchResult):List<UsageChoice> {
    val rest=afterPrice(line,price)
    val match=spacedKg.findAll(rest).singleOrNull() ?: return emptyList()
    val (a,b)=match.destructured
    val range=match.groups[1]!!.range.first..match.groups[2]!!.range.last
    val prefix=line.trimEnd().dropLast(rest.length)
    return listOf("Один рулон · $a,$b кг" to "$a,$b","Два рулона · $a кг и $b кг" to "$a кг; $b").map { (title,replacement)->
        val corrected=rest.replaceRange(range,replacement)
        val rolls=readRolls(corrected).values
        if(rolls.isEmpty() || prefix.length+corrected.length>4096) return emptyList()
        val total=rolls.fold(java.math.BigDecimal.ZERO) {sum,r->sum+number(r.kg)}
        UsageChoice(title+" · по строке "+total.label()+" кг",prefix+corrected)
    }
}

internal fun rollWeightChoices(row:SourceRow,value:String):List<UsageChoice> {
    if(row.type!=REVIEW || row.day.isNotBlank() || !row.note.startsWith(SPLIT_WEIGHT)) return emptyList()
    val line=cleanNote(value)
    val size=dimensions.find(line) ?: return emptyList()
    val price=asking.find(line,size.range.last+1) ?: return emptyList()
    return weightOptions(line,price)
}

// A rate pair in front of a roll list is a note, not two inventory units.
// Never discard it during automatic parsing. Only an explicit review creates an edit.
private const val RATE_PAIR="Проверьте справочные значения перед рулонами"
private const val CHOOSE_FILM="Выберите материал для подписанной строки"
private val ratePair=Regex("""(?iu)^1\s*м\s*[-=–—]\s*($NUM)\s*г(?:\s*;\s*|\s+)1\s*кг\s*[-=–—]\s*($NUM)\s*м(?:\s*;\s*|\s+)(.+)$""")
private fun labelledRoll(prefix:String):Boolean {
    val parsed=filmLabel(prefix)
    return parsed.issue.isEmpty() && "shape" in parsed.fields &&
        labelWords.findAll(compoundLabel.replace(prefix.lowercase()) {it.groupValues[1]}).all {
            filmLabel(it.value).fields.isNotEmpty()
        }
}

internal data class RollReview(val prompt:String,val choices:List<UsageChoice>,
                               val readings:List<RollReading> = emptyList())

// The notebook's m/kg figure is already rounded by its author. Never use
// it as a substitute for a recorded length, or to infer thickness.
internal data class RollReading(val index:Int,val roll:RollInput,val perKg:java.math.BigDecimal) {
    val estimate=number(roll.kg)*perKg
    val difference=roll.metres.takeIf {it.isNotBlank()}?.let {number(it)-estimate}
    fun caption():String {
        val recorded=if(roll.metres.isBlank()) "не указан" else roll.metres+" м"
        val delta=when {
            difference==null -> "нет измерения для сравнения"
            difference.signum()==0 -> "совпадает"
            difference.signum()>0 -> "в записи больше на "+difference.label()+" м"
            else -> "в записи меньше на "+difference.abs().label()+" м"
        }
        return "Рулон "+index+" · "+roll.kg+" кг · по справочному значению "+estimate.label()+
            " м · метраж в записи "+recorded+" · "+delta
    }
}

private fun referenceReview(line:String,price:MatchResult):RollReview? {
    val pair=ratePair.matchEntire(afterPrice(line,price)) ?: return null
    val (grams,metres,tail)=pair.destructured
    if(!runCatching {number(grams).signum()>0 && number(metres).signum()>0}.getOrDefault(false)) return null
    val values=readRolls(tail).values
    if(values.isEmpty()) return null
    val corrected=line.take(price.range.last+1)+" "+tail
    if(corrected.length>4096) return null
    val total=values.sumOf {number(it.kg)}.label()
    val lengths=values.count {it.metres.isNotEmpty()}
    val prompt="Справочные значения · "+grams+" г/м и "+metres+" м/кг. "+
        "В остаток войдут только рулоны после этих значений. Метраж указан у "+lengths+" из "+values.size+
        ". Сверьте его отдельно. Справочные значения не заменяют измерения."
    val perKg=number(metres)
    val readings=values.mapIndexed {index,roll->RollReading(index+1,roll,perKg)}
    return RollReview(prompt,listOf(UsageChoice("Взять только рулоны · "+values.size+" рул. · "+total+" кг",corrected)),readings)
}

internal fun rollReview(row:SourceRow,value:String):RollReview? {
    if(row.type!=REVIEW) return null
    val line=cleanNote(value)
    if(row.day.isNotBlank()) {
        if(!row.note.startsWith(CHECK_UNITS+" · ")) return null
        val choice=missingUnits(line) ?: return null
        return RollReview("Проверьте отдельные веса · "+choice.corrected+
            ". Если все значения указаны в килограммах, дополните строку. Затем отдельно подтвердите фактический расход.",
            listOf(choice))
    }
    val size=dimensions.find(line) ?: return null
    val price=asking.find(line,size.range.last+1) ?: return null
    if(row.note.startsWith(RATE_PAIR)) return referenceReview(line,price)
    if(!row.note.startsWith(CHOOSE_FILM) || !labelledRoll(line.take(size.range.first)) || line.length>4092) return null
    val options=listOf("ПНД","ПВД").map {material->UsageChoice("Материал · "+material,material+" "+line)}
    return RollReview("Материал не указан в подписи. Выберите его по документу или исправьте строку вручную.",options)
}

// A damaged size heading ends the previous film. Lengths after the
// weight belong to the produced bags and must not clear a valid heading.
private val sizeMarker=Regex("""(?:[сc][мm]|[мm][кk])""",RegexOption.IGNORE_CASE)
private val runStart=Regex("""кг|шт|\(""",RegexOption.IGNORE_CASE)
private fun brokenSize(value:String,spec:MatchResult?):Boolean {
    val start=runStart.find(value)?.range?.first ?: value.length
    val prefix=value.take(start)
    if(spec==null) return sizeMarker.containsMatchIn(prefix)
    return spec.range.first!=0 || materialSize(spec.value)==null ||
        sizeMarker.containsMatchIn(prefix.drop(spec.range.last+1))
}

fun notebook(raw:String,year:Int?,ignored:Set<Int> = emptySet(),
             editedDates:Set<Int> = emptySet(),editedSources:Map<Int,String> = emptyMap()):List<NoteRow> {
    require(raw.length<=500000 && year?.let {it in 1900..2200}!=false)
    val result=mutableListOf<NoteRow>()
    var group=""
    var history=false
    var section=""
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
        val pos=i+1
        // Editing a heading can change its meaning entirely. Keep the
        // boundary even when the new line is blank or just a comment.
        val prior=editedSources[pos]
        val wasGroup=prior!=null && heading.containsMatchIn(prior) && prior.none(Char::isDigit)
        val wasSize=history && prior!=null &&
            (dimensions.containsMatchIn(prior) || brokenSize(prior,null))
        if(wasGroup || wasSize) {
            group=""
            product=""
            if(t.isBlank() && pos !in editedDates) {
                val message=if(history) "Уточните размеры материала" else "Уточните группу товара"
                result.add(NoteRow(pos,source,REVIEW,day,issue=message+" · исходный заголовок удалён"))
                continue
            }
        }
        if(t.isBlank() && pos !in editedDates) continue
        val date=dateMark.matchEntire(t)
        val spec=dimensions.find(t)
        if(date==null && (pos in editedDates || uncertainDate.matches(t) ||
                (history && notebookDateBoundary(t)))) {
            history=true
            day=""
            product=""
            result.add(NoteRow(pos,source,REVIEW,issue="Укажите дату выпуска в формате ДД.ММ.ГГГГ"))
            continue
        }
        if(date!=null) {
            history=true
            product=""
            // An excluded date is still a boundary, never a source of dates.
            if(pos in ignored) {
                day=""
                result.add(NoteRow(pos,source,GUIDE))
                continue
            }
            val y=date.groupValues[3].toIntOrNull() ?: year
            day=runCatching {LocalDate.of(requireNotNull(y).also {require(it in 1900..2200)},date.groupValues[2].toInt(),date.groupValues[1].toInt()).toString()}.getOrDefault("")
            result.add(NoteRow(pos,source,if(day.isEmpty()) REVIEW else GUIDE,day,issue=if(day.isEmpty()) "Проверьте год и дату" else "Дата"))
            continue
        }
        if(history) {
            if(reference.containsMatchIn(t) || (heading.containsMatchIn(t) && t.none(Char::isDigit))) {
                product=""
                result.add(NoteRow(pos,source,GUIDE,issue=if(settingsLine.containsMatchIn(t)) SHOP_SETTINGS else "Справочная запись"))
            } else {
                if(brokenSize(t,spec)) {
                    product=""
                    result.add(NoteRow(pos,source,REVIEW,day,issue="Проверьте ширину и толщину в начале строки"))
                    continue
                }
                if(spec!=null) product=if(pos in ignored) "" else spec.value
                result.add(outputHistory(pos,source,t,day,product))
            }
            continue
        }
        if(settingsLine.containsMatchIn(t)) {
            group=""
            result.add(NoteRow(pos,source,GUIDE,issue=SHOP_SETTINGS))
            continue
        }
        // A price per metre, a sales quote or a machine parameter is never a receipt.
        if(guideGauge.matches(t) || t.startsWith("✅") || guidePrice.containsMatchIn(t) ||
            (spec==null && guideEntry.containsMatchIn(t))) section=LENGTH_GUIDE
        if(messageStart.containsMatchIn(t) || quoteLine.containsMatchIn(t)) section=CUSTOMER_TEXT
        if(section.isNotBlank()) {
            group=""
            val looksLikeStock=spec!=null && mass.containsMatchIn(t) && asking.containsMatchIn(t)
            val known=when(section) {
                LENGTH_GUIDE->guideGauge.matches(t) || t.startsWith("✅") || guideEntry.containsMatchIn(t) || guidePrice.containsMatchIn(t)
                else->messageStart.containsMatchIn(t) || quoteLine.containsMatchIn(t) || t.equals("Пакеты:",true)
            }
            // Never resume automatic stock posting after a block of quotes.
            when {
                looksLikeStock || (!known && t.any(Char::isDigit)) ->
                    result.add(NoteRow(pos,source,REVIEW,issue="После справочника или сообщения · уточните назначение, без движений"))
                known -> result.add(NoteRow(pos,source,section,issue="Без движений"))
                else -> result.add(NoteRow(pos,source,GUIDE))
            }
            continue
        }
        val bag=bagNote(lines,i,group)
        if(bag!=null) {
            continuation=bag.bag?.continuation
            result.add(bag)
            continue
        }
        if(spec==null) {
            val label=heading.containsMatchIn(t) && t.none(Char::isDigit)
            if(heading.containsMatchIn(t)) group=if(label && pos !in ignored) t else ""
            result.add(NoteRow(pos,source,if(label) GUIDE else REVIEW,issue=if(label) "Группа" else "Не определены характеристики"))
            continue
        }
        val prefix=t.take(spec.range.first)
        if(prefix.any(Char::isDigit) || prefix.trimEnd().lastOrNull()?.let {it in ".,-−+"}==true) {
            result.add(NoteRow(pos,source,REVIEW,issue="Проверьте ширину и числа перед ней. Например, укажите 0,5 см или 12,5 см"))
            continue
        }
        val name=prefix.trim().ifBlank {group}
        if(name.contains("ПНД",true) && name.contains("ПВД",true)) {
            result.add(NoteRow(pos,source,REVIEW,issue="Два материала в одной позиции. Уточните ПНД или ПВД"))
            continue
        }
        val film=filmLabel(name)
        if(film.issue.isNotEmpty()) {
            result.add(NoteRow(pos,source,REVIEW,product=name,issue=film.issue))
            continue
        }
        val price=asking.find(t,spec.range.last+1)
        if(price==null || t.substring(spec.range.last+1,price.range.first).trim(' ','-').isNotEmpty()) {result.add(NoteRow(pos,source,REVIEW,issue="Нет цены или состава"));continue}
        val validSpec=runCatching {
            number(price.groupValues[1],2).signum()>0 && materialSize(spec.value)!=null
        }.getOrDefault(false)
        val valid=validSpec && filmMaterial.containsMatchIn(name)
        val rest=afterPrice(t,price)
        val rolls=if(valid) readRolls(rest) else ReadRolls()
        val issue=when {
            valid && rolls.values.isEmpty() && splitDigits.containsMatchIn(rest) &&
                weightOptions(t,price).isNotEmpty() -> SPLIT_WEIGHT+" · проверьте исходную запись"
            valid && rolls.values.isEmpty() && referenceReview(t,price)!=null -> RATE_PAIR
            validSpec && !valid && labelledRoll(prefix) &&
                !name.contains("ПНД",true) && !name.contains("ПВД",true) && t.length<=4092 &&
                readRolls(rest).values.isNotEmpty() -> CHOOSE_FILM
            else -> rolls.issue
        }
        result.add(NoteRow(pos,source,if(rolls.values.isNotEmpty()) PRESENT else REVIEW,
            product=name,width=spec.groupValues[1],gauge=spec.groupValues[2],price=price.groupValues[1],
            rolls=rolls.values,issue=issue))
    }
    require(result.isNotEmpty())
    return result
}

// Do not infer the meaning of the first mass from the size of the remainder.
// Offer only explicit, positive choices. Preserve the source in SourceRow.raw.
internal data class UsageChoice(val caption:String,val corrected:String)
private val leftoverLine=Regex("""(?iu)^((?:$NUM\s*см\s*$NUM\s*мк(?:м)?\s*)?)($NUM)\s*кг\s*(\([^()]+\))\s*(?:(?:ост\.|остаток)\s*($NUM)\s*кг|($NUM)\s*кг\s*(?:остаток|ост\.))\s*$""")

internal fun remainderChoices(row:SourceRow,value:String):List<UsageChoice> {
    if(row.type!=REVIEW || row.day.isBlank() || !row.note.startsWith("Сверьте расход и остаток отдельно")) return emptyList()
    val m=leftoverLine.matchEntire(cleanNote(value)) ?: return emptyList()
    val (prefix,first,output,before,after)=m.destructured
    return runCatching {
        val quantity=number(first,4)
        val rest=number(before.ifBlank {after},4)
        require(quantity.signum()>0 && rest.signum()>0)
        fun option(label:String,used:java.math.BigDecimal):UsageChoice {
            val corrected=prefix+used.label()+" кг "+output
            require(pastRun(corrected).kg.compareTo(used)==0)
            return UsageChoice(label+" · расход "+used.label()+" кг",corrected)
        }
        buildList {
            add(option("Сначала указан расход",quantity))
            if(quantity>rest) add(option("Сначала указан вес до работы",quantity-rest))
        }
    }.getOrDefault(emptyList())
}

internal data class NotebookDay(val line:Int,val month:Int,val day:Int) {
    fun inYear(year:Int)=LocalDate.of(year,month,day)
    val caption get()=day.toString().padStart(2,'0')+"."+month.toString().padStart(2,'0')
}

internal data class NotebookDates(val headings:List<NotebookDay>,val untilLine:Int) {
    val first get()=headings.first()
    val last get()=headings.last()
    fun corrected(year:Int,cutoff:String):Map<Int,String> {
        require(year in 1900..2200)
        val limit=LocalDate.parse(cutoff)
        return headings.associate {day->
            val date=day.inYear(year)
            require(date<=limit)
            day.line to day.caption+"."+year
        }
    }
}

// Split on backward dates, explicit years and manual choices. A split is
// only a prompt to check the source, never an inference that a year changed.
internal fun notebookDates(rows:List<SourceRow>,edits:Map<Int,String>,ignored:Set<Int>):List<NotebookDates> {
    val groups=mutableListOf<NotebookDates>()
    val days=mutableListOf<NotebookDay>()
    fun finish(until:Int) {
        if(days.isNotEmpty()) groups.add(NotebookDates(days.toList(),until))
        days.clear()
    }
    for(row in rows) {
        val original=cleanNote(row.raw)
        val current=cleanNote(edits[row.line] ?: row.raw)
        val mark=dateMark.matchEntire(current)
        if(mark==null) {
            if(notebookDateBoundary(current) || notebookDateBoundary(original)) finish(row.line)
            continue
        }
        if(row.line in edits || row.line in ignored || mark.groupValues[3].isNotEmpty() ||
            row.type !in listOf(GUIDE,REVIEW)) {
            finish(row.line)
            continue
        }
        val day=NotebookDay(row.line,mark.groupValues[2].toInt(),mark.groupValues[1].toInt())
        if(runCatching {day.inYear(2000)}.isFailure) {
            finish(row.line)
            continue
        }
        val last=days.lastOrNull()
        if(last!=null && (day.month<last.month || (day.month==last.month && day.day<last.day))) finish(row.line)
        days.add(day)
    }
    finish((rows.lastOrNull()?.line ?: 0)+1)
    return groups
}
