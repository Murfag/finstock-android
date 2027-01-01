package io.finstock.pilot

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun Analytics.lotRows(row:Figure):List<OnHand> {
    val (variant,place)=requireNotNull(row.lot)
    return sales.stock.on(row.day).filter {it.item.variant==variant && it.item.place==place && it.quantity.signum()>0}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ReportPage(rows:List<T>,content:@Composable (T)->Unit) {
    var offset by rememberSaveable {mutableIntStateOf(0)}
    val start=offset.takeIf {it in rows.indices} ?: 0
    val end=minOf(start+30,rows.size)
    if(rows.isEmpty()) Text("Нет строк")
    if(rows.size>30) FlowRow {
        TextButton({offset=start-30},enabled=start>0) {Text("Ранее")}
        TextButton({},enabled=false) {Text("${start+1}–$end из ${rows.size}")}
        TextButton({offset=end},enabled=end<rows.size) {Text("Далее")}
    }
    for(i in start until end) key(i) {content(rows[i])}
}

@Composable
internal fun LoanDetails(a:Analytics,row:Figure) {
    val entries by rememberLoad<List<Figure>>(a,row) {
        withContext(Dispatchers.Default) {
            a.book.cashLines("0001-01-01"..row.day).filter {it.wallet.id==row.settlement}.map {it.signed()}
        }
    }
    Text("Расчёты с даты открытия. Плюс увеличивает сумму к получению или уменьшает долг.")
    val lines=entries
    if(lines==null) LinearProgressIndicator() else ReportPage(lines) {f->
        Text(dateLabel(f.day)+" · "+f.title+" · "+rubles(f.value))
        a.sales.cash[f.document]?.revision?.note?.takeIf {it.isNotBlank()}?.let {Text(it)}
    }
}

@Composable
fun LotDetails(a:Analytics,row:Figure,method:String) {
    val items by rememberLoad<List<OnHand>>(a,row) {
        withContext(Dispatchers.Default) {a.lotRows(row)}
    }
    Text("Выбранная оценка группы · "+method)
    if(method=="FIFO") {
        var expanded by remember(a,row) {mutableStateOf(false)}
        TextButton({expanded=!expanded}) {Text(if(expanded) "Скрыть расчёт FIFO" else "Как получилась стоимость FIFO")}
        if(expanded) StockProofDetails(a,row,method)
    }
    Text("Ниже приведены физические остатки и их собственная себестоимость.")
    val list=items
    if(list==null) LinearProgressIndicator() else {
        val v=a.sales.trade.item(requireNotNull(row.lot).first)
        val unit=a.sales.stock.catalog.typeOf(v).unit
        Text("Всего "+list.fold(java.math.BigDecimal.ZERO) {sum,x->sum+x.quantity}.label()+" "+unit)
        ReportPage(list) {x->
            HorizontalDivider()
            Text(x.item.source+" · "+x.item.batch+" · "+x.item.id.take(8))
            Text(x.quantity.label()+" "+unit+" · "+rubles(x.remainingCost))
            x.spanMetres()?.let {length->
                Text((if(x.isApproximateLength()) "≈ " else "")+length.label()+" м")
            }
            var open by remember(x.item.id) {mutableStateOf(false)}
            TextButton({open=!open}) {Text(if(open) "Свернуть" else "Движения · "+x.events.size)}
            if(open) ReportPage(x.events) {m->
                Text(dateLabel(m.day)+" · "+m.reasonLabel+" · "+m.before+" → "+m.after+" "+unit+" · "+rubles(m.amount)+" · "+m.action.take(8))
            }
        }
    }
}

@Composable
fun PurchaseDetails(a:Analytics,row:Figure,openPayment:((Posted)->Unit)?=null) {
    val t=a.sales.trade
    val bill=t.data.latest.first {it.id==row.document}
    val invoice=t.data.invoice(bill)
    Text("Закупка "+bill.id.take(8)+" · версия "+bill.version)
    Text("Начислено · "+rubles(invoice.amount(row.purchaseRole)))
    if(bill.note.isNotBlank()) Text(bill.note)
    if(bill.freight>0) {
        Text(invoice.freightBasis())
        if(invoice.lines.all {it.shipping!=null && it.kg.isNotBlank()})
            Text("Округлённая цена за кг приведена для справки. В стоимость включены суммы по строкам.")
    }
    for(line in invoice.lines) {
        Text(t.item(line.variant).name+" · "+rubles(line.total)+" · доставка "+rubles(line.shipping))
        if(bill.freight>0) {
            val weight=if(line.kg.isBlank()) "Масса не указана" else number(line.kg).label()+" кг"
            Text(weight+" · с доставкой "+rubles(line.shipping?.let {Math.addExact(line.total,it)}))
            line.landedRate()?.let {Text("Себестоимость по строке · "+it)}
        }
    }
    Text("Оплаты по статье «"+row.purchaseRole+"»")
    val payments=remember(a,row) {a.invoiceCredits(bill.id,row.purchaseRole,row.purchaseThrough)}
    val paid=payments.fold(0L) {sum,item->Math.addExact(sum,item.amount)}
    if(row.purchaseThrough.isNotEmpty()) {
        val balance=Math.subtractExact(invoice.amount(row.purchaseRole),paid)
        Text("На "+dateLabel(row.purchaseThrough)+" · остаток "+rubles(balance))
        Text("Зачтено · "+rubles(paid))
    }
    ReportPage(payments) {entry->
        val p=entry.row
        val description=if(entry.shared) "зачтено из аванса "+p.revision.document.take(8)+" · "+rubles(entry.amount)
            else entry.link.describePayment(p,t.book)
        Text(dateLabel(p.revision.day)+" · "+description)
        if(openPayment!=null) TextButton({openPayment(p)}) {Text("Открыть платёж · "+p.revision.label+" · "+rubles(entry.amount))}
    }
}

@Composable
fun WorkChart(times:List<WorkLog>) {
    var byDay by rememberSaveable {mutableStateOf(false)}
    ToggleLabel("По дням работы",byDay) {byDay=it}
    var missingOnly by rememberSaveable {mutableStateOf(false)}
    val missingCount=remember(times) {times.count {it.minutes==null}}
    if(missingCount>0) ToggleLabel("Только без длительности · "+missingCount,missingOnly) {missingOnly=it}
    val groups=remember(times,byDay,missingOnly) {
        times.asSequence().filter {!missingOnly || missingCount==0 || it.minutes==null}
            .groupBy {if(byDay) it.day else it.activity}.toSortedMap().toList()
    }
    val max=groups.maxOfOrNull {(_,rows)->rows.sumOf {it.minutes?.toLong() ?: 0L}}?.coerceAtLeast(1L) ?: 1L
    key(byDay,missingOnly) {
        ReportPage(groups) { (title,list)->
            var open by rememberSaveable(title) {mutableStateOf(false)}
            val total=list.sumOf {it.minutes?.toLong() ?: 0L}
            val missing=list.count {it.minutes==null}
            val duration=if(missing==list.size) "без длительности · "+missing
                else total.toString()+" мин"+if(missing>0) " · нет времени у "+missing else ""
            TextButton({open=!open}) {Text((if(byDay) dateLabel(title) else title)+" · "+duration)}
            if(total>0) LinearProgressIndicator(progress={total.toFloat()/max},modifier=Modifier.fillMaxWidth())
            if(open) ReportPage(list) {r->
                Text(listOf(dateLabel(r.day),r.activity,r.minutes?.let {"$it мин"} ?: "Время неизвестно",r.note)
                    .filter {it.isNotBlank()}.joinToString(" · "))
                Text("Основание · "+r.reference,style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun DealTime(s:SalesState,d:Deal,result:DealResult,end:String="9999-12-31") {
    val entries=remember(s,d,end) {s.shop.times.filter {it.reference==d.id && it.day<=end}}
    if(result.hours==null && entries.isEmpty()) {
        Text("Трудозатраты не указаны")
        return
    }
    val total=result.hours?.multiply(60.toBigDecimal())?.setScale(4,java.math.RoundingMode.HALF_UP)
    if(total!=null) {
        Text("Трудозатраты · "+total.label()+" мин")
        val own=entries.sumOf {it.minutes?.toLong() ?: 0L}
        val made=total-own.toBigDecimal()
        if(made.signum()>0) Text("Из них на выпуск этой продукции · "+made.label()+" мин")
    }
    if(entries.any {it.minutes==null}) Text("Есть записи без длительности")
    if(entries.isNotEmpty()) ReportPage(entries) {t->
        Text(listOf(dateLabel(t.day),t.activity,t.minutes?.let {"$it мин"} ?: "Без времени",t.note)
            .filter {it.isNotBlank()}.joinToString(" · "))
    }
}

internal fun OnHand.isApproximateLength()=partial || item.measured.isBlank()
internal fun OnHand.spanMetres():java.math.BigDecimal? {
    val span=item.measured.ifBlank {item.estimated}
    if(span.isBlank()) return null
    return (number(span,12)*quantity).divide(number(item.initial),3,java.math.RoundingMode.HALF_UP)
}

private val detailOrders=listOf("Как в отчёте","Сначала новые","Сначала старые","По убыванию суммы","По возрастанию суммы","По названию")

internal fun orderedDetails(rows:List<Figure>,query:String,order:String):List<Figure> {
    val term=query.trim()
    val matching=if(term.isBlank()) rows else rows.filter {
        it.title.contains(term,true) || it.day.contains(term) || dateLabel(it.day).contains(term) ||
            it.document.contains(term,true) || rubles(it.value).contains(term,true)
    }
    return when(order) {
        "Сначала новые" -> matching.sortedByDescending {it.day}
        "Сначала старые" -> matching.sortedBy {it.day}
        "По убыванию суммы" -> matching.sortedWith(compareBy<Figure> {it.value==null}.thenByDescending {it.value})
        "По возрастанию суммы" -> matching.sortedWith(compareBy<Figure> {it.value==null}.thenBy {it.value})
        "По названию" -> matching.sortedBy {it.title.lowercase()}
        else -> matching
    }
}

@Composable
internal fun DetailRows(rows:List<Figure>,method:String=methods.first(),open:(Figure)->Unit) {
    var query by rememberSaveable {mutableStateOf("")}
    var order by rememberSaveable {mutableStateOf(detailOrders.first())}
    val total=remember(rows) {runCatching {rows.sumKnown()}.getOrNull()}
    Text("Расшифровка · "+rubles(total),style=MaterialTheme.typography.titleLarge)
    if(rows.firstOrNull()?.valuation!=null)
        Text("Изменение равно выбранной оценке за вычетом оценки по экземпляру. Расходы в прибыли показаны со знаком минус.")
    if(rows.size>1) {
        Field(query,"Поиск в расшифровке") {query=it}
        Choice("Порядок",order,detailOrders,{it}) {order=it}
    }
    val filtered=remember(rows,query,order) {orderedDetails(rows,query,order)}
    if(query.isNotBlank()) {
        val amount=remember(filtered) {runCatching {filtered.sumKnown()}.getOrNull()}
        Text("Отобрано "+filtered.size+" из "+rows.size+" · "+rubles(amount))
    }
    key(query,order) {
        ReportPage(filtered) {x->
            val label=dateLabel(x.day)+" · "+x.title+" · "+rubles(x.value)+
                (x.valuation?.let {"\n"+it.label(method)} ?: "")
            if(x.document.isNotBlank() || x.lot!=null || x.settlement.isNotBlank())
                TextButton({open(x)}) {Text(label)}
            else Text(label)
        }
    }
}

@Composable
internal fun CashDocumentDetails(book:Ledger,row:Posted,feeTitle:String="Комиссия") {
    val r=row.revision
    val from=book.wallets.first {it.id==row.wallet}
    val to=row.target?.let {id->book.wallets.first {it.id==id}}
    val current=remember(book.categories,r.categoryId) {
        r.categoryId?.let {Directory(book.categories).path(it)}
    }
    Text(current ?: r.label,style=MaterialTheme.typography.titleMedium)
    if(current!=null && current!=r.label) Text("При записи · "+r.label,style=MaterialTheme.typography.bodySmall)
    if(r.title.isNotBlank()) Text(r.title)
    Text((if(r.business) "ИП" else "Личное")+" · "+r.source+" · версия "+r.version)
    Text("Документ "+r.document,style=MaterialTheme.typography.bodySmall)
    Text(from.name+" · "+display(row.amount)+" "+from.currency)
    if(to!=null) {
        Text(to.name+" · +"+display(requireNotNull(row.received))+" "+to.currency)
        row.rateLines(from,to).forEach {Text(it)}
    }
    if(row.fee>0) Text(feeTitle+" · "+display(row.fee)+" "+from.currency)
    if(r.tags.isNotBlank()) Text("Метки · "+r.tags)
    if(r.note.isNotBlank()) Text(r.note)
    MovementHistory(book,row)
}
