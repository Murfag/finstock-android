package io.finstock.pilot

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream

fun statementRows(a:Analytics,first:String,last:String,method:String,client:String=""):Snapshot {
    val r=a.report(first,last,method,client)
    val context=first+" — "+last+" · "+method+" · "+if(client=="") "Все" else a.sales.trade.name(client)
    val sheets=mutableListOf<TableData>()
    fun table(name:String,rows:List<Figure>) {
        sheets.add(TableData(name,listOf("Дата","Статья","Сумма, ₽","Документ"),
            rows.map {listOf(it.day,it.title,it.value?.let {v->display(v).replace(',','.')} ?: "Нет полной оценки",it.document)}))
    }
    val lines=mutableListOf(Figure(last,context,null),Figure(last,"Выручка",r.revenue.sumKnown()),Figure(last,"Результат сделок",r.gross))
    if(client=="") lines.addAll(listOf(Figure(last,"Общие расходы",r.common.sumKnown()),Figure(last,"До налогов",r.before),
        Figure(last,"Налоги ИП · проверить "+r.adjustments,r.taxes.sumKnown()),Figure(last,"Чистая прибыль",r.net),
        Figure(last,"Личные доходы с ИП",r.personal)))
    table("Итоги",lines)
    table("Сделки",r.earned)
    table("Ожидается",r.expected)
    if(client=="") {
        table("Расходы ИП",r.common)
        table("Налоги",r.taxes)
        table("Остатки",r.inventory)
        table("Движения",a.book.live.filter {it.revision.day in first..last}.map {
            val label=if(it.revision.kind==2) "Свой перевод" else it.revision.label
            val v=a.book.valuation.costs.getValue(it.revision.document).rub
            Figure(it.revision.day,label+" · "+it.revision.title,if(it.amount<0) v?.let {n-> -n} else v,it.revision.document)
        })
        table("Выпуск",a.sales.stock.moves.filter {it.day in first..last && it.reason=="Выпуск"}.map {m->
            val v=a.sales.trade.item(a.sales.items.getValue(m.item).variant)
            Figure(m.day,v.name+" · "+m.after+" "+a.sales.stock.catalog.typeOf(v).unit,m.amount,m.reference)
        })
        table("Долги покупателей сейчас",a.sales.data.deals.map {d->Figure(d.day,a.sales.trade.name(d.customer),a.results.getValue(d.id).due,d.id)})
    }
    return Snapshot(sheets)
}

fun printReport(s:Snapshot):ByteArray {
    val out=ByteArrayOutputStream()
    val pdf=PdfDocument()
    try {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {textSize=10f}
        var index=0
        for(table in s.sheets) {
            var page:PdfDocument.Page?=null
            var y=0f
            fun start() {
                page?.let {pdf.finishPage(it)}
                page=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++index).create())
                val canvas=requireNotNull(page).canvas
                paint.isFakeBoldText=true
                canvas.drawText("FinStock   /   "+table.name+"   /   "+s.day+"   /   "+index,30f,38f,paint)
                canvas.drawText("Дата                   Статья и документ",30f,65f,paint)
                canvas.drawText("Сумма, ₽",480f,65f,paint)
                paint.isFakeBoldText=false
                y=85f
            }
            start()
            for(line in table.rows) {
                val label=line[1].orEmpty().replace('\n',' ')+"  "+line[3].orEmpty()
                var i=0
                do {
                    if(y>804f) start()
                    val canvas=requireNotNull(page).canvas
                    if(i==0) {
                        canvas.drawText(line[0].orEmpty(),30f,y,paint)
                        val value=line[2].orEmpty()
                        canvas.drawText(value,565f-paint.measureText(value),y,paint)
                    }
                    val end=(i+paint.breakText(label,i,label.length,true,340f,null).coerceAtLeast(1)).coerceAtMost(label.length)
                    canvas.drawText(label,i,end,112f,y,paint)
                    i=end
                    y+=15f
                } while(i<label.length)
                y+=4f
            }
            page?.let {pdf.finishPage(it)}
        }
        pdf.writeTo(out)
    } finally {pdf.close()}
    return out.toByteArray()
}
