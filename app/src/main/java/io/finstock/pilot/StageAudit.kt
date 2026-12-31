package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class StageLine(
    val item:String,val title:String,val quantity:String,val cost:Long?,val detail:String
)

internal data class StageAudit(
    val inputs:List<StageLine>,val outputs:List<StageLine>,val work:List<WorkLog>,
    val extra:Long,val total:Long?,val produced:Long?,val includedWaste:Long?,val consumptionDay:String
)

internal fun lossDates(issued:String,confirmed:String)=
    "Расход сырья · "+dateLabel(issued)+" · подтверждение потери · "+dateLabel(confirmed)

// Show the historical gap without disclosing a future reason, result or direct charge.
internal fun Analytics.pendingMaterials(method:String,end:String):List<Figure> {
    val values=closing(method,end).movements
    return sales.shop.stages.asSequence().filter {it.totalLoss && it.day>end}.flatMap {c->
        events[c.id].orEmpty().asSequence().filter {it.reason==USE && it.day<=end}.map {m->
            val item=sales.items.getValue(m.item)
            val variant=sales.trade.item(item.variant)
            val unit=sales.stock.catalog.typeOf(variant).unit
            val qty=(number(m.before)-number(m.after)).label()
            val title="Партия "+c.batch+" · этап "+c.stage+" · "+variant.name+" · "+qty+" "+unit+
                " · "+places.getValue(item.place).name+" · "+item.id+" · без влияния на прибыль"
            Figure(m.day,title,values[m.id],c.id)
        }
    }.sortedByDescending {it.day}.toList()
}

// The ledger already contains the original receipt and issue charges. Reuse
// the report's replay for FIFO and average, including intermediate products.
internal fun Analytics.stageAudit(c:Completion,method:String,end:String):StageAudit {
    require(c.day<=end)
    val values=closing(method,end).movements
    val issued=events[c.id].orEmpty().filter {it.reason==USE && c.validConsumptionDay(it.day)}.associateBy {it.item}
    val received=stageReceipts[c.id].orEmpty().filter {it.day==c.day}.associateBy {it.item}
    fun line(id:String,qty:String,move:StockMove?,note:String):StageLine {
        val x=sales.items.getValue(id)
        val v=sales.trade.item(x.variant)
        val title=v.name+" · "+places.getValue(x.place).name
        val amount=qty+" "+sales.stock.catalog.typeOf(v).unit
        return StageLine(id,title,amount,move?.let {values[it.id]},note)
    }
    val inputs=usage[c.id].orEmpty().map {u->
        line(u.item,u.quantity,issued[u.item],when {
            c.totalLoss -> "Списано в потери"
            u.directTo<0 -> "Общий расход этапа"
            else -> "Только для выпуска № "+(u.directTo+1)
        })
    }
    val yields=stageProducts[c.id].orEmpty().sortedBy {it.position}
    val outputs=yields.map {y->
        line(y.item,sales.items.getValue(y.item).initial,received[y.item],buildString {
            append("Выпуск № "+(y.position+1)+" · прямые затраты "+rubles(y.direct))
            if(y.length.isNotBlank()) append("\nДлина "+y.length+" м · припуск "+y.allowance.ifBlank {"0"}+" м")
        })
    }
    val extra=yields.fold(c.direct) {sum,y->Math.addExact(sum,y.direct)}
    fun sum(rows:List<StageLine>,base:Long):Long? {
        if(rows.isEmpty()) return null
        var value=base
        for(row in rows) value=Math.addExact(value,row.cost ?: return null)
        return value
    }
    val work=stageHours[c.ref()].orEmpty().filter {it.day<=end}
    val primary=primaryInputs[c.batch to c.stage]
    val included=c.wasteShare(inputs.filter {sales.items.getValue(it.item).variant==primary}.map {it.cost})
    return StageAudit(inputs,outputs,work,extra,sum(inputs,extra),sum(outputs,0L),included,issued.values.firstOrNull()?.day ?: c.day)
}

@Composable
internal fun StageDetails(a:Analytics,c:Completion,method:String,end:String) {
    val result by rememberLoad<Result<StageAudit>>(a,c,method,end) {
        withContext(Dispatchers.Default) {runCatching {a.stageAudit(c,method,end)}}
    }
    val data=result
    if(data==null) { LinearProgressIndicator();return }
    val audit=data.getOrNull()
    if(audit==null) {
        Text("Не удалось сверить движения этапа. Проверьте исходные записи.",color=MaterialTheme.colorScheme.error)
        return
    }
    Text("Партия "+c.batch+" · этап "+c.stage+" · "+method)
    if(c.totalLoss) Text(lossDates(audit.consumptionDay,c.day))
    if(c.note.isNotBlank()) Text(c.note)
    if(c.span.isNotBlank()) Text((if(c.estimated) "Оценка расхода" else "Расход по длине")+" · "+c.span+" м")
    Text("Списано со склада",style=MaterialTheme.typography.titleMedium)
    ReportPage(audit.inputs) {StageLineText(it)}
    Text("Прямые затраты этапа · "+rubles(c.direct))
    Text("Все прямые затраты с доплатами по выпускам · "+rubles(audit.extra))
    Text("Материалы и прямые затраты · "+rubles(audit.total))
    if(c.hasCutBreakdown) {
        Text("Потери "+c.loss+" м из "+c.span+" м")
        Text(c.wasteLabel(audit.includedWaste))
        Text("Эта доля уже входит в стоимость годных изделий.")
    }
    if(!c.totalLoss) {
        Text("Оприходовано · "+rubles(audit.produced),style=MaterialTheme.typography.titleMedium)
        ReportPage(audit.outputs) {StageLineText(it)}
        if(audit.total!=null && audit.produced!=null && audit.total!=audit.produced)
            Text("Стоимость выпуска и затраты не совпали. Проверьте движения.",color=MaterialTheme.colorScheme.error)
    }
    Text("Время этапа по "+dateLabel(end),style=MaterialTheme.typography.titleMedium)
    Text("Включены записи до начала периода. Время предыдущих этапов сюда не входит.")
    if(audit.work.isEmpty()) Text("Записей времени нет")
    else ReportPage(audit.work) {w->
        Text(dateLabel(w.day)+" · "+w.activity+" · "+(w.minutes?.let {it.toString()+" мин"} ?: "Время неизвестно"))
        if(w.note.isNotBlank()) Text(w.note)
    }
}

@Composable
private fun StageLineText(row:StageLine) {
    HorizontalDivider()
    Text(row.title+" · "+row.quantity+" · "+rubles(row.cost))
    Text("Экземпляр "+row.item,style=MaterialTheme.typography.bodySmall)
    Text(row.detail)
}
