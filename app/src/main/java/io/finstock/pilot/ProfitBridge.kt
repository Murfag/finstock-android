package io.finstock.pilot

import java.math.BigInteger

// Each posting belongs to one component. Subtotals are kept out of the
// component lists so that a spreadsheet can sum them without double counting.
internal data class ProfitComponent(val title:String,val rows:List<Figure>) {
    val amount:Long?=if(rows.any {it.value==null}) null else runCatching {
        rows.fold(BigInteger.ZERO) {sum,row->sum+requireNotNull(row.value).toBigInteger()}.longValueExact()
    }.getOrNull()
}

internal data class ProfitBridge(
    val parts:List<ProfitComponent>,val results:List<Pair<String,Long?>>,
    val adjustments:Int,val reconciled:Boolean
) {
    val complete get()=parts.all {it.amount!=null} && results.all {it.second!=null}
}

// Use the same recognized deals as the selected report, but rebuild their
// amounts independently from sold lines and the actual dispatched stock.
internal fun Analytics.profitBridge(last:String,method:String,client:String,report:PeriodResult):ProfitBridge {
    val moves=closing(method,last).movements
    val byId=sales.data.deals.associateBy {it.id}
    val transfers=sales.data.transfers.groupBy {it.deal}
    val earned=report.earned.associateBy {it.document}
    val billed=mutableListOf<Figure>()
    val compensation=mutableListOf<Figure>()
    val stock=mutableListOf<Figure>()
    val freight=mutableListOf<Figure>()
    val other=mutableListOf<Figure>()
    var agrees=earned.size==report.earned.size && earned.size==report.revenue.size
    for(row in report.revenue) {
        val deal=byId.getValue(row.document)
        require(client.isEmpty() || deal.customer==client)
        val price=sales.sold(deal.id).fold(0L) {sum,line->Math.addExact(sum,line.total())}
        billed.add(row.copy(value=price))
        if(deal.compensation!=0L) compensation.add(row.copy(value=deal.compensation))
        if(deal.direct!=0L) other.add(row.copy(value= -deal.direct))
        if(deal.shipping!=0L) freight.add(row.copy(value= -deal.shipping))
        val dispatch=transfers[deal.id].orEmpty().filter {it.day<=last}
            .flatMap {sales.movementsByRef[it.id].orEmpty()}
        var cost:Long?=0L
        for(move in dispatch) {
            val value=moves[move.id]
            cost=if(cost==null || value==null) null else Math.addExact(cost,value)
        }
        if(dispatch.isNotEmpty()) stock.add(row.copy(value=cost?.let {Math.negateExact(it)}))
        val revenue=Math.addExact(price,deal.compensation)
        val expected=cost?.let {Math.subtractExact(revenue,Math.addExact(it,Math.addExact(deal.direct,deal.shipping)))}
        val actual=earned[row.document]
        if(revenue!=row.value || actual==null || actual.day!=row.day || expected!=actual.value) agrees=false
    }
    val parts=mutableListOf<ProfitComponent>()
    val results=mutableListOf<Pair<String,Long?>>()
    var total:BigInteger?=BigInteger.ZERO
    fun add(title:String,rows:List<Figure>) {
        val part=ProfitComponent(title,rows)
        parts.add(part)
        total=part.amount?.let {total?.add(it.toBigInteger())}
    }
    fun compare(title:String,amount:Long?) {
        if(total!=amount?.toBigInteger()) agrees=false
        results.add(title to amount)
    }
    fun negative(rows:List<Figure>)=rows.map {it.copy(value=it.value?.let {amount->Math.negateExact(amount)})}
    add("Товары и услуги",billed)
    add("Возмещение доставки",compensation)
    compare("Выручка",report.revenue.sumKnown())
    add("Стоимость отгруженных запасов",stock)
    add("Доставка покупателю за счёт ИП",freight)
    add("Прямые затраты сделок",other)
    compare("Результат сделок",report.gross)
    if(client.isEmpty()) {
        val (losses,expenses)=report.common.partition {it.origin==ReportOrigin.LOSS}
        add("Общие расходы без полных потерь",negative(expenses))
        add("Полные потери",negative(losses))
        compare("До налогов",report.before)
        add("Начисления ИП",negative(report.taxes))
        compare("Чистая прибыль",report.net)
        add("Прочие личные поступления",report.privateIncome)
        compare("Личный доход с прибылью ИП",report.personal)
    }
    return ProfitBridge(parts,results,if(client.isEmpty()) report.adjustments else 0,agrees)
}

internal data class ProfitExport(
    override val first:String,override val last:String,override val method:String,
    override val returnClient:String,val clientName:String
):ReportExport {
    init {
        require(first<=last && method in methods)
        require(returnClient.isEmpty()==clientName.isEmpty())
    }
    override val section="Бизнес"
    override val filePrefix="Profit"
    override val scope get()=clientName.ifEmpty {"Все покупатели"}
    override val order="По дате"
    override val sorting="Внутри каждой статьи сначала ранние даты. Расходы со знаком минус."
    override val contents get()="Файл содержит имена покупателей, суммы, даты и номера сделок."+
        if(returnClient.isEmpty()) " Включены общие расходы, начисления ИП и личные поступления с описанием." else " Только выбранный покупатель."
    override fun snapshot(a:Analytics):Snapshot {
        if(returnClient.isNotEmpty() && a.sales.clients.none {it.id==returnClient && it.name==clientName})
            throw ImportIssue("Покупатель изменился или недоступен. Выберите его заново.")
        val report=a.report(first,last,method,returnClient)
        val bridge=a.profitBridge(last,method,returnClient,report)
        if(!bridge.reconciled) throw ImportIssue("Статьи расходятся с отчётом. Проверьте операции.")
        val columns=listOf("Дата","Статья","Сумма, ₽","Документ")
        fun money(value:Long?)=value?.let {display(it).replace(',','.')} ?: "Нет полной оценки"
        val caption=first+" — "+last+" · "+scope+" · Прибыль по статьям · "+method+
            (if(bridge.adjustments>0) " · проверить начисления ИП · "+bridge.adjustments else "")
        val totals=TableData("Итоги",columns,listOf(listOf(last,caption,"",""))+
            bridge.results.map {(title,value)->listOf(last,title,money(value),"")})
        val parts=TableData("Статьи",columns,bridge.parts.map {listOf(last,it.title,money(it.amount),"")})
        val buyers=a.sales.data.deals.associate {it.id to it.customer}
        val names=a.sales.clients.associate {it.id to it.name}
        val details=bridge.parts.flatMap {part->
            part.rows.sortedWith(compareBy<Figure> {it.day}.thenBy {it.document}).map {row->
                val label=if(row.origin==ReportOrigin.SALE) names.getValue(buyers.getValue(row.document)) else row.title
                listOf(row.day,part.title+" · "+label,money(row.value),row.document)
            }
        }
        return Snapshot(listOf(totals,parts)+if(details.isEmpty()) emptyList()
            else listOf(TableData("По документам",columns,details)))
    }
}
