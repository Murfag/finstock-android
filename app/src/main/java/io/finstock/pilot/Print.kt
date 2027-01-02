package io.finstock.pilot

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream

fun statementRows(a:Analytics,first:String,last:String,method:String,client:String=""):Snapshot {
    require(client.isEmpty() || a.sales.historyClients.any {it.id==client})
    val r=a.report(first,last,method,client)
    val context=first+" — "+last+" · "+method+" · "+if(client=="") "Все" else a.sales.trade.name(client)
    val dataDay=java.time.LocalDate.now().toString()
    val sheets=mutableListOf<TableData>()
    fun table(name:String,rows:List<Figure>) {
        sheets.add(TableData(name,listOf("Дата","Статья","Сумма, ₽","Документ"),
            rows.map {listOf(it.day,it.title,if(it.title==context && name=="Итоги") "" else it.value?.let {v->display(v).replace(',','.')} ?: "Нет полной оценки",it.document)}))
    }
    val lines=mutableListOf(Figure(last,context,null),Figure(last,"Выручка",r.revenue.sumKnown()),Figure(last,"Результат сделок",r.gross))
    if(client=="") lines.addAll(listOf(Figure(last,"Общие расходы",r.common.sumKnown()),Figure(last,"До налогов",r.before),
        Figure(last,"Налоги ИП · проверить "+r.adjustments,r.taxes.sumKnown()),Figure(last,"Чистая прибыль",r.net),
        Figure(last,"Личные доходы с ИП",r.personal)))
    val work=if(client.isBlank()) a.periodWork(first,last,r) else null
    if(work!=null) {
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
    val delta=if(method==methods.first()) null else a.comparison(first,last,method,client,r)
    if(delta!=null) {
        lines.add(Figure(last,"Отклонение результата сделок от оценки по экземпляру",delta.resultDelta))
        lines.add(Figure(last,"Отклонение ожидаемого результата",delta.expectedDelta))
        if(client.isBlank()) {
            lines.add(Figure(last,"Отклонение до налогов",delta.beforeDelta))
            lines.add(Figure(last,"Отклонение стоимости запасов",delta.inventoryDelta))
        }
    }
    table("Итоги",lines)
    val monthly=r.monthlyExport(last,client.isNotBlank())
    if(monthly.isNotEmpty()) table("Прибыль по месяцам",monthly)
    if(delta!=null) {
        fun changes(name:String,rows:List<Figure>) {
            if(rows.isNotEmpty()) table(name,rows.map {
                it.copy(title=it.title+" · "+requireNotNull(it.valuation).label(method),
                    document=it.lot?.let {lot->"Товар "+lot.first+" · склад "+lot.second} ?: it.document)
            })
        }
        changes("Изменение сделок",delta.saleChanges())
        changes("Изменение ожидаемых",delta.expectedChanges())
        if(client.isBlank()) {
            changes("Изменение до налогов",delta.beforeChanges())
            changes("Изменение запасов",delta.stockChanges())
        }
    }
    table("Сделки",r.earned)
    table("Ожидается",r.expected)
    if(r.earned.isNotEmpty()) table("Расчёт сделок",a.marginEntries(r.earned,last,method))
    if(r.expected.isNotEmpty()) table("Расчёт ожидаемых",a.marginEntries(r.expected,last,method))
    val closing=a.customerClosing(last,client)
    if(closing.hasSources) {
        table("Покупатели на дату",listOf(
            Figure(last,"Осталось по сделкам на дату",closing.due.sumKnown()),
            Figure(last,"Свободные авансы на дату",closing.advances.sumKnown())))
        if(closing.due.isNotEmpty()) table("Долги покупателей на дату",closing.due)
        if(closing.advances.isNotEmpty()) table("Авансы покупателей на дату",closing.advances)
    }
    val outgoing=a.carrierClosing(last,client)
    if(outgoing.hasSources) {
        val figures=outgoing.totals()+("Затраты ИП на отправки" to outgoing.ownCharges())
        table("Отправки на дату",figures.map { (title,entries)->Figure(last,title,entries.sumKnown()) })
        for((title,entries) in figures) if(entries.isNotEmpty()) table(title,entries)
    }
    val customers=a.clientActivity(first..last,client,r.revenue,closing)
    for(group in if(client.isBlank()) listOf("Клиент","Город","Канал") else listOf("Клиент")) {
        val byGroup=customers.summarizeCustomers(group)
        val rows=byGroup.flatMap {g->
            if(g.delivered.isEmpty() && g.received.isEmpty() && g.recognized.isEmpty() && g.open.isEmpty() && g.advances.isEmpty() && g.carried.isEmpty()) emptyList()
            else {
                val units=g.quantities.toSortedMap().map {it.value.label()+" "+it.key}.joinToString(" · ")
                val shipment=listOf(g.name,"Передано за период",units).filter {it.isNotBlank()}.joinToString(" · ")
                listOf(Figure(last,shipment,g.delivered.sumKnown()),
                    Figure(last,g.name+" · Поступило с авансами",g.received.sumKnown()),
                    Figure(last,g.name+" · Признанная выручка",g.recognized.sumKnown()),
                    Figure(last,g.name+" · Осталось по сделкам на дату",g.open.sumKnown()),
                    Figure(last,g.name+" · Свободные авансы на дату",g.advances.sumKnown()))+
                    if(g.carried.isEmpty()) emptyList()
                    else listOf(Figure(last,g.name+" · Долг до переноса на дату",g.carried.sumKnown()))
            }
        }
        if(rows.isNotEmpty()) table("Сводка · "+group,rows)
    }
    if(client.isNotEmpty() && a.book.wallets.any {it.isTradeOpening}) {
        val prior=customers.flatMap {it.figures.carried}
        if(prior.isNotEmpty()) table("До переноса · мне должны",prior)
    }
    if(client=="") {
        for(group in listOf("Деятельность","Товар или услуга","Заказ")) {
            val rows=a.compareWork(r,group).flatMap {g->
                val items=mutableListOf(Figure(last,g.name+" · Результат сделок · без времени "+g.noTime,g.earned.sumKnown()))
                if(g.hours.signum()>0) items.add(Figure(last,g.name+" · За час · "+g.hours.label()+" ч",g.hourly))
                items
            }
            if(rows.isNotEmpty()) table("Труд · "+group,rows)
        }
        table("Состав чистой прибыли",r.breakdown(true))
        table("Другие личные доходы",r.privateIncome)
        table("Расходы ИП",r.common)
        table("Налоги",r.taxes)
        if(r.taxes.isNotEmpty()) table("Состав начислений ИП",a.tax.chargeComponents(r.taxes))
        val taxClosing=a.tax.closingTaxes(last)
        if(taxClosing.isNotEmpty()) {
            table("Налоги на дату",taxClosing.flatMap {g->
                g.sections().map {(name,rows)->Figure(last,g.profile+" · "+name,rows.taxTotal())}
            })
            val items=taxClosing.flatMap {it.details()}
            if(items.isNotEmpty()) table("Остатки по налогам",items)
        }
        val payments=a.tax.businessPayments(first..last)
        if(payments.isNotEmpty()) table("Платежи по налогам ИП",payments)
        val balances=a.tax.positions(first,last).flatMap {it.lines(first)}
        if(balances.isNotEmpty()) table("Сверка налогов ИП",balances)
        table("Остатки",a.sales.stock.positions(last,r.inventory).map {it.line()})
        val flow=a.stockTurnover(first,last,method)
        fun inventoryRows(name:String,rows:List<Figure>) {
            if(rows.isNotEmpty()) table(name,rows.map {it.copy(title=it.title+" · движение "+it.stockMove)})
        }
        inventoryRows("Поступления запасов",flow.incoming)
        inventoryRows("Выбытия запасов",flow.outgoing)
        inventoryRows(STOCK_ROUTES,flow.routes.map {it.row})
        val cash=a.book.cashLines(first..last)
        val accounts=a.book.walletPeriods(first..last,cash)
        table("Движения",cash.filterNot {it.wallet.isLoanSettlement}.map {it.signed()})
        table("Остатки денег",accounts.moneyAccounts().map {it.balance()})
        val prior=accounts.filter {it.wallet.isTradeOpening}
        if(prior.isNotEmpty()) {
            table("До переноса · мне должны",prior.tradeDues(true))
            table("До переноса · я должен",prior.tradeDues(false))
            table("Погашения старых долгов",cash.filter {it.wallet.isTradeOpening}.map {it.signed()})
        }
        if(accounts.loanAccounts().isNotEmpty()) {
            table("Займы · мне должны",accounts.loanDues(true))
            table("Займы · я должен",accounts.loanDues(false))
            table("Расчёты по займам",cash.filter {it.wallet.isLoanSettlement && !it.wallet.isTradeOpening}.map {it.signed()})
        }
        val values=a.closing(method,last).movements
        val materials=a.materialPeriod(first,last,method)
        a.lossTiming(first,r)?.let {example->
            table("Сравнение дат потерь",example.monthly(last))
            table("Потери с разными датами",example.moved)
        }
        if(materials.visible) {
            val parts=materials.sections()
            table("Сверка сырья без выпуска",parts.map {(name,rows)->Figure(last,name,rows.sumKnown())})
            if(materials.closing.isNotEmpty()) table("Сырьё до закрытия этапа",materials.closing)
            val sources=parts.flatMap {(name,rows)->rows.map {row->
                val move=if(row.materialMove.isBlank()) "" else " · движение "+row.materialMove
                row.copy(title=name+" · "+row.title+move)
            }}
            table("Строки сверки сырья",sources)
        }
        val stages=a.sales.shop.stages.filter {it.day in first..last}
        val made=mutableMapOf<String,StageLine>()
        if(stages.isNotEmpty()) {
            val summary=mutableListOf<Figure>()
            val costs=mutableListOf<Figure>()
            val includedWaste=mutableListOf<Figure>()
            for(c in stages) {
                val audit=a.stageAudit(c,method,last)
                val label=buildString {
                    append("Партия "+c.batch+" · этап "+c.stage)
                    if(c.totalLoss) append(" · полная потеря · "+lossDates(audit.consumptionDay,c.day))
                    if(c.span.isNotBlank()) append((if(c.estimated) " · оценка " else " · расход ")+c.span+" м")
                    if(c.loss.isNotBlank()) append(" · потери "+c.loss+" м")
                    if(audit.work.isEmpty()) append(" · нет записей времени")
                    else {
                        append(" · труд этапа "+audit.work.sumOf {it.minutes?.toLong() ?: 0L}+" мин")
                        if(audit.work.any {it.minutes==null}) append(" · время неполное")
                    }
                }
                summary.add(Figure(c.day,label,audit.total,c.id))
                if(c.hasCutBreakdown) {
                    val note="Партия "+c.batch+" · этап "+c.stage+" · "+(if(c.estimated) "≈ " else "")+
                        c.loss+" м из "+c.span+" м · уже включено в стоимость выпуска"
                    includedWaste.add(Figure(c.day,note,audit.includedWaste,c.id))
                }
                for(line in audit.inputs) {
                    costs.add(Figure(c.day,line.title+" · "+line.quantity+" · "+line.detail+" · "+line.item+
                        (if(audit.consumptionDay==c.day) "" else " · расход "+dateLabel(audit.consumptionDay)),line.cost,c.id))
                }
                if(c.direct!=0L) costs.add(Figure(c.day,"Прямые затраты этапа",c.direct,c.id))
                for(y in a.stageProducts[c.id].orEmpty()) if(y.direct!=0L)
                    costs.add(Figure(c.day,"Доплата за выпуск № "+(y.position+1)+" · "+y.item,y.direct,c.id))
                for(row in audit.outputs) made[row.item]=row
            }
            table("Этапы производства",summary)
            table("Состав затрат этапа",costs)
            if(includedWaste.isNotEmpty()) table("В том числе потери сырья",includedWaste)
        }
        table("Выпуск",a.sales.stock.moves.filter {it.day in first..last && it.reason=="Выпуск"}.map {m->
            val v=a.sales.trade.item(a.sales.items.getValue(m.item).variant)
            val title=v.name+" · "+m.after+" "+a.sales.stock.catalog.typeOf(v).unit
            val note=made[m.item]?.let {" · "+it.detail+" · "+it.item}.orEmpty()
            Figure(m.day,title+note+" · "+a.places.getValue(m.place).name,values[m.id],m.reference)
        })
        table("Долги покупателей сейчас",a.sales.data.deals.map {d->Figure(d.day,a.sales.trade.name(d.customer),a.results.getValue(d.id).due,d.id)})
        val suppliers=a.supplierClosing(last)
        if(suppliers.hasSources) {
            table("Закупки на дату",listOf(
                Figure(last,"Долг по закупкам на дату",suppliers.due.sumKnown()),
                Figure(last,"Предоплаты по закупкам на дату",suppliers.advances.sumKnown())))
            if(suppliers.due.isNotEmpty()) table("Долги по закупкам на дату",suppliers.due)
            if(suppliers.advances.isNotEmpty()) table("Предоплаты по закупкам на дату",suppliers.advances)
            val inbound=suppliers.inbound
            if(inbound.charges.isNotEmpty()) {
                val trade=a.sales.trade
                val invoices=trade.data.latest.associateBy {it.id}
                table("Доставка до склада на дату",listOf(
                    Figure(last,"По принятым накладным",inbound.charges.sumKnown()),
                    Figure(last,"Зачтено за доставку до склада",inbound.applied.sumKnown()),
                    Figure(last,"К оплате за доставку до склада",inbound.due.sumKnown()),
                    Figure(last,"В начислениях без распределения по массе",inbound.pendingWeight.sumKnown())))
                val allocations=mutableListOf<Figure>()
                val charges=inbound.charges.map {row->
                    val invoice=trade.data.invoice(invoices.getValue(row.document))
                    for(line in invoice.lines) {
                        val info=listOfNotNull("Строка "+(line.position+1),trade.item(line.variant).name,
                            if(line.kg.isBlank()) "Масса не указана" else number(line.kg).label()+" кг",
                            line.landedRate()?.let {"Себестоимость "+it})
                        allocations.add(row.copy(title=info.joinToString(" · "),value=line.shipping))
                    }
                    row.copy(title=row.title+" · "+invoice.freightBasis())
                }
                table("Доставка по накладным",charges)
                table("Доставка по строкам",allocations)
                if(inbound.applied.isNotEmpty()) table("Зачтено до склада",inbound.applied)
            }
        }
        table("Долги поставщикам сейчас",a.supplierDues)
        table("Авансы поставщикам сейчас",a.supplierAdvances)
        table("Авансы покупателей сейчас",a.buyerAdvances)
        table("За отправку сейчас",a.carrierDues)
    }
    if(client.isEmpty()) {
        a.book.depositTable(last)?.let {sheets.add(it)}
        sheets.addAll(a.book.loanTables(last))
        val overview=a.book.cardOverview(last)
        // Group both kinds of unassigned credits under the same PDF header.
        overview.pendingTable(last)?.let {sheets.add(it)}
        val cards=overview.periods
        if(cards.isNotEmpty()) {
            sheets.add(cardTable(last,cards))
            cardDays(cards)?.let {sheets.add(it)}
        }
    }
    if(work!=null && work.entries.isNotEmpty()) {
        sheets.add(TableData("Журнал работ",listOf("Дата","Вид работы","Минуты","Основание","Комментарий","Код записи"),
            work.entries.map {entry->
                listOf(entry.day,entry.activity,entry.minutes?.toString(),entry.reference,entry.note,entry.id)
            }))
    }
    return Snapshot(sheets,dataDay)
}

private const val CARD_SHEET="Кредитные карты на дату"
internal const val CARD_DAYS="Зачисления по выпискам"

private fun cardDays(cards:List<StatementReview>):TableData? {
    val rows=cards.flatMap {card->
        card.days.map {d->
            listOf(d.date,"Зачислено за день",display(d.amount).replace(',','.'),card.wallet.currency,
                card.wallet.name,card.terms.end,display(d.total).replace(',','.'),card.wallet.id,
                if(d.metMandatory) card.mandatory.completion(d.date) else null,
                if(d.metGrace) card.grace.completion(d.date) else null)
        }
    }
    if(rows.isEmpty()) return null
    return TableData(CARD_DAYS,listOf("Дата","Показатель","Сумма","Валюта","Карта","Конец периода",
        "С начала выписки","Код счёта","Обязательный платёж","Сумма для льготы"),rows)
}

// Keep one credit per statement. Both targets compare against that same
// amount, so neither a cross-target nor a cross-currency sum is meaningful.
private fun cardTable(day:String,cards:List<StatementReview>):TableData {
    val rows=mutableListOf<List<String?>>()
    for(c in cards) {
        fun line(name:String,value:Long?,date:String?=null) {
            rows.add(listOf(day,name,value?.let {display(it).replace(',','.')},c.wallet.currency,
                c.wallet.name,c.terms.end,date,c.wallet.id))
        }
        line("Зачислено",c.credited)
        fun target(name:String,t:StatementTarget) {
            val date=t.due.takeIf {it.isNotEmpty()}
            line(name+" · по выписке",t.amount,date)
            line(name+" · осталось на дату",t.remaining,date)
            if(date!=null && date<=day) line(name+" · недоставало в срок",t.gap,date)
        }
        target("Обязательный платёж",c.mandatory)
        target("Для льготы",c.grace)
    }
    return TableData(CARD_SHEET,listOf("Дата","Показатель","Сумма","Валюта","Карта","Конец периода","Срок","Код счёта"),rows)
}

private fun Paint.nextLine(text:String,from:Int,width:Float,limit:Int=text.length):Int {
    if(from>=limit) return limit
    var end=from+breakText(text,from,limit,true,width,null).coerceAtLeast(1)
    if(end>=limit) return limit
    if(text[end].isLowSurrogate() && text[end-1].isHighSurrogate()) {
        if(end==from+1) return end+1
        end--
    }
    // If the next character is a space the last word already fits. Looking
    // for an earlier space would wrap that whole word unnecessarily.
    if(text[end]==' ') return end
    val space=text.lastIndexOf(' ',end-1)
    return if(space>from+(end-from)/2) space+1 else end
}

private const val LAST_BASELINE=804f
private const val LEADING=14f
private const val SECTION_HEIGHT=22f

// Keep a date, amount and description together. A description taller than
// an entire page must still be allowed to flow across pages.
internal fun movePrintedRow(y:Float,first:Float,lines:Int):Boolean {
    val height=(lines-1)*LEADING
    return y>LAST_BASELINE || (y+height>LAST_BASELINE && first+height<=LAST_BASELINE)
}

fun printReport(s:Snapshot):ByteArray {
    val out=ByteArrayOutputStream()
    val pdf=PdfDocument()
    val filters=s.table("Итоги").rows.first()[1].orEmpty().replace('\n',' ')
    val body=Paint(Paint.ANTI_ALIAS_FLAG).apply {textSize=10f;color=0xff162d40.toInt()}
    val section=Paint(body).apply {textSize=12f;isFakeBoldText=true;color=0xff075e58.toInt()}
    val quiet=Paint(body).apply {color=0xff46556a.toInt()}
    val band=Paint().apply {color=0xffe6f4f3.toInt()}
    val header=Paint(body).apply {isFakeBoldText=true}
    var units="Сумма, ₽"
    var index=0
    var page:PdfDocument.Page?=null
    var y=0f
    var firstBaseline=0f
    fun finish() {
        val p=page ?: return
        page=null
        pdf.finishPage(p)
    }
    fun start() {
        finish()
        page=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++index).create())
        val canvas=requireNotNull(page).canvas
        canvas.drawText("FinStock   /   Отчёт",30f,37f,section)
        val stamp=s.day+"   ·   стр. "+index
        canvas.drawText(stamp,565f-quiet.measureText(stamp),37f,quiet)
        y=55f
        var pos=0
        while(pos<filters.length) {
            val end=quiet.nextLine(filters,pos,530f)
            canvas.drawText(filters,pos,end,30f,y,quiet)
            pos=end
            y+=13f
        }
        canvas.drawText("Дата",30f,y+4,header)
        val description=when(units) {
            "Минуты" -> "Работа, основание и комментарий"
            "Количество" -> "Показатель и единица измерения"
            "Сумма" -> "Карта, выписка и срок · суммы не складывать"
            "Зачислено" -> "Вклады и накопительные счета · полные периоды"
            "Перевод" -> "Переводы без привязки · суммы не складывать"
            "Остаток долга" -> "Кредит и срок · основной долг на дату"
            "Основной долг" -> "Кредит и срок · платежи по графику"
            else -> "Статья и документ"
        }
        canvas.drawText(description,112f,y+4,header)
        canvas.drawText(units,565f-header.measureText(units),y+4,header)
        y+=25f
        firstBaseline=y+SECTION_HEIGHT
    }
    fun title(table:TableData,continued:Boolean=false) {
        if(page==null || y>778f) start()
        val canvas=requireNotNull(page).canvas
        val suffix=when {
            continued->" · продолжение"
            table.rows.isEmpty()->" · нет записей"
            else->""
        }
        canvas.drawRect(25f,y-14f,570f,y+6f,band)
        canvas.drawText(table.name+suffix,112f,y,section)
        y+=SECTION_HEIGHT
    }
    try {
        for(table in s.sheets) {
            // Deposits and incoming transfers share the Excel column name
            // "Зачислено" but represent different measurements on paper.
            val heading=if(table.name==BANK_UNLINKED || table.name==CARD_UNLINKED) "Перевод" else table.columns[2]
            if(units!=heading) {
                finish()
                units=heading
            }
            // The context row is already printed on every page.
            val rows=if(table.name=="Итоги") table.rows.drop(1) else table.rows
            if(rows.isEmpty()) title(table)
            for((i,line) in rows.withIndex()) {
                val label=if(table.name==STOCK_PIECES) physicalStockLabel(line)
                else if(table.name==INTEREST_SHEET) interestPrintLabel(line) {body.measureText(it)<=317f}
                else if(table.name==BANK_SCHEDULE || table.name==BANK_PAYMENTS || table.name==BANK_UNLINKED || table.name==CARD_UNLINKED) loanPrintLabel(table.name,line) {body.measureText(it)<=317f}
                else if(table.name==CARD_DAYS) {
                    listOfNotNull(line[4],line[3],"выписка "+line[5],"с начала выписки "+line[6],
                        line[8]?.let {"обязательный платёж · "+it},
                        line[9]?.let {"для льготы · "+it}).joinToString(" · ").replace('\n',' ')
                } else if(table.name==CARD_SHEET) {
                    val deadline=if(line[1]=="Зачислено") "" else " · срок "+(line[6] ?: "не указан")
                    (line[4]+" · "+line[3]+" · "+line[5]+" · "+line[1]+deadline).replace('\n',' ')
                } else listOf(line[1],line[3],line.getOrNull(4)).filterNot {it.isNullOrBlank()}.joinToString("  ").replace('\n',' ')
                var pos=0
                val parts=mutableListOf<IntRange>()
                val grouped=table.name==INTEREST_SHEET || table.name==BANK_SCHEDULE || table.name==BANK_PAYMENTS || table.name==BANK_UNLINKED || table.name==CARD_UNLINKED
                do {
                    val limit=if(grouped) label.indexOf('\n',pos).let {if(it<0) label.length else it} else label.length
                    val end=body.nextLine(label,pos,317f,limit)
                    parts.add(pos until end)
                    pos=if(end==limit && limit<label.length) limit+1 else end
                    while(pos<label.length && label[pos]==' ') pos++
                } while(pos<label.length)
                if(page==null) start()
                val rowY=if(i==0) y+SECTION_HEIGHT else y
                val move=movePrintedRow(rowY,firstBaseline,parts.size)
                if(move) start()
                if(i==0 || move) title(table,i!=0)
                for((part,span) in parts.withIndex()) {
                    if(y>LAST_BASELINE) {start();title(table,true)}
                    val canvas=requireNotNull(page).canvas
                    if(part==0) {
                        canvas.drawText(line[0].orEmpty(),30f,y,quiet)
                        val value=line[2] ?: if(units=="Сумма, ₽") "" else "Нет данных"
                        canvas.drawText(value,565f-body.measureText(value),y,body)
                    }
                    canvas.drawText(label,span.first,span.last+1,112f,y,body)
                    y+=LEADING
                }
                // Keep 17 pt between payments and 14 pt within a description.
                y+=17f-LEADING
            }
            y+=3f
        }
        finish()
        pdf.writeTo(out)
    } finally {finish();pdf.close()}
    return out.toByteArray()
}
