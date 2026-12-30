package io.finstock.pilot

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.*
import java.time.LocalDate
import java.util.zip.*

const val MAX_FILE=16*1024*1024
const val MAX_CELLS=250000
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
    private const val FORMAT="FinStock-13.1"
    private fun column(i:Int):String=if(i<26) ('A'+i).toString() else column(i/26-1)+column(i%26)
    private fun safe(s:String):String {
        require(s.length<=32767 && s.none {it<' ' && it !in "\r\n\t"})
        return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("\r","&#13;")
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
                require(expanded<=32*1024*1024)
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
                require(out.size()<MAX_FILE)
            }
            val ids=1..tables.size
            add("[Content_Types].xml","""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>"""+
                ids.joinToString("") {"""<Override PartName="/xl/worksheets/sheet$it.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"""}+"</Types>")
            add("_rels/.rels","""<Relationships xmlns="$PACK"><Relationship Id="rId1" Type="$REL/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            add("xl/workbook.xml","""<workbook xmlns="$MAIN" xmlns:r="$REL"><sheets>"""+
                ids.joinToString("") {"""<sheet name="${safe(tables[it-1].name)}" sheetId="$it" r:id="rId$it"/>"""}+"</sheets></workbook>")
            add("xl/_rels/workbook.xml.rels","""<Relationships xmlns="$PACK">"""+
                ids.joinToString("") {"""<Relationship Id="rId$it" Type="$REL/worksheet" Target="worksheets/sheet$it.xml"/>"""}+"</Relationships>")
            tables.forEachIndexed {i,t->
                add("xl/worksheets/sheet"+(i+1)+".xml",buildString {
                    append("""<worksheet xmlns="$MAIN"><cols><col min="1" max="${t.columns.size}" width="22" customWidth="1"/></cols><sheetData>""")
                    fun row(n:Int,line:List<String?>) {
                        append("""<row r="$n">""")
                        for((j,value) in line.withIndex()) {
                            val ref=column(j)+n
                            if(value==null) append("""<c r="$ref"/>""")
                            else if(report && i>0 && n>1 && t.columns[j]=="Сумма, ₽" && value.matches(Regex("-?[0-9]{1,12}[.][0-9]{2}")))
                                append("""<c r="$ref" t="n"><v>$value</v></c>""")
                            else append("""<c r="$ref" t="inlineStr"><is><t xml:space="preserve">${safe(value)}</t></is></c>""")
                        }
                        append("</row>")
                    }
                    row(1,t.columns)
                    t.rows.forEachIndexed {j,line->row(j+2,line)}
                    append("</sheetData></worksheet>")
                })
            }
        }
        return out.toByteArray().also {require(it.size<=MAX_FILE-64)}
    }

    private fun rows(bytes:ByteArray,sheet:String,limit:Int):List<List<String?>> {
        val text=bytes.toString(Charsets.UTF_8)
        require(!text.contains("<!") && text.toByteArray().contentEquals(bytes))
        val parser=Xml.newPullParser()
        parser.setInput(StringReader(text))
        val result=mutableListOf<List<String?>>()
        var cells=0
        var line=mutableListOf<String?>()
        var value:String?=null
        var inline=false
        while(parser.next()!=XmlPullParser.END_DOCUMENT) {
            val loc=sheet+" · "+column(line.size)+(result.size+1)
            if(parser.eventType==XmlPullParser.START_TAG) when(parser.name) {
                "worksheet","cols","col","sheetData","is"->Unit
                "row"->{require(parser.getAttributeValue(null,"r")== (result.size+1).toString());line=mutableListOf()}
                "c"->{
                    require(++cells<=limit && line.size<80)
                    require(parser.getAttributeValue(null,"r")==column(line.size)+(result.size+1))
                    value=null
                    val type=parser.getAttributeValue(null,"t")
                    inline=type=="inlineStr"
                    if(type!=null && !inline) throw ImportIssue(loc+" · тип ячейки не поддерживается")
                }
                "t"->{require(inline && value==null);value=parser.nextText()}
                "f"->throw ImportIssue(loc+" · формулы запрещены")
                else->throw ImportIssue(loc+" · элемент вне формата обмена")
            } else if(parser.eventType==XmlPullParser.END_TAG) when(parser.name) {
                "c"->{require(inline==(value!=null));line.add(value)}
                "row"->{require(line.isNotEmpty());result.add(line)}
            }
        }
        return result
    }
    fun read(bytes:ByteArray):Snapshot {
        require(bytes.size<=MAX_FILE)
        val files=mutableMapOf<String,ByteArray>()
        var remaining=32*1024*1024
        ZipInputStream(bytes.inputStream()).use {zip->
            while(true) {
                val name=zip.nextEntry?.name ?: break
                require(files.size<100 && name !in files && (name in listOf("[Content_Types].xml","_rels/.rels","xl/workbook.xml","xl/_rels/workbook.xml.rels") ||
                    name.matches(Regex("xl/worksheets/sheet[0-9]+[.]xml"))))
                val content=zip.bounded(remaining)
                remaining-=content.size
                files[name]=content
            }
        }
        fun sheet(i:Int)=files.remove("xl/worksheets/sheet$i.xml") ?: throw ImportIssue("Нет листа $i")
        val info=rows(sheet(1),"Описание",1024)
        val legacy=info.firstOrNull()?.firstOrNull()=="FinStock-12.1"
        if(!legacy && info.firstOrNull()?.firstOrNull()!=FORMAT) throw ImportIssue("Нужна полная книга FinStock "+FORMAT)
        val day=LocalDate.parse(info.first()[1]).toString()
        var left=MAX_CELLS+4096
        val tables=info.drop(1).mapIndexed {i,line->
            require(line.size==3 && line[0]==(i+2).toString())
            val name=requireNotNull(line[1])
            val entries=rows(sheet(i+2),name,left)
            if(entries.isEmpty() || entries.size-1!=line[2]?.toIntOrNull()) throw ImportIssue(name+" · неверное число строк")
            left-=entries.sumOf {it.size}
            TableData(name,entries.first().map {requireNotNull(it)},entries.drop(1))
        }
        require(files.size==4 && files.keys.none {it.startsWith("xl/worksheets/")})
        if(legacy) {
            require(tables.size==47 && tables.none {it.name=="SourceRow"})
            return Snapshot((tables+TableData("SourceRow",listOf("source","line","day","type","raw","note"),emptyList())).sortedBy {it.name},day)
        }
        return Snapshot(tables,day)
    }
}
