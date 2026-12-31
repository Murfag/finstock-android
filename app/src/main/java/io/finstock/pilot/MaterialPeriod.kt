package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Both profit and the production breakdown use the same positive loss charge.
// The signed effect is shown only when the stage is confirmed.
internal fun Analytics.confirmedLoss(c:Completion,valuation:Evaluation):Figure {
    require(c.totalLoss)
    val moves=events[c.id].orEmpty().filter {it.reason==USE}
    val amount=if(moves.isEmpty()) null else moves.fold<StockMove,Long?>(c.direct) {sum,m->
        val cost=valuation.movements[m.id]
        if(sum==null || cost==null) null else Math.addExact(sum,cost)
    }
    return Figure(c.day,"Полная потеря · "+c.batch.take(6)+" · этап "+c.stage,amount,c.id,origin=ReportOrigin.LOSS)
}

internal class MaterialPeriod(
    val opening:List<Figure>,val issued:List<Figure>,val confirmed:List<Figure>,
    val closing:List<Figure>,val direct:List<Figure>,val impact:List<Figure>
) {
    val visible get()=opening.isNotEmpty() || issued.isNotEmpty() || impact.isNotEmpty()
    fun sections():List<Pair<String,List<Figure>>> = buildList {
        add("Сырьё на начало периода" to opening)
        add("Списано сырья за период" to issued)
        add("Закрыто по стоимости сырья" to confirmed)
        add("Сырьё до закрытия этапа" to closing)
        if(impact.isNotEmpty()) {
            add("Прямые затраты по потерям" to direct)
            add("Влияние потерь на прибыль" to impact)
        }
    }
}

// Membership is defined by [issue, confirmation). Same-day confirmation
// contributes to turnover on both sides but never to an outstanding stock.
internal fun Analytics.materialPeriod(first:String,last:String,method:String):MaterialPeriod {
    require(first<=last)
    val valuation=closing(method,last)
    val opening=mutableListOf<Figure>()
    val issued=mutableListOf<Figure>()
    val confirmed=mutableListOf<Figure>()
    val pending=mutableListOf<Figure>()
    val direct=mutableListOf<Figure>()
    val impact=mutableListOf<Figure>()
    for(c in sales.shop.stages) {
        if(!c.totalLoss || c.day<first) continue
        for(m in events[c.id].orEmpty()) {
            if(m.reason!=USE || m.day>last) continue
            val item=sales.items.getValue(m.item)
            val variant=sales.trade.item(item.variant)
            val unit=sales.stock.catalog.typeOf(variant).unit
            val qty=(number(m.before)-number(m.after)).label()
            val title="Партия "+c.batch+" · этап "+c.stage+" · "+variant.name+" · "+qty+" "+unit+
                " · "+places.getValue(item.place).name+" · "+item.id
            val row=Figure(m.day,title,valuation.movements[m.id],c.id,origin=ReportOrigin.LOSS,materialMove=m.id)
            if(m.day<first) opening.add(row) else issued.add(row)
            if(c.day<=last) confirmed.add(row.copy(day=c.day,title=title+" · расход "+dateLabel(m.day)))
            else pending.add(row.copy(title=title+" · без влияния на прибыль"))
        }
        if(c.day<=last) {
            val charge=confirmedLoss(c,valuation)
            direct.add(charge.copy(title="Прямые затраты · "+c.batch+" · этап "+c.stage,value=c.direct))
            impact.add(charge.copy(value=charge.value?.let {Math.negateExact(it)}))
        }
    }
    return MaterialPeriod(opening,issued,confirmed,pending.sortedByDescending {it.day},direct,impact)
}

internal data class IssueTrace(val move:StockMove,val history:List<StockMove>,val unit:String,
                               val selected:Long?,val physical:Long?)

// Stop at the exact movement, including when several uses share a date.
// Do not expose notes, future stage dates, amounts or subsequent movements.
internal fun Analytics.issueTrace(row:Figure,method:String,end:String):IssueTrace {
    require(row.materialMove.isNotBlank())
    val m=events.getValue(row.document).single {it.id==row.materialMove && it.reason==USE && it.day<=end}
    val item=sales.items.getValue(m.item)
    val history=mutableListOf<StockMove>()
    for(event in sales.stock.moves) {
        if(event.item!=m.item || event.day>m.day) continue
        history.add(event)
        if(event.id==m.id) break
    }
    require(history.last().id==m.id)
    val unit=sales.stock.catalog.typeOf(sales.trade.item(item.variant)).unit
    return IssueTrace(m,history,unit,closing(method,end).movements[m.id],m.amount)
}

@Composable
internal fun MaterialMovementDetails(a:Analytics,row:Figure,method:String,end:String) {
    val result by rememberLoad<IssueTrace>(a,row,method,end) {
        withContext(Dispatchers.Default) {a.issueTrace(row,method,end)}
    }
    val trail=result
    if(trail==null) {LinearProgressIndicator();return}
    val m=trail.move
    Text("Списание "+dateLabel(m.day)+" · "+m.before+" → "+m.after+" "+trail.unit,
        style=MaterialTheme.typography.titleMedium)
    Text("Движение "+m.id)
    Text("Оценка списания · "+method+" · "+rubles(trail.selected))
    Text("Стоимость по экземпляру · "+rubles(trail.physical))
    Text("История экземпляра до выбранного списания включительно")
    Text("Для каждого движения указана стоимость по экземпляру.")
    ReportPage(trail.history) {event->
        Text(dateLabel(event.day)+" · "+event.reason+" · "+event.before+" → "+event.after+" "+trail.unit+
            " · "+rubles(event.amount))
        Text("Основание · "+event.reference.ifBlank {event.action},style=MaterialTheme.typography.bodySmall)
    }
    val stage=a.sales.shop.stages.firstOrNull {it.id==row.document && it.totalLoss && it.day<=end}
    if(stage==null) Text("На конец периода этап не закрыт. На прибыль это списание пока не влияет.")
    else {
        HorizontalDivider()
        Text("Подтверждение этапа",style=MaterialTheme.typography.titleMedium)
        StageDetails(a,stage,method,end)
    }
}
