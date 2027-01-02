package io.finstock.pilot

import androidx.room.withTransaction
import java.math.BigDecimal
import java.math.RoundingMode

val methods=listOf("По экземпляру","Средняя","FIFO")

internal class CostLayer(var quantity:BigDecimal,var cost:Long?,val source:StockMove) {
    fun take(units:BigDecimal):Long? {
        require(units<=quantity && units.signum()>0)
        val amount=cost?.let {(it.toBigDecimal()*units).divide(quantity,0,RoundingMode.HALF_UP).longValueExact()}
        cost=if(amount==null) null else Math.subtractExact(requireNotNull(cost),amount)
        quantity-=units
        return amount
    }
}
private fun plusKnown(a:Long?,b:Long?)=if(a==null || b==null) null else Math.addExact(a,b)

// Reporting and drill-down take the same rounded amounts from the same queue.
// Keep provenance only for the one movement a user is inspecting.
internal fun ArrayDeque<CostLayer>.addReceipt(method:String,m:StockMove,delta:BigDecimal,price:Long?) {
    if(method==methods[1] && isNotEmpty()) {
        first().quantity+=delta
        first().cost=plusKnown(first().cost,price)
    } else addLast(CostLayer(delta,price,m))
}

internal fun ArrayDeque<CostLayer>.issueCost(qty:BigDecimal,details:MutableList<CostLayer>?=null):Long? {
    var remaining=qty
    var used:Long?=0L
    while(remaining.signum()>0) {
        val layer=first()
        val units=minOf(layer.quantity,remaining)
        val part=layer.take(units)
        details?.add(CostLayer(units,part,layer.source))
        used=plusKnown(used,part)
        if(layer.quantity.signum()==0) removeFirst()
        remaining-=units
    }
    return used
}

data class Evaluation(val movements:Map<String,Long?>,val stockValues:Map<Pair<String,String>,Long?>)
fun SalesState.replay(method:String,end:String,usage:Map<String,List<Usage>>):Evaluation {
    val moves=stock.bySite.filter {it.day<=end}
    val costs=mutableMapOf<String,Long?>()
    val values=mutableMapOf<Pair<String,String>,Long?>()
    val reversed=moves.filter {it.reason=="Отмена выбытия"}.map {it.reference}.toSet()
    val layers=mutableMapOf<Pair<String,String>,ArrayDeque<CostLayer>>()
    val completed=shop.stages.associateBy {it.id}
    val out=shop.outputs.groupBy {it.action}
    val inputs=mutableMapOf<String,MutableList<StockMove>>()
    val newCosts=mutableMapOf<String,Long?>()
    for(m in moves) {
        if(m.action in reversed || m.reason=="Отмена выбытия") continue
        val row=items.getValue(m.item)
        val key=row.variant to m.place
        val queue=layers.getOrPut(key) {ArrayDeque()}
        val delta=number(m.after)-number(m.before)
        val charge=when {
            method==methods.first()->m.amount
            delta.signum()>0->{
                if(m.reason=="Выпуск" && m.reference in completed && row.id !in newCosts) {
                    val stage=completed.getValue(m.reference)
                    val products=out.getValue(stage.id)
                    val result=costsByOutput(stage.direct,usage.getValue(stage.id),inputs.getValue(stage.id),
                        products.map {number(it.weight,12)},products.map {it.direct})
                    products.forEachIndexed {i,r->newCosts[r.item]=result[i]}
                }
                // Transfer in the exact layer amount removed from the source.
                // This includes products whose original recipe was repriced.
                val price=when {
                    m.reason==SITE_IN -> costs.getValue(m.id)
                    row.id in newCosts -> newCosts[row.id]
                    else -> m.amount
                }
                queue.addReceipt(method,m,delta,price)
                price
            }
            else->queue.issueCost(-delta)
        }
        costs[m.id]=charge
        if(m.stageDebit) inputs.getOrPut(m.reference) {mutableListOf()}.add(m.copy(amount=charge))
    }
    // A report only needs the closing value. Folding all open layers after every
    // receipt would visit n*(n+1)/2 entries for n rolls on the same shelf.
    if(method!=methods.first()) for((key,queue) in layers) {
        if(queue.isNotEmpty()) values[key]=queue.fold<CostLayer,Long?>(0L) {a,r->plusKnown(a,r.cost)}
    }
    if(method==methods.first()) {
        stock.on(end).filter {it.quantity.signum()>0}.groupBy {it.item.variant to it.item.place}.forEach {(k,l)->
            values[k]=l.fold<OnHand,Long?>(0L) {a,r->plusKnown(a,r.remainingCost)}
        }
    }
    return Evaluation(costs,values)
}

// IDs belong to their own tables. A payment, deal, tax and stage can share an ID.
enum class ReportOrigin { MONEY, SALE, CURRENT_SALE, TAX, LOSS }

data class Figure(val day:String,val title:String,val value:Long?,val document:String="",val lot:Pair<String,String>?=null,
    val purchaseRole:String="",val settlement:String="",val origin:ReportOrigin=ReportOrigin.MONEY,
    val hours:BigDecimal?=null,val taxBill:String="",val valuation:ValuationPair?=null,val purchaseThrough:String="",
    val materialMove:String="",val stockMove:String="")
fun List<Figure>.sumKnown():Long?=fold<Figure,Long?>(0L) {a,r->plusKnown(a,r.value)}
data class PeriodResult(val earned:List<Figure>,val expected:List<Figure>,val common:List<Figure>,
    val taxes:List<Figure>,val privateIncome:List<Figure>,val revenue:List<Figure>,val hours:BigDecimal,
    val timed:List<Figure>,val inventory:List<Figure>,val adjustments:Int) {
    val gross=earned.sumKnown()
    val before=plusKnown(gross,common.sumKnown()?.let {Math.negateExact(it)})
    val net=plusKnown(before,taxes.sumKnown()?.let {Math.negateExact(it)})
    val personal=plusKnown(net,privateIncome.sumKnown())
    val hourly=earnedPerHour(timed.sumKnown(),hours)
    fun breakdown(afterTax:Boolean,withPersonal:Boolean=false):List<Figure> {
        require(!withPersonal || afterTax)
        fun expense(x:Figure,kind:String)=x.copy(title=kind+" · "+x.title,value=x.value?.let {Math.negateExact(it)})
        return buildList {
            addAll(earned)
            common.forEach {add(expense(it,"Расход"))}
            if(afterTax) taxes.forEach {add(expense(it,"Налог ИП"))}
            if(withPersonal) privateIncome.forEach {add(it.copy(title="Личный доход · "+it.title))}
        }
    }
    val noTime=earned.size-timed.size
}

// Time here is recorded on work dates, independently of the recognition date of each deal.
data class PeriodWork(val minutes:Long,val untimed:Int,val before:Long?,val net:Long?,val goal:Long?,
                      val entries:List<WorkLog> = emptyList()) {
    val duration get()=(minutes/60).toString()+" ч "+(minutes%60)+" мин"
    val difference:Long? get() {
        val actual=net ?: return null
        val target=goal ?: return null
        return runCatching {Math.subtractExact(actual,target)}.getOrNull()
    }
}

fun Analytics.periodWork(first:String,last:String,result:PeriodResult):PeriodWork {
    val logs=sales.shop.times.filter {it.day in first..last}
    val minutes=logs.sumOf {it.minutes?.toLong() ?: 0L}
    fun perHour(value:Long?)=if(value==null || minutes==0L) null else
        runCatching {(value.toBigDecimal()*60.toBigDecimal()).divide(minutes.toBigDecimal(),0,RoundingMode.HALF_UP).longValueExact()}.getOrNull()
    return PeriodWork(minutes,logs.count {it.minutes==null},perHour(result.before),perHour(result.net),sales.shop.goal,logs)
}

data class Analytics(val sales:SalesState,val tax:Taxes,val usage:Map<String,List<Usage>>) {
    val book=sales.trade.book
    val allocated=sales.trade.data.links.map {it.document}.toSet()+tax.payments.map {it.document}
    internal val places by lazy {sales.stock.places.associateBy {it.id}}
    val carrierDues by lazy {
        carrierClosing("9999-12-31").due.map {it.copy(origin=ReportOrigin.CURRENT_SALE)}
    }
    val buyerAdvances by lazy {
        val applied=sales.data.credits.groupingBy {it.document}.fold(0L) {sum,part->Math.addExact(sum,part.amount)}
        sales.receipts.values.mapNotNull {receipt->
            val payment=sales.cash.getValue(receipt.document)
            val value=Math.subtractExact(payment.amount,applied[receipt.document] ?: 0L)
            if(value==0L) null else Figure(payment.revision.day,
                sales.trade.name(receipt.party),value,receipt.document)
        }
    }
    val supplierAdvances by lazy {
        val shares=sales.trade.data.shares.groupBy {it.document}
        sales.trade.data.links.filter {it.role==SUPPLIER_CASH}.mapNotNull {l->
            val remaining=shares[l.document].orEmpty().fold(l.creditRub(sales.cash.getValue(l.document))) {n,part->
                Math.subtractExact(n,part.amount)
            }
            if(remaining==0L) null else Figure(sales.cash.getValue(l.document).revision.day,
                sales.trade.name(l.party)+" · аванс "+l.document.take(8),remaining,l.document)
        }
    }
    val supplierDues by lazy {
        val trade=sales.trade.data
        val paid=trade.links.groupBy {it.bill to it.role}
        val assigned=trade.shares.groupBy {it.bill to it.role}
        trade.latest.flatMap {h->
            val invoice=trade.invoice(h)
            listOf("Товар","Доставка").mapNotNull {k->
                val credit=assigned[h.id to k].orEmpty().fold(0L) {n,part->Math.addExact(n,part.amount)}
                val total=paid[h.id to k].orEmpty().fold(credit) {n,l->
                    Math.addExact(n,l.creditRub(sales.cash.getValue(l.document)))
                }
                val due=Math.subtractExact(invoice.amount(k),total)
                if(due==0L) null else Figure(h.day,sales.trade.name(if(k=="Товар") h.supplier else h.carrier)+" · "+k,
                    due,h.id,purchaseRole=k)
            }
        }
    }
    val results by lazy {sales.data.deals.associate {it.id to sales.result(it)}}
    internal val purchaseIndex by lazy {sales.trade.data.latest.associateBy {it.id}}
    internal val receiptLines by lazy {
        sales.trade.data.lines.asSequence().filter {purchaseIndex[it.bill]?.version==it.version}
            .associateBy {it.bill+"/"+it.position}
    }
    internal val stageReceipts by lazy {sales.stock.moves.filter {it.reason=="Выпуск"}.groupBy {it.reference}}
    internal val primaryInputs by lazy {
        sales.shop.plans.filter {it.role==INPUT}.groupBy {it.batch to it.stage}
            .mapValues {(_,rows)->rows.minBy {it.position}.variant}
    }
    internal val stageProducts by lazy {sales.shop.outputs.groupBy {it.action}}
    internal val stageHours by lazy {sales.shop.times.groupBy {it.reference}}
    internal val stageDebits by lazy {sales.stock.moves.filter {it.stageDebit}.groupBy {it.reference}}
    val shipments by lazy {sales.data.transfers.groupBy {it.deal}}
    // An Analytics value is an immutable database snapshot. Keep only the last
    // closing date and at most one replay per method. A new snapshot (or copy)
    // has its own cache, including after corrections to historical receipts.
    private val valuations=mutableMapOf<String,Evaluation>()
    private var closingDay:String?=null
    internal fun closing(method:String,last:String):Evaluation = synchronized(valuations) {
        require(method in methods)
        if(closingDay!=last) {
            valuations.clear()
            closingDay=last
        }
        valuations.getOrPut(method) {sales.replay(method,last,usage)}
    }

    private val periodDeals by lazy {DealPeriodIndex(sales.data.deals,results)}

    fun report(first:String,last:String,method:String,client:String=""):PeriodResult {
        require(first<=last && method in methods)
        val range=first..last
        val e=closing(method,last)
        val earned=mutableListOf<Figure>()
        val timed=mutableListOf<Figure>()
        val revenue=mutableListOf<Figure>()
        val expected=mutableListOf<Figure>()
        val common=mutableListOf<Figure>()
        val personal=mutableListOf<Figure>()
        // All recognized sales in the same period share the same production snapshot.
        val productionTime by lazy(LazyThreadSafetyMode.NONE) {sales.minutesThrough(last)}
        var hours=BigDecimal.ZERO
        for(d in periodDeals.select(first,last,client)) {
            val r=results.getValue(d.id)
            val date=r.fulfilled ?: continue
            if(date>last) continue
            val profit=if(method==methods.first()) r.expected else
                dealMargin(d,r.total,dealMoves(d.id,last),e)
            val title=sales.trade.name(d.customer)+" · "+d.service.ifBlank {"Продажа"}+" · "+d.id.take(6)
            val whenPaid=r.recognized
            if(whenPaid==null || whenPaid>last) {
                if(date in range) expected.add(Figure(date,title,profit,d.id,origin=ReportOrigin.SALE))
            } else if(whenPaid in range) {
                val effort=sales.hoursThrough(d.id,last,productionTime)
                val figure=Figure(whenPaid,title,profit,d.id,origin=ReportOrigin.SALE,hours=effort)
                earned.add(figure)
                revenue.add(figure.copy(value=r.total))
                if(effort!=null) {timed.add(figure);hours+=effort}
            }
        }
        if(client.isBlank()) for(row in book.inPeriod(range)) {
            val rev=row.revision
            if(rev.document in allocated) continue
            val cost=book.valuation.costs.getValue(rev.document)
            val figure=Figure(rev.day,rev.label+" · "+rev.title,cost.rub,rev.document)
            if(rev.business && rev.kind==0) common.add(figure)
            if(rev.business && row.fee>0) common.add(figure.copy(title="Комиссия",value=cost.fee))
            if(!rev.business && rev.kind==1) personal.add(figure)
        }
        // Only a confirmed zero-output stage is a separate expense. Ordinary
        // scrap is already in the cost carried forward by the usable outputs.
        if(client.isBlank()) for(c in sales.shop.stages.filter {it.totalLoss && it.day in range}) {
            common.add(confirmedLoss(c,e))
        }
        val bills=tax.latest.filter {client.isBlank() && it.business && it.end in range}
        val obligations=bills.map {Figure(it.end,it.name,it.total,it.id,origin=ReportOrigin.TAX)}
        val inventory=e.stockValues.map { (key,value)->
            Figure(last,sales.trade.item(key.first).name+" · "+places.getValue(key.second).name,value,lot=key)
        }
        return PeriodResult(earned,expected,common,obligations,personal,revenue,hours,timed,inventory,
            bills.count { !it.confirmed || tax.stale(it) })
    }
}
suspend fun PilotDb.analytics()=withTransaction {
    val sales=salesState()
    Analytics(sales,taxesFor(sales.trade.book),workshopDao().allUsage().groupBy {it.action})
}

data class ClientFigures(val name:String,val quantities:Map<String,BigDecimal>,val delivered:List<Figure>,
    val received:List<Figure>,val open:List<Figure>,val recognized:List<Figure>,val advances:List<Figure>,
    val carried:List<Figure> = emptyList())

internal data class CustomerActivity(val party:Party,val figures:ClientFigures)

fun Analytics.clientsFor(range:ClosedRange<String>,client:String,group:String,revenue:List<Figure>):List<ClientFigures> =
    clientActivity(range,client,revenue).summarizeCustomers(group)

// Valuation follows the quantity dispatched, regardless of payment. Take the
// difference of cumulative rounded totals so partial dispatches conserve cents.
internal fun Analytics.clientActivity(range:ClosedRange<String>,client:String,revenue:List<Figure>,
                                      closing:CustomerClosing=customerClosing(range.endInclusive,client)):List<CustomerActivity> =
    sales.customerActivity(range,client,revenue,closing)

internal fun SalesState.customerActivity(range:ClosedRange<String>,client:String,revenue:List<Figure>,
                                        closing:CustomerClosing=closingFor(range.endInclusive,client)):List<CustomerActivity> {
    val sales=this
    val accounts=sales.historyClients.filter {client.isBlank() || it.id==client}
    val details=accounts.associateBy {it.id}
    val deals=sales.data.deals.filter {it.customer in details}.associateBy {it.id}
    val parts=sales.data.delivered.groupBy {it.delivery}
    val lines=sales.data.lines.associateBy {it.deal to it.variant}
    val previous=mutableMapOf<Pair<String,String>,BigDecimal>()
    val dispatch=mutableMapOf<String,MutableList<Figure>>()
    val counts=mutableMapOf<String,MutableMap<String,BigDecimal>>()
    val income=mutableMapOf<String,MutableList<Figure>>()
    // Group by immutable identifiers. Deal and cash document IDs belong to different tables.
    // Keep opening balances out of deals and revenue. Resolve once per report, including
    // customers without a current sale. Only the closing quantity is needed, not cash lines.
    val end=range.endInclusive
    val carried=if(trade.book.wallets.any {it.isTradeOpening && it.since<=end})
        trade.book.walletPeriods(end..end,emptyList()).tradeDues(true,client)
            .groupBy {TradeKey.parse(it.settlement).party}
        else emptyMap()
    val debt=closing.due.groupBy {deals.getValue(it.document).customer}
    val credit=closing.advances.groupBy {sales.receipts.getValue(it.document).party}
    val recognized=revenue.groupBy {deals[it.document]?.customer}
    for(h in sales.data.transfers.asReversed().sortedBy {it.day}) {
        if(h.day>range.endInclusive) break
        val d=deals[h.deal] ?: continue
        val rows=parts[h.id].orEmpty()
        var charge=0L
        for(item in rows) {
            val key=d.id to item.variant
            val order=lines.getValue(key)
            val qty=number(item.quantity)
            val before=previous[key] ?: BigDecimal.ZERO
            val after=before+qty
            previous[key]=after
            if(h.day !in range) continue
            val delta=order.copy(quantity=after.label()).total()-order.copy(quantity=before.label()).total()
            charge=Math.addExact(charge,delta)
            val byUnit=counts.getOrPut(d.customer) {mutableMapOf()}
            byUnit[item.unit]=(byUnit[item.unit] ?: BigDecimal.ZERO)+qty
        }
        if(h.day in range) {
            val label=details.getValue(d.customer).name+" · "+d.service.ifBlank {"Отгрузка"}+" · "+h.id.take(6)
            dispatch.getOrPut(d.customer) {mutableListOf()}.add(Figure(h.day,label,charge,d.id,origin=ReportOrigin.SALE))
        }
    }
    for(link in sales.receipts.values) {
        val party=details[link.party] ?: continue
        val cash=sales.cash.getValue(link.document)
        if(cash.revision.day in range) income.getOrPut(party.id) {mutableListOf()}.add(
            Figure(cash.revision.day,party.name,cash.amount,link.document))
    }
    return accounts.map {p->
        val name=listOf(p.name,p.city,p.channel).filter {it.isNotBlank()}.joinToString(" · ")
        CustomerActivity(p,ClientFigures(name,counts[p.id].orEmpty(),dispatch[p.id].orEmpty(),income[p.id].orEmpty(),
            debt[p.id].orEmpty(),recognized[p.id].orEmpty(),credit[p.id].orEmpty(),carried[p.id].orEmpty()))
    }
}

// Reuse the same as-of balances and cumulative shipment rounding across all three sheets.
internal fun List<CustomerActivity>.summarizeCustomers(group:String):List<ClientFigures> {
    if(group=="Клиент") return map {it.figures}
    require(group=="Город" || group=="Канал")
    return groupBy {
        if(group=="Город") it.party.city.trim().ifBlank {"Без города"}
        else it.party.channel.trim().ifBlank {"Без канала"}
    }.map { (key,members)->
        val unitTotals=mutableMapOf<String,BigDecimal>()
        for(m in members) for((unit,q) in m.figures.quantities)
            unitTotals[unit]=(unitTotals[unit] ?: BigDecimal.ZERO)+q
        ClientFigures(key,unitTotals,members.flatMap {it.figures.delivered},members.flatMap {it.figures.received},
            members.flatMap {it.figures.open},members.flatMap {it.figures.recognized},members.flatMap {it.figures.advances},
            members.flatMap {it.figures.carried})
    }
}

data class WorkResult(val name:String,val earned:List<Figure>,val timed:List<Figure>,val hours:BigDecimal) {
    val hourly=earnedPerHour(timed.sumKnown(),hours)
    val noTime=earned.size-timed.size
}

fun Analytics.compareWork(result:PeriodResult,by:String):List<WorkResult> {
    val deals=sales.data.deals.associateBy {it.id}
    val orders=sales.data.orders.associateBy {it.id}
    val products=sales.stock.catalog.variants.associateBy {it.id}
    val transfers=sales.data.transfers.associate {it.id to it.deal}
    val sources=sales.stock.moves.filter {it.reason==SHIP && it.handoverDebit}.groupBy {transfers[it.reference]}
    fun key(d:Deal):String=when(by) {
        "Заказ"->if(d.orderId.isBlank()) "Вне заказов" else d.orderId
        "Товар или услуга"->when {
            d.service.isNotBlank()->"Услуга · "+d.service
            sales.sold(d.id).size!=1->"Несколько товаров"
            else->"Товар · "+products.getValue(sales.sold(d.id).single().variant).name
        }
        else->if(d.service.isNotBlank()) "Услуги" else {
            val kinds=sources[d.id].orEmpty().map {sales.items.getValue(it.item).source}.toSet()
            when {
                kinds==setOf("Выпуск")->"Собственное производство"
                kinds==setOf(RECEIPT)->"Перепродажа"
                kinds==setOf(START_STOCK)->"Из начальных остатков"
                else->"Смешанные партии"
            }
        }
    }
    return result.earned.groupBy {key(deals.getValue(it.document))}.map { (group,lines)->
        val timed=lines.filter {it.hours!=null}
        val total=timed.fold(BigDecimal.ZERO) {sum,f->sum+requireNotNull(f.hours)}
        val order=if(by=="Заказ") orders[group] else null
        val name=order?.let {sales.trade.name(it.customer)+" · "+dateLabel(it.day)+" · "+group.take(6)} ?: group
        WorkResult(name,lines,timed,total)
    }.sortedBy {it.name}
}

data class ValuationPair(val original:Long?,val selected:Long?) {
    fun label(method:String)=methods.first()+" · "+rubles(original)+" → "+method+" · "+rubles(selected)
}

data class CostComparison(val actual:PeriodResult,val chosen:PeriodResult) {
    private fun difference(x:Long?,base:Long?)=if(x==null || base==null) null else Math.subtractExact(x,base)
    val resultDelta=difference(chosen.gross,actual.gross)
    val expectedDelta=difference(chosen.expected.sumKnown(),actual.expected.sumKnown())
    val inventoryDelta=difference(chosen.inventory.sumKnown(),actual.inventory.sumKnown())
    val beforeDelta=difference(chosen.before,actual.before)
    // The two reports share a snapshot. Sales and expenses keep their source order
    // (a cash document can have a separate fee). The inventory layer order can differ.
    private fun contrast(base:Figure,row:Figure):Figure {
        check(base.copy(value=row.value)==row)
        return row.copy(value=difference(row.value,base.value),valuation=ValuationPair(base.value,row.value))
    }
    private fun ordered(base:List<Figure>,rows:List<Figure>):List<Figure> {
        check(base.size==rows.size)
        return rows.mapIndexed {index,row->contrast(base[index],row)}
    }
    fun saleChanges()=ordered(actual.earned,chosen.earned)
    fun expectedChanges()=ordered(actual.expected,chosen.expected)
    fun beforeChanges()=ordered(actual.breakdown(false),chosen.breakdown(false))
    fun stockChanges():List<Figure> {
        val byLot=actual.inventory.associateBy {requireNotNull(it.lot)}
        check(byLot.size==actual.inventory.size && byLot.size==chosen.inventory.size)
        return chosen.inventory.map {contrast(byLot.getValue(requireNotNull(it.lot)),it)}
    }

    val missing=buildList {
        fun collect(kind:String,rows:List<Figure>) {
            for(row in rows) if(row.value==null) add(row.copy(title=kind+" · "+row.title))
        }
        collect("Сделки",chosen.earned)
        collect("Ожидается",chosen.expected)
        collect("Общие расходы",chosen.common)
        collect("Остатки",chosen.inventory)
        collect("Личные доходы",chosen.privateIncome)
    }
}
fun Analytics.comparison(first:String,last:String,method:String,client:String="",selected:PeriodResult=report(first,last,method,client))=
    CostComparison(if(method==methods.first()) selected else report(first,last,methods.first(),client),selected)

// A transfer is one document with two independent cash movements. Fees are
// expenses, including when a second card is used to pay the first one.
internal data class CashLine(val kind:Int,val wallet:Wallet,val category:String,val tags:String,val figure:Figure,
                             val business:Boolean=false,val path:List<CashBranch> = emptyList()) {
    fun groupByName(by:String):List<String> = when(by) {
        "Метка"->splitTags(tags).map {name->
            // Quote reserved names, including user-entered quoted strings.
            if(name.equals("Без меток",true) || name.startsWith("«")) "«"+name+"»" else name
        }.ifEmpty {listOf("Без меток")}
        "День"->listOf(figure.day)
        "Месяц"->listOf(figure.day.take(7))
        "Кошелёк"->listOf(wallet.name)
        else->listOf(category)
    }
    fun signed()=if(kind==0 || kind==2) figure.copy(value=figure.value?.let {Math.negateExact(it)}) else figure
}

internal fun Ledger.cashLines(range:ClosedRange<String>):List<CashLine> {
    val accounts=wallets.associateBy {it.id}
    val directory=Directory(categories)
    val nodes=mutableMapOf<String,CashBranch>()
    val paths=mutableMapOf<String,List<CashBranch>>()
    fun branch(id:String)=paths.getOrPut(id) {
        directory.branch(id).map {c->
            nodes.getOrPut(c.id) {CashBranch(c.id,c.kind,directory.path(c.id))}
        }
    }
    return buildList {
        for(p in inPeriod(range)) {
            val r=p.revision
            val cost=valuation.costs.getValue(r.document)
            val source=accounts.getValue(p.wallet)
            fun leg(kind:Int,w:Wallet,label:String,amount:Long,rub:Long?,peer:String="",path:List<CashBranch> = emptyList()) {
                val description=listOf(label,r.title,w.name,display(amount)+" "+w.currency,peer)
                    .filter {it.isNotBlank()}.joinToString(" · ")
                add(CashLine(kind,w,label,r.tags,Figure(r.day,description,rub,r.document),r.business,path))
            }
            if(r.kind==2) {
                val other=accounts.getValue(requireNotNull(p.target))
                val received=requireNotNull(p.received)
                leg(2,source,"Перевод со счёта",-p.amount,cost.rub,"на "+other.name)
                leg(3,other,"Зачисление перевода",received,if(other.currency=="RUB") received else cost.rub,"из "+source.name)
            } else {
                // Keep the posted label in the journal. Like history search, reports
                // follow the current parent and name, even for a hidden category.
                val path=r.categoryId?.let(::branch).orEmpty()
                leg(r.kind,source,path.lastOrNull()?.path ?: r.label,kotlin.math.abs(p.amount),cost.rub,path=path)
            }
            if(p.fee>0) leg(0,source,"Комиссия",p.fee,cost.fee)
        }
    }
}

internal data class WalletPeriod(
    val wallet:Wallet,val day:String,val start:CurrencyState,val end:CurrencyState,
    val entries:List<CashLine>
) {
    val name=wallet.name+" · "+wallet.currency+(if(wallet.archived) " · в архиве" else "")
    fun balance()=Figure(day,name+" · "+display(end.quantity)+" "+wallet.currency,end.rub)
    fun changes()=entries.map {it.signed()}
    fun explain(from:String):List<Figure> {
        val opening=Figure(maxOf(wallet.since,from),
            "До операций · "+wallet.name+" · "+display(start.quantity)+" "+wallet.currency,start.rub)
        return listOf(opening)+changes()
    }
}

// FinancePM creates one settlement account per confirmed loan. Its balance
// is a claim or a liability, never a cash wallet. Use its immutable ID,
// since an owner can rename an account or archive it after the period.
internal fun List<WalletPeriod>.moneyAccounts()=filterNot {it.wallet.isLoanSettlement}
internal fun List<WalletPeriod>.loanAccounts()=filter {it.wallet.isLoanSettlement && !it.wallet.isTradeOpening}
internal fun List<WalletPeriod>.loanDues(lent:Boolean):List<Figure> =
    loanAccounts().mapNotNull {p->
        val amount=p.end.quantity
        if(amount==0L || (amount>0L)!=lent) null else
            Figure(p.day,p.wallet.name,if(lent) amount else Math.negateExact(amount),settlement=p.wallet.id)
    }

// Use the original transaction order, including for different exchanges on the same day.
// The first balance is after any opening amount and before the first movement of the period.
internal fun Ledger.walletPeriods(range:ClosedRange<String>,lines:List<CashLine> = cashLines(range)):List<WalletPeriod> {
    if(!orderedDays) return fullWalletPeriods(range,lines)
    val byId=lines.groupBy {it.wallet.id}
    return wallets.filter {it.since<=range.endInclusive}.map {w->
        WalletPeriod(w,range.endInclusive,valuation.atDate(w,range.start,false),
            valuation.atDate(w,range.endInclusive,true),byId[w.id].orEmpty())
    }
}

internal fun Ledger.fullWalletPeriods(range:ClosedRange<String>,lines:List<CashLine>):List<WalletPeriod> {
    val byId=lines.groupBy {it.wallet.id}
    val visible=wallets.filter {it.since<=range.endInclusive}
    val before=Valuation(wallets,live.filter {it.revision.day<range.start}).state
    val after=Valuation(wallets,live.filter {it.revision.day<=range.endInclusive}).state
    return visible.map {w->
        WalletPeriod(w,range.endInclusive,before.getValue(w.id),after.getValue(w.id),byId[w.id].orEmpty())
    }
}

// Keep only the groups of the current selection. The same document can be
// visible under two distinct tags but contributes once to the account total.
internal typealias CashGroups=Map<Int,List<Pair<String,List<Figure>>>>
internal fun groupCash(wallets:List<WalletPeriod>,group:String):CashGroups =
    groupCashLines(wallets.flatMap {it.entries},group)

internal fun groupCashLines(lines:List<CashLine>,group:String):CashGroups {
    val result=mutableMapOf<Int,MutableMap<String,MutableList<Figure>>>()
    val tags=java.util.TreeMap<String,String>(String.CASE_INSENSITIVE_ORDER)
    for(line in lines.sortedByDescending {it.figure.day}) {
        val section=result.getOrPut(line.kind) {linkedMapOf()}
        val names=line.groupByName(group)
        val keys=if(group=="Метка") names.map {name->tags.getOrPut(name) {name}} else names
        for(key in keys.distinct()) section.getOrPut(key) {mutableListOf()}.add(line.figure)
    }
    return result.mapValues {it.value.toList()}
}

internal data class CustomerClosing(val due:List<Figure>,val advances:List<Figure>,val hasSources:Boolean)

// The allocation table records amounts but has no posting date of its own.
// Apply today's links only when both their receipt and deal exist at the cutoff.
// Earlier receipts for later deals remain advances. Never net across documents.
internal fun Analytics.customerClosing(end:String,client:String=""):CustomerClosing=sales.closingFor(end,client)

internal fun SalesState.closingFor(end:String,client:String):CustomerClosing {
    val sales=this
    val names=sales.trade.data.directory.associate {it.id to it.name}
    val deals=sales.data.deals.filter {it.day<=end && (client.isBlank() || it.customer==client)}.associateBy {it.id}
    val receipts=sales.receipts.filter { (id,link)->
        (client.isBlank() || link.party==client) && sales.cash.getValue(id).revision.day<=end
    }
    val paid=mutableMapOf<String,Long>()
    val applied=mutableMapOf<String,Long>()
    for(part in sales.data.credits) {
        val d=deals[part.deal] ?: continue
        val receipt=receipts[part.document] ?: continue
        check(receipt.party==d.customer)
        paid[d.id]=Math.addExact(paid[d.id] ?: 0L,part.amount)
        applied[part.document]=Math.addExact(applied[part.document] ?: 0L,part.amount)
    }
    val due=deals.values.mapNotNull {d->
        val total=sales.dealTotal(d)
        val amount=Math.subtractExact(total,paid[d.id] ?: 0L)
        if(amount==0L) null else Figure(d.day,names.getValue(d.customer)+" · "+d.service.ifBlank {"Продажа"}+
            " · "+d.id.take(6),amount,d.id,origin=ReportOrigin.SALE)
    }
    val advances=receipts.mapNotNull { (id,link)->
        val receipt=sales.cash.getValue(id)
        val used=applied[id] ?: 0L
        val remaining=Math.subtractExact(receipt.amount,used)
        if(remaining==0L) null else Figure(receipt.revision.day,names.getValue(link.party)+" · получено "+
            rubles(receipt.amount)+" · зачтено "+rubles(used),remaining,id)
    }
    return CustomerClosing(due,advances,deals.isNotEmpty() || receipts.isNotEmpty())
}

internal data class SupplierClosing(val due:List<Figure>,val advances:List<Figure>,val hasSources:Boolean,
                                    val inbound:InboundFreight=InboundFreight())

// A direct payment can precede the invoice. A shared payment can cover both
// goods and freight on several invoices, each received on a different day.
internal fun Analytics.supplierClosing(end:String):SupplierClosing =
    sales.trade.supplierClosing(end,sales.cash)

internal fun TradeState.supplierClosing(end:String,cash:Map<String,Posted>):SupplierClosing {
    val trade=data
    val names=trade.directory.associate {it.id to it.name}
    val headers=trade.latest.filter {it.day<=end}.associateBy {it.id}
    val links=trade.links.filter {link->
        (link.role==SUPPLIER_CASH || link.role=="Товар" || link.role=="Доставка") &&
            cash.getValue(link.document).revision.day<=end
    }.associateBy {it.document}
    val paid=mutableMapOf<Pair<String,String>,Long>()
    val used=mutableMapOf<String,Long>()
    val freightPayments=mutableListOf<Figure>()
    fun applyPart(document:String,bill:String,role:String,amount:Long) {
        if(bill !in headers || document !in links) return
        if(role=="Доставка") {
            val link=links.getValue(document)
            val payment=cash.getValue(document)
            val label=if(link.role==SUPPLIER_CASH) "Из аванса" else payment.revision.label
            freightPayments.add(Figure(payment.revision.day,
                names.getValue(link.party)+" · "+label+" · накладная "+bill,amount,document))
        }
        val key=bill to role
        paid[key]=Math.addExact(paid[key] ?: 0L,amount)
        used[document]=Math.addExact(used[document] ?: 0L,amount)
    }
    for(link in links.values) if(link.role!=SUPPLIER_CASH) {
        applyPart(link.document,link.bill,link.role,link.creditRub(cash.getValue(link.document)))
    }
    for(part in trade.shares) applyPart(part.document,part.bill,part.role,part.amount)
    val due=headers.values.flatMap {h->
        val invoice=trade.invoice(h)
        listOf("Товар","Доставка").mapNotNull {role->
            val left=Math.subtractExact(invoice.amount(role),paid[h.id to role] ?: 0L)
            if(left==0L) return@mapNotNull null
            val party=if(role=="Товар") h.supplier else requireNotNull(h.carrier)
            Figure(h.day,names.getValue(party)+" · "+role+" · "+h.id.take(8),left,h.id,
                purchaseRole=role,purchaseThrough=end)
        }
    }
    val advances=links.values.mapNotNull {link->
        val debit=cash.getValue(link.document)
        val total=link.creditRub(debit)
        val applied=used[link.document] ?: 0L
        val left=Math.subtractExact(total,applied)
        if(left==0L) null else Figure(debit.revision.day,names.getValue(link.party)+
            " · перечислено "+rubles(total)+" · зачтено "+rubles(applied),left,link.document)
    }
    val freightBills=mutableListOf<Figure>()
    val pendingWeight=mutableListOf<Figure>()
    for(h in headers.values) {
        if(h.freight<=0L) continue
        val carrier=names.getValue(requireNotNull(h.carrier))
        val figure=Figure(h.day,carrier+" · до склада · "+h.id.take(8),h.freight,h.id,
            purchaseRole="Доставка",purchaseThrough=end)
        freightBills.add(figure)
        if(trade.invoice(h).lines.any {it.shipping==null}) pendingWeight.add(figure)
    }
    return SupplierClosing(due,advances,headers.isNotEmpty() || links.isNotEmpty(),
        InboundFreight(freightBills,freightPayments,due.filter {it.purchaseRole=="Доставка"},pendingWeight))
}

internal data class CarrierClosing(
    val charges:List<Figure>,val applied:List<Figure>,val due:List<Figure>,
    val prepaid:List<Figure>,val compensation:List<Figure>
) {
    val hasSources get()=charges.isNotEmpty() || prepaid.isNotEmpty()
    fun ownCharges():List<Figure> {
        val refunds=compensation.associate {it.document to requireNotNull(it.value)}
        return charges.map {it.copy(value=Math.subtractExact(requireNotNull(it.value),refunds[it.document] ?: 0L))}
    }
    fun totals()=listOf(
        "Стоимость отправок ИП" to charges,
        "Зачтено перевозчикам" to applied,
        "Осталось перевозчикам" to due,
        "Предоплата будущих отправок" to prepaid,
        "Возмещение по договорённости" to compensation)
}

// Settlement is per deal. A receipt from the buyer never settles the carrier.
// An expense linked to a later deal is visible before that deal as a prepayment.
internal fun Analytics.carrierClosing(end:String,client:String=""):CarrierClosing {
    val names=sales.trade.data.directory.associate {it.id to it.name}
    val deals=sales.data.deals.filter {it.shipping>0 && (client.isEmpty() || it.customer==client)}.associateBy {it.id}
    val charges=mutableListOf<Figure>()
    val applied=mutableListOf<Figure>()
    val due=mutableListOf<Figure>()
    val prepaid=mutableListOf<Figure>()
    val compensation=mutableListOf<Figure>()
    val paid=mutableMapOf<String,Long>()
    fun label(d:Deal)=d.carrier.ifBlank {"Перевозчик"}+" · "+names.getValue(d.customer)+" · "+d.id.take(8)
    for(link in sales.trade.data.links) {
        if(link.role!=OUTBOUND_FREIGHT) continue
        val d=deals[link.bill] ?: continue
        val cash=sales.cash.getValue(link.document)
        if(cash.revision.day>end) continue
        val amount=Math.negateExact(cash.amount)
        val payment=Figure(cash.revision.day,label(d),amount,link.document)
        if(d.day>end) prepaid.add(payment)
        else {
            applied.add(payment)
            paid[d.id]=Math.addExact(paid[d.id] ?: 0L,amount)
        }
    }
    for(d in deals.values) {
        if(d.day>end) continue
        val charge=Figure(d.day,label(d),d.shipping,d.id,origin=ReportOrigin.SALE)
        charges.add(charge)
        val left=Math.subtractExact(d.shipping,paid[d.id] ?: 0L)
        if(left!=0L) due.add(charge.copy(value=left))
        if(d.compensation>0) compensation.add(charge.copy(value=d.compensation))
    }
    return CarrierClosing(charges,applied,due,prepaid,compensation)
}
