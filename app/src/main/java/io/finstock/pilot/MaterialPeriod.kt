package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Both profit and the production breakdown use the same positive loss charge.
// The signed effect is shown only when the stage is confirmed.
internal fun Analytics.confirmedLoss(c:Completion,valuation:Evaluation):Figure {
    require(c.totalLoss)
    val moves=stageDebits[c.id].orEmpty()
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
        for(m in stageDebits[c.id].orEmpty()) {
            if(m.day>last) continue
            val item=sales.items.getValue(m.item)
            val variant=sales.trade.item(item.variant)
            val unit=sales.stock.catalog.typeOf(variant).unit
            val qty=(number(m.before)-number(m.after)).label()
            val title="Партия "+c.batch+" · этап "+c.stage+" · "+variant.name+" · "+qty+" "+unit+
                " · "+places.getValue(m.place).name+" · "+item.id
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
                               val selected:Long?,val physical:Long?,
                               val batch:String,val purchased:PurchaseOrigin?,val made:Completion?)
internal data class IssueKey(val stage:String,val movement:String)
internal data class PurchaseOrigin(val bill:String,val version:Int,val supplier:String,val position:Int,
                                   val total:Long,val shipping:Long?,val quantity:String)

internal fun Analytics.purchaseOrigin(first:StockMove,item:StockItem):PurchaseOrigin? {
    if(first.reason!=RECEIPT) return null
    val t=sales.trade
    val bill=purchaseIndex[first.reference]?.takeIf {it.day==first.day && it.place==first.place}
        ?: return null
    // The same variant can occur multiple times in one invoice.
    val line=receiptLines[first.action]?.takeIf {it.bill==bill.id && it.variant==item.variant} ?: return null
    val quantity=line.part().quantities.fold(java.math.BigDecimal.ZERO) {sum,q->sum+number(q)}
    return PurchaseOrigin(bill.id,bill.version,t.name(bill.supplier),line.position,line.total,line.shipping,quantity.label())
}

// Stop at the exact movement, including when several uses share a date.
// Do not expose notes, future stage dates, amounts or subsequent movements.
internal fun Analytics.issueTrace(row:Figure,method:String,end:String)=
    issueTrace(IssueKey(row.document,row.materialMove),method,end)

internal fun Analytics.issueTrace(key:IssueKey,method:String,end:String):IssueTrace {
    require(key.movement.isNotBlank())
    val m=stageDebits.getValue(key.stage).single {it.id==key.movement && it.day<=end}
    val item=sales.items.getValue(m.item)
    val history=mutableListOf<StockMove>()
    for(event in sales.stock.moves) {
        if(event.item!=m.item || event.day>m.day) continue
        history.add(event)
        if(event.id==m.id) break
    }
    require(history.last().id==m.id)
    val unit=sales.stock.catalog.typeOf(sales.trade.item(item.variant)).unit
    val first=history.first()
    val made=if(first.reason=="Выпуск" && stageProducts[first.reference].orEmpty().any {it.item==item.id})
        sales.shop.stages.singleOrNull {it.id==first.reference && it.day==first.day} else null
    return IssueTrace(m,history,unit,closing(method,end).movements[m.id],m.amount,item.batch,
        purchaseOrigin(first,item),made)
}

@Composable
internal fun MaterialSource(a:Analytics,initial:IssueKey,method:String,end:String) {
    var path by remember(a,initial,method,end) {mutableStateOf(listOf(initial))}
    val current=path.last()
    if(path.size>1) TextButton({path=path.dropLast(1)}) {Text("К следующему этапу")}
    key(current) {
        val result by rememberLoad<Result<Pair<IssueTrace,List<StageLine>>>>(a,current,method,end) {
            withContext(Dispatchers.Default) {
                runCatching {
                    val trace=a.issueTrace(current,method,end)
                    trace to trace.made?.let {a.stageAudit(it,method,end).inputs}.orEmpty()
                }
            }
        }
        val ready=result
        if(ready==null) LinearProgressIndicator()
        else ready.fold({(trail,inputs)->
            TraceBody(a,trail,method)
            trail.made?.let {stage->
                Text("Выпуск "+dateLabel(stage.day)+" · партия "+stage.batch+" · этап "+stage.stage)
                ReportPage(inputs) {line->
                    val target=IssueKey(stage.id,line.movement)
                    Text(line.title+" · "+line.quantity+" · "+rubles(line.cost))
                    Text("Экземпляр "+line.item,style=MaterialTheme.typography.bodySmall)
                    if(line.movement.isNotEmpty() && target !in path)
                        TextButton({path=path+target}) {Text("К исходному материалу")}
                }
            }
        },{Text("Не удалось найти источник списания. Проверьте движения экземпляра.",color=MaterialTheme.colorScheme.error)})
    }
}

@Composable
private fun TraceBody(a:Analytics,trail:IssueTrace,method:String) {
    val m=trail.move
    Text("Списание "+dateLabel(m.day)+" · "+m.before+" → "+m.after+" "+trail.unit,
        style=MaterialTheme.typography.titleMedium)
    Text("Экземпляр "+m.item,style=MaterialTheme.typography.bodySmall)
    Text("Место списания · "+a.places.getValue(m.place).name)
    Text("Движение "+m.id)
    Text("Оценка списания · "+method+" · "+rubles(trail.selected))
    Text("Стоимость по экземпляру · "+rubles(trail.physical))
    val first=trail.history.first()
    Text("Источник · "+first.reason+" · "+dateLabel(first.day))
    if(trail.batch.isNotBlank()) Text("Партия поступления · "+trail.batch)
    Text("Поступило на экземпляр · "+first.after+" "+trail.unit+" · "+rubles(first.amount))
    trail.purchased?.let {PurchaseSourceText(it,trail.unit)}
    Text("История экземпляра до выбранного списания включительно")
    Text("Для каждого движения указана стоимость по экземпляру.")
    ReportPage(trail.history) {event->
        if(event.reason==RELOCATE) {
            Text(dateLabel(event.day)+" · "+a.routeName(event)+" · "+event.after+" "+trail.unit)
            Text("Основание · "+event.action,style=MaterialTheme.typography.bodySmall)
        } else {
            Text(dateLabel(event.day)+" · "+event.reasonLabel+" · "+event.before+" → "+event.after+" "+trail.unit+
                " · "+rubles(event.amount))
            Text("Основание · "+event.reference.ifBlank {event.action},style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun PurchaseSourceText(p:PurchaseOrigin,unit:String) {
    Text("Поставщик · "+p.supplier)
    Text("Закупка "+p.bill+" · версия "+p.version+" · строка "+(p.position+1))
    Text("Вся строка · "+p.quantity+" "+unit+" · товар "+rubles(p.total)+" · доставка "+rubles(p.shipping))
    if(p.shipping==null) Text("Доставка ещё не распределена.")
    else if(p.shipping>0L) Text("Стоимость экземпляра уже учитывает распределённую доставку.")
}

@Composable
internal fun MaterialMovementDetails(a:Analytics,row:Figure,method:String,end:String) {
    MaterialSource(a,IssueKey(row.document,row.materialMove),method,end)
    val stage=a.sales.shop.stages.firstOrNull {it.id==row.document && it.totalLoss && it.day<=end}
    if(stage==null) Text("На конец периода этап не закрыт. На прибыль это списание пока не влияет.")
    else {
        HorizontalDivider()
        Text("Подтверждение этапа",style=MaterialTheme.typography.titleMedium)
        StageDetails(a,stage,method,end,row.materialMove)
    }
}
