package io.finstock.pilot

// Retained only while the user selects a file and unlocks the same activity.
// An empty site means all warehouses. Never broaden an unknown selection.
internal data class StockExport(
    override val first:String,override val last:String,override val method:String,val site:String,val siteName:String,
    override val order:String,override val returnClient:String=""
):ReportExport {
    override val section="Склад"
    override val filePrefix="Stock"
    override val sorting get()="Сортировка остатков · "+order
    override val contents="В файле будут остатки по экземплярам, метраж, текущие цены карточек, движения, маршруты и стоимость. Для изменения отбора вернитесь в отчёт."
    override fun snapshot(a:Analytics)=stockStatement(a,this)
    init {require(site.isEmpty()==siteName.isEmpty())}
    override val scope get()=if(site.isEmpty()) "Все склады" else "Место хранения · "+siteName
    val heading get()=first+" — "+last+" · "+method+" · "+scope+" · "+order
}

internal fun stockStatement(a:Analytics,request:StockExport):Snapshot {
    val (first,last,method,site,siteName,order)=request
    if(site.isNotEmpty() && a.places[site]?.name!=siteName)
        throw ImportIssue("Место хранения изменилось. Вернитесь к отчёту и заново выберите склад.")
    val inventory=a.report(first,last,method).inventory
    val stock=a.sales.stock
    val groups=stock.availableGroups(last)
    val positions=stock.positions(last,inventory,groups)
    val summary=StockSummary(positions,a.stockTurnover(first,last,method),site)
    val byLot=positions.associateBy {requireNotNull(it.figure.lot)}
    val ordered=chartTotals(summary.balances.map {it.title to listOf(it)},order).map {
        byLot.getValue(requireNotNull(it.rows.single().lot))
    }
    val tables=mutableListOf<TableData>()
    fun money(name:String,rows:List<Figure>) {
        tables+=TableData(name,listOf("Дата","Статья","Сумма, ₽","Документ"),rows.map {line->
            val value=if(line.title==request.heading) "" else
                line.value?.let {display(it).replace(',','.')} ?: "Нет полной оценки"
            listOf(line.day,line.title,value,line.document)
        })
    }
    money("Итоги",listOf(
        Figure(last,request.heading,null),
        Figure(last,"Стоимость на конец периода",summary.balances.sumKnown()),
        Figure(last,"Поступления за период",summary.incoming.sumKnown()),
        Figure(last,"Выбытия за период",summary.outgoing.sumKnown())))
    money("Остатки",ordered.map {it.line()})
    fun movements(name:String,rows:List<Figure>) {
        if(rows.isNotEmpty()) money(name,rows.map {it.copy(title=it.title+" · движение "+it.stockMove)})
    }
    movements("Поступления запасов",summary.incoming)
    movements("Выбытия запасов",summary.outgoing)
    movements(STOCK_ROUTES,summary.routes)
    if(ordered.isNotEmpty()) {
        val columns=listOf("Дата","Показатель","Количество","Единица")
        tables+=TableData("Сводка по единицам",columns,summary.groups.map {
            listOf(last,it.label,it.amount.toPlainString(),it.unit.ifEmpty {"поз."})
        })
        val details=buildList<List<String?>> {
            for(pos in ordered) {
                fun addValue(label:String,value:java.math.BigDecimal,unit:String) {
                    add(listOf(last,pos.figure.title+" · "+label,value.toPlainString(),unit))
                }
                addValue("Остаток",pos.quantity,pos.unit)
                pos.measured?.let {addValue("По замеру",it,"м")}
                pos.estimated?.let {addValue("Расчётно",it,"м")}
                if(pos.missingLength>0) addValue("Без метража",pos.missingLength.toBigDecimal(),"экз.")
            }
        }
        tables+=TableData("Количество по позициям",columns,details)
        // Use the very same physical snapshot and site filter as the totals.
        // FIFO and average cost never select or merge individual receipts.
        val variants=stock.catalog.variants.associateBy {it.id}
        val pieces=ordered.flatMap {pos->
            val lot=requireNotNull(pos.figure.lot)
            val card=variants.getValue(lot.first)
            val price=card.price.takeIf {it.isNotBlank()}?.let {number(it,6).toPlainString()}
            groups.getValue(lot).map {held->
                val length=held.spanMetres()?.toPlainString()
                val approx=length!=null && held.isApproximateLength()
                listOf(last,pos.figure.title,held.quantity.toPlainString(),pos.unit,held.item.id,
                    if(approx) null else length,if(approx) length else null,price,card.priceUnit,
                    held.events.first().day,number(held.item.initial).toPlainString())
            }
        }
        tables+=TableData(STOCK_PIECES,listOf("Дата","Позиция и склад","Количество","Единица",
            "Код экземпляра","По замеру, м","Расчётно, м","Цена карточки сейчас, ₽","Единица цены",
            "Дата поступления","При поступлении"),pieces)
    }
    return Snapshot(tables)
}

internal const val STOCK_PIECES="Экземпляры и партии"

internal fun physicalStockLabel(line:List<String?>):String = listOfNotNull(
    line[1],"остаток в "+line[3],"код "+line[4],
    line[5]?.let {"по замеру "+it+" м"},line[6]?.let {"расчётно "+it+" м"},
    line[7]?.let {"цена сейчас "+it+" ₽/"+line[8]} ?: "цена не задана",
    "поступление "+line[9]+" · "+line[10]+" "+line[3]
).joinToString(" · ").replace('\n',' ')
