package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal

internal const val STOCK_ROUTES="Перемещения запасов"
internal data class StockRoute(val source:String,val row:Figure)

internal data class StockTurnover(val incoming:List<Figure>,val outgoing:List<Figure>,
    val arrivals:List<Figure> = emptyList(),val departures:List<Figure> = emptyList(),
    val routes:List<StockRoute> = emptyList())

// Use the same immutable snapshot and the same cancellation rules as the totals.
// An absent movement was reversed. A present null means the cost is unknown.
internal fun Analytics.stockTurnover(first:String,last:String,method:String):StockTurnover {
    require(first<=last)
    val amounts=closing(method,last).movements
    val incoming=mutableListOf<Figure>()
    val outgoing=mutableListOf<Figure>()
    val arrivals=mutableListOf<Figure>()
    val departures=mutableListOf<Figure>()
    val routes=mutableListOf<StockRoute>()
    val labels=mutableMapOf<String,Pair<String,String>>()
    for(m in sales.stock.bySite) {
        if(m.day !in first..last || m.id !in amounts) continue
        val item=sales.items.getValue(m.item)
        val (name,unit)=labels.getOrPut(item.variant) {
            val v=sales.trade.item(item.variant)
            v.name to sales.stock.catalog.typeOf(v).unit
        }
        val delta=number(m.after)-number(m.before)
        val adding=delta.signum()>0
        val title=name+" · "+places.getValue(m.place).name+" · "+m.reasonLabel+" · "+delta.abs().label()+" "+unit+
            (if(item.batch.isBlank()) "" else " · "+item.batch)+" · "+item.id+
            (if(m.standaloneIssue && m.reference.isNotBlank()) " · Основание · "+m.reference else "")
        val amount=amounts[m.id]?.let {if(adding) it else Math.negateExact(it)}
        val source=if(m.standaloneIssue || m.internalLeg) m.action else m.reference.ifBlank {m.action}
        val line=Figure(m.day,title,amount,source,item.variant to m.place,stockMove=m.id)
        when(m.reason) {
            SITE_IN -> {
                arrivals.add(line)
                // One row per physical unit, even when both sites are in scope.
                // Use the receiving leg's valuation, not the zero ledger charge.
                val route=routeName(m)
                val summary=route+" · "+name+" · "+delta.label()+" "+unit+
                    (if(item.batch.isBlank()) "" else " · "+item.batch)+" · "+item.id+
                    " · по экземпляру "+rubles(m.amount)
                routes.add(StockRoute(m.fromPlace,line.copy(title=summary)))
            }
            SITE_OUT -> departures.add(line)
            else -> if(adding) incoming.add(line) else outgoing.add(line)
        }
    }
    return StockTurnover(incoming,outgoing,arrivals,departures,routes)
}

internal fun Analytics.routeName(arrival:StockMove):String {
    require(arrival.reason==SITE_IN || arrival.reason==RELOCATE)
    return places.getValue(arrival.fromPlace).name+" → "+places.getValue(arrival.place).name
}

internal data class StockBasis(val source:StockMove,val quantity:BigDecimal,val amount:Long?,
                               val bill:PurchaseOrigin?)
internal data class StockProof(val event:StockMove?,val physical:StockMove?,val bill:PurchaseOrigin?,
                              val fifo:List<StockBasis>,val pooledQuantity:BigDecimal?,val pooledAmount:Long?,
                              val unit:String)

// Replay only this item type at this site. For products made locally, the cached
// receipt cost has already been recomputed from the preceding production stages.
internal fun Analytics.stockProof(row:Figure,method:String):StockProof {
    val key=requireNotNull(row.lot)
    require(row.stockMove.isNotBlank() || method=="FIFO")
    val unit=sales.stock.catalog.typeOf(sales.trade.item(key.first)).unit
    val amounts=closing(method,row.day).movements
    val queue=ArrayDeque<CostLayer>()
    val taken=mutableListOf<CostLayer>()
    fun basis(layer:CostLayer)=StockBasis(layer.source,layer.quantity,layer.cost,
        purchaseOrigin(layer.source,sales.items.getValue(layer.source.item)))
    val selected=if(row.stockMove.isNotBlank())
        sales.stock.bySite.first {it.id==row.stockMove && it.place==key.second && it.day==row.day && it.id in amounts} else null
    val receipt=selected?.let {target->sales.stock.moves.first {it.item==target.item}}
    // A transfer is priced by the dispatching site. Stop at its outgoing
    // leg, before the identical movement ID reappears in the receiving queue.
    val pricingSite=if(selected?.reason==SITE_IN) selected.fromPlace else key.second
    var pooledQuantity:BigDecimal?=null
    var pooledAmount:Long?=null
    for(m in sales.stock.bySite) {
        if(m.day>row.day || m.place!=pricingSite || m.id !in amounts) continue
        val item=sales.items.getValue(m.item)
        if(item.variant!=key.first) continue
        val delta=number(m.after)-number(m.before)
        val focus=m.id==selected?.id
        if(method!=methods.first()) {
            if(delta.signum()>0) queue.addReceipt(method,m,delta,amounts[m.id])
            else {
                if(focus && method==methods[1]) {
                    pooledQuantity=queue.first().quantity
                    pooledAmount=queue.first().cost
                }
                val cost=queue.issueCost(-delta,if(focus && method=="FIFO") taken else null)
                check(cost==amounts[m.id])
            }
        }
        if(focus) break
    }
    val bill=receipt?.let {purchaseOrigin(it,sales.items.getValue(it.item))}
    val fifo=if(selected==null) queue.map(::basis) else taken.map(::basis)
    if(selected!=null) require(receipt!=null)
    return StockProof(selected,receipt,bill,fifo,pooledQuantity,pooledAmount,unit)
}

@Composable
internal fun StockProofDetails(a:Analytics,row:Figure,method:String) {
    val result by rememberLoad<Result<StockProof>>(a,row,method) {
        withContext(Dispatchers.Default) {runCatching {a.stockProof(row,method)}}
    }
    val loaded=result
    if(loaded==null) {LinearProgressIndicator();return}
    val trace=loaded.getOrNull()
    if(trace==null) {
        Text("Не удалось сверить историю остатка. Проверьте движения товара.",color=MaterialTheme.colorScheme.error)
        return
    }
    val unit=trace.unit
    trace.event?.let {m->
        Text("Движение "+m.id,style=MaterialTheme.typography.bodySmall)
        Text((if(m.standaloneIssue) "Номер выбытия · " else "Основание · ")+row.document)
        if(m.reason==SITE_IN) Text("Перенос стоимости · "+a.routeName(m))
        Text("Количество · "+m.before+" → "+m.after+" "+unit)
        Text("Стоимость движения по экземпляру · "+rubles(m.amount))
        val first=requireNotNull(trace.physical)
        Text("Поступление экземпляра · "+dateLabel(first.day)+" · "+first.after+" "+unit+" · "+rubles(first.amount))
        trace.bill?.let {PurchaseSourceText(it,unit)}
        if(m.stageDebit) {
            var show by remember(m.id) {mutableStateOf(false)}
            TextButton({show=!show}) {Text(if(show) "Скрыть историю" else "Проследить расход сырья")}
            if(show) MaterialSource(a,IssueKey(m.reference,m.id),method,row.day)
        }
    }
    trace.pooledQuantity?.let {qty->
        Text("Перед списанием на складе · "+qty.label()+" "+unit+" · "+rubles(trace.pooledAmount))
        Text("Средняя оценка учитывает долю выбывшего количества в этом запасе.")
    }
    if(trace.fifo.isNotEmpty()) {
        Text(if(trace.event==null) "Состав остатка по FIFO" else "Из каких поступлений списана стоимость",
            style=MaterialTheme.typography.titleMedium)
        Text("FIFO учитывает стоимость по порядку поступления. Физические номера могут отличаться.")
        ReportPage(trace.fifo) {part->
            HorizontalDivider()
            Text(dateLabel(part.source.day)+" · "+part.quantity.label()+" "+unit+" · "+rubles(part.amount))
            Text("Экземпляр "+part.source.item,style=MaterialTheme.typography.bodySmall)
            if(part.source.reason==SITE_IN) Text("Перенос стоимости · "+a.routeName(part.source))
            Text("Основание · "+if(part.source.internalLeg) part.source.action else part.source.reference.ifBlank {part.source.action})
            part.bill?.let {PurchaseSourceText(it,unit)}
        }
    }
}
