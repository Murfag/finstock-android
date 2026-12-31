package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun Analytics.dealMoves(id:String,end:String):List<StockMove> =
    shipments[id].orEmpty().filter {it.day<=end}.flatMap {sales.movementsByRef[it.id].orEmpty()}

private fun inventoryCost(moves:List<StockMove>,valuation:Evaluation?):Long? {
    var total=0L
    for(move in moves) {
        val cost=if(valuation==null) move.amount else valuation.movements[move.id]
        total=Math.addExact(total,cost ?: return null)
    }
    return total
}

internal fun dealMargin(d:Deal,total:Long,moves:List<StockMove>,valuation:Evaluation?):Long? {
    val cost=inventoryCost(moves,valuation) ?: return null
    return Math.subtractExact(total,Math.addExact(cost,Math.addExact(d.direct,d.shipping)))
}

private fun Analytics.movementLines(moves:List<StockMove>,valuation:Evaluation?):List<Figure> =
    moves.map {m->
        val item=sales.items.getValue(m.item)
        val v=sales.trade.item(item.variant)
        val unit=sales.stock.catalog.typeOf(v).unit
        val qty=number(m.before)-number(m.after)
        val amount=if(valuation==null) m.amount else valuation.movements[m.id]
        Figure(m.day,v.name+" · "+item.id.take(8)+" · "+qty.label()+" "+unit,amount)
    }

internal fun Analytics.marginEntries(salesRows:List<Figure>,end:String,method:String):List<Figure> {
    if(salesRows.isEmpty()) return emptyList()
    val deals=sales.data.deals.associateBy {it.id}
    val valuation=if(method==methods.first()) null else closing(method,end)
    return salesRows.flatMap {row->
        val d=deals.getValue(row.document)
        val moves=movementLines(dealMoves(d.id,end),valuation)
        buildList {
            for(line in sales.sold(d.id)) {
                val name=d.service.ifBlank {sales.trade.item(line.variant).name}
                add(Figure(row.day,name+" · "+line.quantity+" "+line.unit+" × "+line.price+" ₽",line.total(),d.id))
            }
            if(d.compensation>0) add(Figure(row.day,"Возмещение доставки",d.compensation,d.id))
            for(m in moves) add(Figure(m.day,"Списание · "+method+" · "+m.title,m.value?.let {Math.negateExact(it)},d.id))
            if(d.direct>0) add(Figure(row.day,"Прямые затраты",Math.negateExact(d.direct),d.id))
            if(d.shipping>0) add(Figure(row.day,"Доставка за счёт ИП",Math.negateExact(d.shipping),d.id))
        }
    }
}

internal data class DealDetail(
    val deal:Deal, val result:DealResult, val inventory:Long?, val lines:List<Figure>,
    val payments:List<Figure>, val handovers:List<Handover>, val freight:List<Posted>
)

// Current debts intentionally include the whole ledger. A period report must
// not show a later receipt as payment for a still outstanding sale.
internal fun Analytics.dealDetail(id:String,end:String,method:String):DealDetail {
    require(method in methods)
    val d=sales.data.deals.first {it.id==id}
    val full=results.getValue(id)
    val handovers=shipments[id].orEmpty().filter {it.day<=end}.sortedBy {it.day}
    val moves=dealMoves(id,end)
    val valuation=if(method==methods.first()) null else closing(method,end)
    val lines=movementLines(moves,valuation)
    val payments=sales.data.credits.filter {it.deal==id}.mapNotNull {part->
        val row=sales.cash.getValue(part.document)
        if(row.revision.day>end) null else Figure(row.revision.day,
            book.wallets.first {it.id==row.wallet}.name,part.amount,part.document)
    }.sortedBy {it.day}
    val freight=sales.trade.data.links.filter {it.bill==id && it.role==OUTBOUND_FREIGHT}
        .map {sales.cash.getValue(it.document)}.filter {it.revision.day<=end}.sortedBy {it.revision.day}
    val finished=full.fulfilled?.takeIf {it<=end}
    val state=full.copy(
        paid=requireNotNull(payments.sumKnown()),fulfilled=finished,
        paidOn=full.paidOn?.takeIf {it<=end},recognized=full.recognized?.takeIf {it<=end},
        expected=if(finished==null) null else dealMargin(d,full.total,moves,valuation),
        hours=sales.hoursThrough(id,end)
    )
    return DealDetail(d,state,inventoryCost(moves,valuation),lines,payments,handovers,freight)
}

@Composable
internal fun SaleDetails(a:Analytics,row:Figure,through:String,selected:String) {
    val current=row.origin==ReportOrigin.CURRENT_SALE
    val end=if(current) "9999-12-31" else through
    val method=if(current) methods.first() else selected
    val loaded by rememberLoad<Result<DealDetail>>(a,row,end,method) {
        withContext(Dispatchers.Default) {runCatching {a.dealDetail(row.document,end,method)}}
    }
    if(loaded==null) {LinearProgressIndicator();return}
    val x=loaded?.getOrNull()
    if(x==null) {Text("Не удалось рассчитать сделку. Проверьте движения склада и платежи.");return}
    val d=x.deal
    val result=x.result
    val s=a.sales
    if(d.note.isNotBlank()) Text(d.note)
    Text(if(current) "Текущее состояние по всем записям" else "На "+dateLabel(end))
    DealTime(s,d,result,end)
    Text("Сумма сделки · "+rubles(result.total),style=MaterialTheme.typography.titleMedium)
    ReportPage(s.sold(d.id)) {l->
        Text(d.service.ifBlank {s.trade.item(l.variant).name}+" · "+l.quantity+" "+l.unit+
            " × "+l.price+" ₽ = "+rubles(l.total()))
    }
    Text("Возмещение доставки · "+rubles(d.compensation))
    Text("Зачтено · "+rubles(result.paid)+" · остаток · "+rubles(result.due))
    if(x.payments.isNotEmpty()) ReportPage(x.payments) {p->Text(dateLabel(p.day)+" · "+p.title+" · "+rubles(p.value))}
    if(x.handovers.isNotEmpty()) ReportPage(x.handovers) {h->Text("Исполнение "+dateLabel(h.day)+" · "+h.id.take(8))}
    Text("Списано со склада · "+method+" · "+rubles(x.inventory),style=MaterialTheme.typography.titleMedium)
    if(x.lines.isNotEmpty()) ReportPage(x.lines) {line->Text(dateLabel(line.day)+" · "+line.title+" · "+rubles(line.value))}
    Text("Прямые затраты · "+rubles(d.direct))
    Text("Доставка за счёт ИП · "+rubles(d.shipping))
    if(d.freight>0) {
        Text(d.carrier+" · "+(if(d.clientPays) "оплачивает покупатель" else "оплачивает ИП")+
            " · "+rubles(d.freight)+(d.perKg()?.let {" · "+rubles(it)+"/кг"} ?: ""))
        if(!d.clientPays) {
            val paid=x.freight.fold(0L) {sum,p->Math.subtractExact(sum,p.amount)}
            Text("Перевозчику уплачено · "+rubles(paid)+" · осталось "+rubles(Math.subtractExact(d.shipping,paid)))
            Text("Затраты ИП с учётом договорённости · "+rubles(Math.subtractExact(d.shipping,d.compensation)))
        }
        if(x.freight.isNotEmpty()) ReportPage(x.freight) {p->
            Text(dateLabel(p.revision.day)+" · "+a.book.wallets.first {it.id==p.wallet}.name+" · "+rubles(p.amount))
        }
    }
    if(x.inventory==null) Text("Есть списания без стоимости. Результат неизвестен.")
    when {
        result.fulfilled==null->Text("Исполнение ещё не завершено. Прибыль не признана.")
        result.recognized==null->Text("Ожидаемый результат · "+rubles(result.expected))
        else->Text("Признано "+dateLabel(result.recognized)+" · "+rubles(result.earned),
            style=MaterialTheme.typography.titleMedium)
    }
    Text("Общие расходы и налоги учитываются отдельно в отчёте за период.")
}
