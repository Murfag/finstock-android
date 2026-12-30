package io.finstock.pilot

data class BagInput(val length:String,val pieces:String,val material:String,val continuation:Int?=null)
private const val DECIMAL="[0-9]+(?:[.,][0-9]+)?"
private val size=Regex("""(?iu)^(?:(?:пакет(?:ы)?\s+)?(ПВД|ПНД)\s+|пакет(?:ы)?\s+)?($DECIMAL)\s*см\s*[*xх×]\s*($DECIMAL)\s*см\s*($DECIMAL)\s*мкм?\s*[-–—]?\s*([0-9]+)\s*(.*)$""")
private val tail=Regex("""(?iu)^шт\.?\s*($DECIMAL)\s*(?:р\.?|₽)(?:\s*/\s*шт\.?)?$""")
private val header=Regex("""(?iu)^пакет(?:ы)?(?:\s+(ПВД|ПНД))?\s*:?$""")
const val BAG_REVIEW="Уточните материал пакетов"

fun cleanNote(source:String)=source.replace("&#x20;"," ").replace("\\","")
    .replace(Regex("""^\s*\[[ xXхХ]?\]\s*"""),"").trim().replace('c','с')

// A film heading must never supply the material of a new bag. Only a
// dedicated bag heading or an explicit material in this record may do that.
fun bagNote(lines:List<String>,index:Int,group:String):NoteRow? {
    val source=lines[index]
    val line=cleanNote(source)
    val match=size.matchEntire(line) ?: return null
    val (own,width,length,gauge,pieces,rest)=match.destructured
    val h=header.matchEntire(group)
    val material=own.ifBlank {h?.groupValues?.get(1).orEmpty()}.uppercase()
    val next=if(rest.isEmpty()) (index+1..minOf(lines.lastIndex,index+2)).firstOrNull {
        cleanNote(lines[it]).isNotBlank()
    } else null
    val unitPrice=tail.matchEntire(next?.let {cleanNote(lines[it])} ?: rest)
    fun invalid()=NoteRow(index+1,source,REVIEW,issue="Проверьте размеры, количество и цену за штуку")
    if(unitPrice==null) return invalid()
    val price=unitPrice.groupValues[1]
    if(!runCatching {
        listOf(width,length,gauge).all {number(it).signum()>0} && number(pieces,0).signum()>0 && number(price,2).signum()>0
    }.getOrDefault(false)) return invalid()
    val data=BagInput(length,pieces,material,next?.plus(1))
    val info="$width × $length см · $gauge мкм · $pieces шт · $price ₽/шт"
    val reason=if(material.isBlank()) "$BAG_REVIEW · $info" else "$material · $info"
    return NoteRow(index+1,source,if(material.isBlank()) REVIEW else PRESENT,product="Пакет",
        width=width,gauge=gauge,price=price,issue=reason,bag=data)
}
