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
            rows.map {listOf(it.day,it.title,if(it.title==context && name=="Итоги") "" else it.value?.let {v->display(v).replace(',','.')} ?: "Нет полной оценки",it.document)}))
    }
    val lines=mutableListOf(Figure(last,context,null),Figure(last,"Выручка",r.revenue.sumKnown()),Figure(last,"Результат сделок",r.gross))
    if(client=="") lines.addAll(listOf(Figure(last,"Общие расходы",r.common.sumKnown()),Figure(last,"До налогов",r.before),
        Figure(last,"Налоги ИП · проверить "+r.adjustments,r.taxes.sumKnown()),Figure(last,"Чистая прибыль",r.net),
        Figure(last,"Личные доходы с ИП",r.personal)))
    if(client.isBlank()) {
        val work=a.periodWork(first,last,r)
        if(work.minutes>0) {
            val note=" · "+work.duration+if(work.untimed>0) " · без длительности "+work.untimed else ""
            lines.add(Figure(last,"До налогов за час"+note,work.before))
            lines.add(Figure(last,"После налогов за час"+note,work.net))
            if(work.goal!=null) {
                lines.add(Figure(last,"Цель за час",work.goal))
                lines.add(Figure(last,"После налогов относительно цели за час",work.difference))
            }
        }
    }
    if(method!=methods.first()) {
        val delta=a.comparison(first,last,method,client,r)
        lines.add(Figure(last,"Отклонение результата сделок от оценки по экземпляру",delta.resultDelta))
        lines.add(Figure(last,"Отклонение ожидаемого результата",delta.expectedDelta))
        if(client.isBlank()) {
            lines.add(Figure(last,"Отклонение до налогов",delta.beforeDelta))
            lines.add(Figure(last,"Отклонение стоимости запасов",delta.inventoryDelta))
        }
    }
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
        val values=a.sales.replay(method,last,a.usage).movements
        table("Выпуск",a.sales.stock.moves.filter {it.day in first..last && it.reason=="Выпуск"}.map {m->
            val v=a.sales.trade.item(a.sales.items.getValue(m.item).variant)
            Figure(m.day,v.name+" · "+m.after+" "+a.sales.stock.catalog.typeOf(v).unit,values[m.id],m.reference)
        })
        table("Долги покупателей сейчас",a.sales.data.deals.map {d->Figure(d.day,a.sales.trade.name(d.customer),a.results.getValue(d.id).due,d.id)})
        table("Долги поставщикам сейчас",a.supplierDues)
        table("Авансы покупателей сейчас",a.sales.receipts.values.mapNotNull {receipt->
            val value=a.sales.advance(receipt.document)
            if(value==0L) null else Figure(a.sales.cash.getValue(receipt.document).revision.day,
                a.sales.trade.name(receipt.party),value,receipt.document)
        })
    }
    return Snapshot(sheets)
}

fun printReport(s:Snapshot):ByteArray {
    val out=ByteArrayOutputStream()
    val pdf=PdfDocument()
    val filters=s.table("Итоги").rows.first()[1].orEmpty().replace('\n',' ')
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
                paint.isFakeBoldText=false
                y=55f
                var start=0
                while(start<filters.length) {
                    val end=start+paint.breakText(filters,start,filters.length,true,530f,null).coerceAtLeast(1)
                    canvas.drawText(filters,start,end,30f,y,paint)
                    start=end
                    y+=13f
                }
                paint.isFakeBoldText=true
                canvas.drawText("Дата",30f,y+4,paint)
                canvas.drawText("Статья и документ",112f,y+4,paint)
                canvas.drawText("Сумма, ₽",480f,y+4,paint)
                paint.isFakeBoldText=false
                y+=24f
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
                    val end=(i+paint.breakText(label,i,label.length,true,317f,null).coerceAtLeast(1)).coerceAtMost(label.length)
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
