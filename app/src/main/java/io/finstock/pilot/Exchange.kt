package io.finstock.pilot

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.*
import java.time.LocalDate
import java.util.zip.*

const val MAX_FILE=16*1024*1024
const val MAX_CELLS=500000
private const val MAX_EXPANDED=64*1024*1024
private const val MAX_METADATA=32*1024*1024
fun InputStream.bounded(max:Int=MAX_FILE):ByteArray {
    val out=ByteArrayOutputStream()
    val b=ByteArray(8192)
    while(true) {
        val n=read(b)
        if(n<0) return out.toByteArray()
        if(n==0 || out.size()+n>max) throw ImportIssue("Превышен размер файла")
        out.write(b,0,n)
    }
}

object Exchange {
    private const val XML="<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
    private const val MAIN="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val REL="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val PACK="http://schemas.openxmlformats.org/package/2006/relationships"
    private const val FORMAT="FinStock-17.1"

    // Some editors drop inline strings of length zero on save. An absent
    // cell means SQL NULL, so reserve a visible marker in exchange rows.
    // Escape literal markers too. Report labels and headers stay unchanged.
    private fun encodeText(text:String):String =
        if(text.all {it=='∅'}) "∅"+text else text

    private fun decodeText(text:String?):String? =
        if(!text.isNullOrEmpty() && text.all {it=='∅'}) text.drop(1) else text

    private fun column(i:Int):String=if(i<26) ('A'+i).toString() else column(i/26-1)+column(i%26)
    private fun safe(s:String):String {
        require(s.length<=32767 && s.none {it<' ' && it !in "\r\n\t"})
        return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("\r","&#13;")
    }
    private val money=Regex("-?[0-9]{1,12}[.][0-9]{2}")
    private fun numeric(header:String,value:String):Boolean=when(header) {
        "Минуты" -> (value.toIntOrNull() ?: 0) in 1..1440
        // Keep quantities beyond Excel's reliable digit count as exact text.
        "Количество" -> value.toBigDecimalOrNull()?.let {it.signum()>=0 && it.precision()<=15}==true
        "Сумма, ₽","Сумма" -> money.matches(value)
        else -> false
    }

    // Convert only designated report cells. IDs, raw control notes and the
    // restorable workbook remain text, including strings that look like formulas.
    private val trialAmount=Regex("""[+-]?[0-9]{1,17}(?:[.,][0-9]{1,2})?""")
    private val rollMeasure=Regex("""[0-9]{1,15}(?:[.,][0-9]{1,12})?""")
    private val accountAmounts=setOf("Остаток в пробе","Введено","Отклонение")
    private val productionMeasures=mapOf(
        "Выпуск по месяцам" to setOf("Записей","Расход, кг","Выпуск, шт","Без припусков, м"),
        "Выпуск по строкам" to setOf("Расход, кг","Выпуск, шт","Без припусков, м").plus(filmColumns),
        "Изделия по размерам" to setOf("Длина, см","Выпуск, шт","Без припусков, м").plus(filmColumns),
        "Выпуск неизвестен" to setOf("Расход, кг").plus(filmColumns),
        FILM_USAGE to setOf("Всего, кг","С выпуском, кг","Без данных о выпуске, кг",
            "Рулонов без выпуска в записи","Выпуск, шт","Без припусков, м").plus(filmColumns)
    )
    internal fun reportNumber(table:TableData,column:Int,value:String):String? {
        val header=table.columns[column]
        if(numeric(header,value)) return value
        if(table.name==CARD_DAYS && header=="С начала выписки" && money.matches(value)) return value
        val bankMoney=when(table.name) {
            INTEREST_SHEET -> column==2 || column in 7..8 || column==10
            BANK_SCHEDULE -> column==2 || column in 6..10 || column==12
            BANK_PAYMENTS, BANK_UNLINKED, CARD_UNLINKED -> column==2 || column==6
            else -> false
        }
        if(bankMoney && money.matches(value)) return value
        val measure=table.name==STOCK_PIECES && (column in 5..7 || column==10) ||
            productionMeasures[table.name]?.contains(header)==true ||
            table.name=="Рулоны" && (header=="Вес, кг" || header=="Длина, м")
        val amount=(table.name=="Наличие" || table.name=="Совпадения в блокноте") && header=="Цена продажи, ₽" ||
            table.name=="Счета" && header in accountAmounts ||
            table.name=="Займы" && (header=="Остаток в пробе, ₽" || header=="Введено, ₽")
        if(!measure && !amount) return null
        val token=value.trim().replace('−','-')
        if(!(if(measure) rollMeasure else trialAmount).matches(token)) return null
        val number=token.replace(',','.').toBigDecimal()
        return number.takeIf { it.precision()<=15 }?.toPlainString()
    }

    fun write(data:Snapshot,report:Boolean=false):ByteArray {
        val summary=TableData("Описание",listOf(if(report) "Отчёт" else FORMAT,data.day,"Строк"),
            data.sheets.mapIndexed {i,t->listOf((i+2).toString(),t.name,t.rows.size.toString())})
        val tables=listOf(summary)+data.sheets
        val out=ByteArrayOutputStream()
        var expanded=0
        ZipOutputStream(out).use {zip->
            fun add(path:String,xml:String) {
                val bytes=(XML+xml).toByteArray()
                expanded+=bytes.size
                require(expanded<=MAX_EXPANDED)
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
                require(out.size()<MAX_FILE)
            }
            val ids=1..tables.size
            val styleType=if(report) """<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""" else ""
            val styleRel=if(report) """<Relationship Id="rStyle" Type="$REL/styles" Target="styles.xml"/>""" else ""
            if(report) add("xl/styles.xml",reportStyles(MAIN))
            add("[Content_Types].xml","""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>"""+
                ids.joinToString("") {"""<Override PartName="/xl/worksheets/sheet$it.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"""}+styleType+"</Types>")
            add("_rels/.rels","""<Relationships xmlns="$PACK"><Relationship Id="rId1" Type="$REL/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            add("xl/workbook.xml","""<workbook xmlns="$MAIN" xmlns:r="$REL"><sheets>"""+
                ids.joinToString("") {"""<sheet name="${safe(tables[it-1].name)}" sheetId="$it" r:id="rId$it"/>"""}+"</sheets></workbook>")
            add("xl/_rels/workbook.xml.rels","""<Relationships xmlns="$PACK">"""+
                ids.joinToString("") {"""<Relationship Id="rId$it" Type="$REL/worksheet" Target="worksheets/sheet$it.xml"/>"""}+styleRel+"</Relationships>")
            tables.forEachIndexed {i,t->
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet"+(i+1)+".xml"))
                val buffer=StringBuilder(32768)
                fun flushChunk() {
                    val bytes=buffer.toString().toByteArray()
                    expanded=Math.addExact(expanded,bytes.size)
                    if(expanded>MAX_EXPANDED) throw ImportIssue("Слишком большой объём данных для одной книги")
                    zip.write(bytes)
                    buffer.setLength(0)
                }
                with(buffer) {
                    append(XML)
                    if(report) append(reportStart(MAIN,t.columns.size))
                    else append("""<worksheet xmlns="$MAIN"><cols><col min="1" max="${t.columns.size}" width="22" customWidth="1"/></cols><sheetData>""")
                    fun row(n:Int,line:List<String?>) {
                        val height=if(report && n==1) " ht=\"26\" customHeight=\"1\"" else ""
                        append("""<row r="$n"$height>""")
                        for((j,value) in line.withIndex()) {
                            val ref=column(j)+n
                            val textStyle=when {
                                !report -> ""
                                n==1 -> " s=\"1\""
                                (j==1 || j>=3) -> " s=\"2\""
                                else -> ""
                            }
                            val number=if(report && i>0 && n>1 && value!=null) reportNumber(t,j,value) else null
                            if(value==null) append("""<c r="$ref"/>""")
                            else if(number!=null) {
                                val style=if(t.columns[j]=="Минуты" || t.columns[j]=="Количество" || t.name=="Рулоны" || t.name==STOCK_PIECES || t.name in productionMeasures) "" else " s=\"3\""
                                append("""<c r="$ref"$style t="n"><v>$number</v></c>""")
                            }
                            else append("""<c r="$ref"$textStyle t="inlineStr"><is><t xml:space="preserve">${safe(if(!report && i>0 && n>1) encodeText(value) else value)}</t></is></c>""")
                        }
                        append("</row>")
                        if(length>=32768) flushChunk()
                    }
                    row(1,t.columns)
                    t.rows.forEachIndexed {j,line->row(j+2,line)}
                    append("</sheetData>")
                    if(report && i>0 && t.name!="Итоги" && t.rows.isNotEmpty())
                        append("""<autoFilter ref="A1:${column(t.columns.lastIndex)}${t.rows.size+1}"/>""")
                    append("</worksheet>")
                }
                flushChunk()
                zip.closeEntry()
                require(out.size()<MAX_FILE)
            }
        }
        return out.toByteArray().also {require(it.size<=MAX_FILE-64)}
    }

    private fun parser(bytes:ByteArray):XmlPullParser {
        val text=bytes.decodeToString(throwOnInvalidSequence=true)
        require(!text.contains("<!"))
        return Xml.newPullParser().apply {setInput(StringReader(text))}
    }

    private fun sharedStrings(bytes:ByteArray):List<String> {
        val p=parser(bytes)
        val strings=mutableListOf<String>()
        var inside=false
        var value:String?=null
        while(p.next()!=XmlPullParser.END_DOCUMENT) {
            if(p.eventType==XmlPullParser.START_TAG) when(p.name) {
                "sst"->require(p.depth==1)
                "si"->{require(!inside && strings.size<MAX_CELLS);inside=true;value=null}
                "t"->{require(inside && value==null);value=p.nextText();require(value.length<=32767)}
                else->throw ImportIssue("Таблица строк · неподдерживаемое форматирование")
            } else if(p.eventType==XmlPullParser.END_TAG && p.name=="si") {
                strings.add(requireNotNull(value))
                inside=false
            }
        }
        return strings
    }

    private fun validateWorkbook(files:Map<String,ByteArray>,expected:List<String>) {
        val links=mutableMapOf<String,String>()
        for(path in listOf("_rels/.rels","xl/_rels/workbook.xml.rels")) {
            val p=parser(files.getValue(path))
            while(p.next()!=XmlPullParser.END_DOCUMENT) if(p.eventType==XmlPullParser.START_TAG && p.name=="Relationship") {
                val target=requireNotNull(p.getAttributeValue(null,"Target"))
                if(p.getAttributeValue(null,"TargetMode")=="External" || ':' in target || ".." in target)
                    throw ImportIssue("Внешние ссылки запрещены")
                if(path.startsWith("xl/") && p.getAttributeValue(null,"Type")==REL+"/worksheet") {
                    val id=requireNotNull(p.getAttributeValue(null,"Id"))
                    require(links.put(id,target.removePrefix("/xl/"))==null)
                }
            }
        }
        require(links.size==expected.size)
        val p=parser(files.getValue("xl/workbook.xml"))
        var i=0
        while(p.next()!=XmlPullParser.END_DOCUMENT) if(p.eventType==XmlPullParser.START_TAG && p.name=="sheet") {
            val id=requireNotNull(p.getAttributeValue(REL,"id"))
            if(p.getAttributeValue(null,"name")!=expected.getOrNull(i) || links.remove(id)!="worksheets/sheet${i+1}.xml")
                throw ImportIssue("Нарушена последовательность листов · "+(i+1))
            i++
        }
        require(i==expected.size && links.isEmpty())
    }

    // Reports can lose trailing empty strings on save. Unlike SQL backups they
    // have no distinct null/empty meaning. Numeric cells must remain numeric.
    private fun checkReportRow(table:TableData,row:Int,line:List<String?>,numbers:BooleanArray) {
        val expected=if(row==0) table.columns else table.rows.getOrNull(row-1)
        if(expected==null || line.size!=expected.size)
            throw ImportIssue(table.name+" · строка "+(row+1)+" · неверный размер")
        for((j,v) in expected.withIndex()) {
            val text=v.orEmpty()
            val actual=line[j].orEmpty()
            val number=if(row>0) reportNumber(table,j,text) else null
            val isNumber=number!=null
            val reason=when {
                isNumber!=numbers[j] -> if(isNumber) "ожидается число" else "ожидается текст"
                number!=null -> if(number.toBigDecimal().compareTo(actual.toBigDecimal())==0) continue else "другое число"
                text==actual -> continue
                row==0 -> "другой заголовок"
                table.name=="Итоги" && table.columns.size==2 -> "сверьте параметры пробы и контрольные значения"
                table.name=="Итоги" && row==1 -> "сверьте период, оценку, фильтры, группировку и сортировку"
                else -> "другое значение"
            }
            throw ImportIssue(table.name+" · "+column(j)+(row+1)+" · "+reason+". Журнал не изменён.")
        }
    }

    private val plainCell=Regex("""-?[0-9]{1,15}(?:[.][0-9]{1,12})?""")
    private val scientificCell=Regex("""-?[0-9]{1,15}(?:[.][0-9]{1,15})?[Ee][+-]?[0-9]{1,3}""")

    // Editors can re-serialize small report numbers using exponents.
    // Check bounds before expansion and compare without a floating conversion.
    internal fun cellNumber(raw:String,report:Boolean,loc:String):String {
        if(plainCell.matches(raw)) return raw
        if(report && scientificCell.matches(raw)) {
            val n=raw.toBigDecimal().stripTrailingZeros()
            if(n.precision()<=15 && n.scale()<=12 && n.precision()-n.scale()<=15) return n.toPlainString()
        }
        throw ImportIssue(loc+" · запишите точное значение текстом")
    }

    private fun rows(parser:XmlPullParser,sheet:String,limit:Int,shared:List<String>,report:TableData?=null):List<List<String?>> {
        val result=mutableListOf<List<String?>>()
        var cells=0
        var line=mutableListOf<String?>()
        var value:String?=null
        var cellType=""
        var inCell=false
        var inRow=false
        var width=0
        var usedChars=0
        val numbers=BooleanArray(80)
        while(parser.next()!=XmlPullParser.END_DOCUMENT) {
            val loc=sheet+" · "+column(line.size)+(result.size+1)
            if(parser.eventType==XmlPullParser.START_TAG) when(parser.name) {
                "worksheet","cols","col","sheetData","is","sheetPr","outlinePr","pageSetUpPr","dimension",
                "sheetViews","sheetView","selection","sheetFormatPr","pageMargins","pane","printOptions","pageSetup"->Unit
                "autoFilter"->require(report!=null && !inRow && parser.depth==2)
                // Calc adds these printing elements even for a blank header.
                "headerFooter"->require(parser.depth==2 && !inRow)
                "oddHeader","oddFooter"->require(parser.depth==3 && !inRow && parser.nextText().isBlank())
                "row"->{
                    require(!inRow && parser.getAttributeValue(null,"r")== (result.size+1).toString())
                    numbers.fill(false)
                    line=mutableListOf();inRow=true
                }
                "c"->{
                    require(inRow && !inCell)
                    val ref=parser.getAttributeValue(null,"r").orEmpty()
                    // Editors may omit blank cells. Preserve their positions, including trailing nulls.
                    while(line.size<width && ref!=column(line.size)+(result.size+1)) line.add(null)
                    if(ref!=column(line.size)+(result.size+1) || line.size>=80 || width>0 && line.size>=width)
                        throw ImportIssue(loc+" · проверьте адрес ячейки")
                    value=null
                    cellType=parser.getAttributeValue(null,"t") ?: "n"
                    if(cellType !in listOf("n","inlineStr","s")) throw ImportIssue(loc+" · тип ячейки не поддерживается")
                    inCell=true
                }
                "t"->{require(inCell && cellType=="inlineStr" && value==null);value=parser.nextText()}
                "v"->{
                    require(inCell && value==null)
                    val raw=parser.nextText()
                    value=when(cellType) {
                        "s"->shared.getOrNull(raw.toIntOrNull() ?: -1) ?: throw ImportIssue(loc+" · нет строки")
                        "n"->cellNumber(raw,report!=null,loc)
                        else->throw ImportIssue(loc+" · тип ячейки")
                    }
                }
                "f"->throw ImportIssue(loc+" · формулы запрещены")
                else->throw ImportIssue(loc+" · элемент вне формата обмена")
            } else if(parser.eventType==XmlPullParser.END_TAG) when(parser.name) {
                "c"->{
                    require(inCell && (value?.length ?: 0)<=32767)
                    if(cellType=="s") require(value!=null)
                    usedChars+=value?.length ?: 0
                    require(usedChars<=32*1024*1024)
                    numbers[line.size]=cellType=="n" && value!=null
                    line.add(if(cellType=="inlineStr") value.orEmpty() else value)
                    inCell=false
                }
                "row"->{
                    require(inRow && !inCell && line.isNotEmpty())
                    if(result.isEmpty()) width=line.size
                    cells+=width
                    require(cells<=limit)
                    while(line.size<width) line.add(null)
                    if(report!=null) checkReportRow(report,result.size,line,numbers)
                    result.add(line)
                    inRow=false
                }
            }
        }
        return result
    }
    // Read one worksheet at a time without retaining its uncompressed XML.
    // Reject declarations even when the marker straddles two input chunks.
    internal fun sheetParser(input:InputStream):XmlPullParser {
        val decoded=InputStreamReader(input,Charsets.UTF_8.newDecoder())
        val checked=object:Reader() {
            private var pending=false
            override fun close()=Unit
            override fun read(dst:CharArray,offset:Int,length:Int):Int {
                val n=decoded.read(dst,offset,length)
                for(i in 0 until n) {
                    val c=dst[offset+i]
                    if(pending && c=='!') throw ImportIssue("Недопустимая декларация в листе")
                    pending=c=='<'
                }
                return n
            }
        }
        return Xml.newPullParser().apply {setInput(checked)}
    }

    fun read(bytes:ByteArray):Snapshot=readBook(bytes,null)

    // Checking a statement never produces an importable snapshot for the UI.
    internal fun checkReport(bytes:ByteArray,expected:Snapshot):String {
        val original=readBook(bytes,expected)
        return "Отчёт совпадает с журналом · файл от "+original.day+" · листов "+expected.sheets.size+
            " · строк "+expected.size()+". "+expected.sheets.firstOrNull {it.name=="Итоги"}?.rows?.firstOrNull()?.getOrNull(1).orEmpty()
    }

    // ZipInputStream alone can finish successfully after the last XML
    // stream even if the download lost the directory Excel uses to open it.
    // Match the single-volume ZIP32 directory against the bounded streaming
    // pass, without writing a plaintext workbook to another file.
    private data class Part(val method:Int,val crc:Long,val packed:Long,val size:Long)
    private fun directory(bytes:ByteArray):MutableMap<String,Part> {
        val buffer=java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun short(p:Int)=buffer.getShort(p).toInt() and 65535
        fun word(p:Int)=buffer.getInt(p).toLong() and 0xffffffffL
        fun valid(ok:Boolean) {
            if(!ok) throw ImportIssue("Нарушен каталог XLSX. Скачайте файл полностью или выгрузите его заново.")
        }
        val end=(bytes.size-22 downTo maxOf(0,bytes.size-22-65535)).firstOrNull {p->
            buffer.getInt(p)==0x06054b50 && p+22+short(p+20)==bytes.size &&
                word(p+16)+word(p+12)==p.toLong()
        } ?: throw ImportIssue("Не найден конец книги XLSX. Проверьте, что файл скачан полностью.")
        val count=short(end+10)
        valid(word(end+4)==0L && count in 1..100 && short(end+8)==count)
        val start=word(end+16).toInt()
        var p=start
        val parts=mutableMapOf<String,Part>()
        repeat(count) {
            valid(p+46<=end && buffer.getInt(p)==0x02014b50)
            val length=short(p+28)
            val next=p+46+length+short(p+30)+short(p+32)
            valid(next<=end && length in 1..128 && short(p+34)==0)
            val name=bytes.decodeToString(p+46,p+46+length)
            val part=Part(short(p+10),word(p+16),word(p+20),word(p+24))
            val offset=word(p+42)
            valid(offset+30<=start && parts.put(name,part)==null)
            val local=offset.toInt()
            valid(buffer.getInt(local)==0x04034b50 && short(local+8)==part.method &&
                short(local+26)==length && local+30+length+short(local+28)+part.packed<=start &&
                bytes.decodeToString(local+30,local+30+length)==name)
            p=next
        }
        valid(p==end)
        return parts
    }

    private fun readBook(bytes:ByteArray,expected:Snapshot?):Snapshot {
        require(bytes.size<=MAX_FILE)
        val files=mutableMapOf<String,ByteArray>()
        val parts=directory(bytes)
        val sheets=mutableSetOf<String>()
        val sheetName=Regex("xl/worksheets/sheet[1-9][0-9]?[.]xml")
        val scratch=ByteArray(32768)
        var remaining=MAX_EXPANDED
        var metadata=MAX_METADATA
        // Check the entire archive's bounds before mapping rows. Editors can
        // place shared strings, relationships and the description after data.
        ZipInputStream(bytes.inputStream()).use {zip->
            while(true) {
                val entry=zip.nextEntry ?: break
                val path=entry.name
                val sheet=sheetName.matches(path)
                require(sheet || path in listOf(
                    "docProps/app.xml","docProps/core.xml","docProps/custom.xml","xl/styles.xml","xl/theme/theme1.xml","xl/sharedStrings.xml",
                    "[Content_Types].xml","_rels/.rels","xl/workbook.xml","xl/_rels/workbook.xml.rels"))
                if(sheet && path!="xl/worksheets/sheet1.xml") {
                    sheets.add(path)
                    while(true) {
                        val n=zip.read(scratch)
                        if(n<0) break
                        remaining-=n
                        require(n>0 && remaining>=0)
                    }
                } else {
                    val content=zip.bounded(minOf(remaining,metadata))
                    metadata-=content.size
                    remaining-=content.size
                    files[path]=content
                }
                if(parts.remove(path)!=Part(entry.method,entry.crc,entry.compressedSize,entry.size))
                    throw ImportIssue("Данные XLSX расходятся с каталогом. Выгрузите файл заново.")
            }
        }
        if(parts.isNotEmpty()) throw ImportIssue("Отсутствует часть книги XLSX. Повторите загрузку.")
        val description=files.remove("xl/worksheets/sheet1.xml") ?: throw ImportIssue("Нет описания")
        val strings=files.remove("xl/sharedStrings.xml")?.let(::sharedStrings).orEmpty()
        for(name in listOf("docProps/app.xml","docProps/core.xml","docProps/custom.xml","xl/styles.xml","xl/theme/theme1.xml")) files.remove(name)
        val info=rows(parser(description),"Описание",1024,strings)
        val legacy=info.firstOrNull()?.firstOrNull()=="FinStock-12.1"
        val previous=info.firstOrNull()?.firstOrNull()=="FinStock-13.1"
        val fourteen=info.firstOrNull()?.firstOrNull()=="FinStock-14.1"
        val fifteen=info.firstOrNull()?.firstOrNull()=="FinStock-15.1"
        val current=info.firstOrNull()?.firstOrNull()==FORMAT
        val encoded=current || info.firstOrNull()?.firstOrNull()=="FinStock-16.2"
        if(expected!=null) {
            val trial=expected.sheets.firstOrNull()?.columns==listOf("Показатель","Значение")
            if(info.firstOrNull()?.firstOrNull()!="Отчёт") throw ImportIssue("Для сверки нужен отчёт Excel. Полную книгу проверяйте отдельно.")
            if(info.first().size!=3 || info.first()[2]!="Строк" || info.size!=expected.sheets.size+1)
                throw ImportIssue(if(trial) "Проверьте состав пробной ведомости и источник данных" else "Проверьте состав отчёта и выбранного клиента")
            expected.sheets.forEachIndexed {i,t->
                val line=info[i+1]
                if(line.size!=3 || line[1]!=t.name) throw ImportIssue("Лист "+(i+2)+" · ожидается "+t.name)
                if(line[2]!=t.rows.size.toString()) throw ImportIssue(if(trial) t.name+" · в пробе строк "+t.rows.size+". Сверьте источник и дату среза."
                    else t.name+" · в журнале строк "+t.rows.size+". Сверьте период и клиента.")
            }
        } else if(!legacy && !previous && !fourteen && !fifteen && !encoded && info.firstOrNull()?.firstOrNull()!="FinStock-16.1")
            throw ImportIssue("Нужна полная книга FinStock "+FORMAT)
        validateWorkbook(files,listOf("Описание")+info.drop(1).map {requireNotNull(it[1])})
        val day=LocalDate.parse(info.first()[1]).toString()
        var left=MAX_CELLS+4096
        val index=info.drop(1).mapIndexed {i,line->
            require(line.size==3 && line[0]==(i+2).toString())
            "xl/worksheets/sheet"+(i+2)+".xml" to line
        }.toMap()
        require(files.size==4 && sheets==index.keys)
        val loaded=mutableMapOf<String,TableData>()
        ZipInputStream(bytes.inputStream()).use {zip->
            while(true) {
                val path=zip.nextEntry?.name ?: break
                val line=index[path] ?: continue
                val name=requireNotNull(line[1])
                val table=expected?.sheets?.get(requireNotNull(line[0]).toInt()-2)
                val entries=rows(sheetParser(zip),name,left,strings,table)
                if(entries.isEmpty() || entries.size-1!=line[2]?.toIntOrNull()) throw ImportIssue(name+" · неверное число строк")
                left-=entries.sumOf {it.size}
                if(table!=null) continue
                val body=entries.drop(1)
                loaded[path]=TableData(name,entries.first().map {requireNotNull(it)},
                    if(encoded) body.map {row->row.map(::decodeText)} else body)
            }
        }
        if(expected!=null) return expected.copy(day=day)
        val tables=index.keys.map {key->
            val t=loaded.getValue(key)
            if((legacy || previous || fourteen || fifteen) && t.name=="TradeLink") {
                require(t.columns==listOf("document","bill","party","role"))
                t.copy(columns=t.columns+"settledRub",rows=t.rows.map {it+listOf<String?>(null)})
            } else t
        }
        // The decoder is also used for partial workbooks in editor checks.
        // Only upgrade complete previous schemas. applyState independently
        // requires the exact live table list and all column names for restore.
        if(!current) require(tables.size<=51)
        if(legacy || previous || fourteen || (!current && tables.size==51)) {
            val upgraded=tables.toMutableList()
            if(legacy) {
                require(tables.size==47 && tables.none {it.name=="SourceRow"})
                upgraded.add(TableData("SourceRow",listOf("source","line","day","type","raw","note"),emptyList()))
            }
            if(legacy || previous) {
                require(upgraded.size==48 && upgraded.none {it.name=="SupplierShare"})
                upgraded.add(TableData("SupplierShare",listOf("document","bill","role","amount"),emptyList()))
            }
            if(legacy || previous || fourteen) {
                require(upgraded.size==49 && upgraded.none {it.name=="TaxScope" || it.name=="TaxBinding"})
                upgraded.add(TableData("TaxScope",listOf("id","version","business","regime","direction","start","end","source","active"),emptyList()))
                upgraded.add(TableData("TaxBinding",listOf("bill","version","scope","revision"),emptyList()))
            }
            require(upgraded.size==51 && upgraded.none {it.name=="TaxAllocationChange"})
            upgraded.add(TableData("TaxAllocationChange",listOf("document","version","bill","billVersion",
                "priorAmount","nextAmount","changed","reason"),emptyList()))
            return Snapshot(upgraded.sortedBy {it.name},day)
        }
        return Snapshot(tables,day)
    }
}
