package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
fun SalesScreen(db:PilotDb,initial:String="",close:()->Unit) {
    val scope=journalScope()
    val context=androidx.compose.ui.platform.LocalContext.current
    var requestedVariant by remember { mutableStateOf("") }
    var required by remember { mutableStateOf("1") }
    var selectedBatch by remember { mutableStateOf("") }
    var selectedBill by remember { mutableStateOf("") }
    val sales=remember {Sales(db)}
    var data by remember {mutableStateOf<SalesState?>(null)}
    var page by remember {mutableStateOf("list")}
    var query by remember {mutableStateOf("")}
    var year by remember {mutableStateOf(LocalDate.now().year.toString())}
    var customPeriod by remember {mutableStateOf(false)}
    var from by remember {mutableStateOf("")}
    var to by remember {mutableStateOf("")}
    var client by remember {mutableStateOf("")}
    var edit by remember {mutableStateOf<Party?>(null)}
    var picks by remember {mutableStateOf(emptyList<PickedUnit>())}
    var deal by remember {mutableStateOf("")}
    var order by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    var problem by remember {mutableStateOf("")}
    var correcting by remember {mutableStateOf("")}
    var notice by remember {mutableStateOf("")}
    fun go(next:String) {page=next;problem="";notice=""}
    fun write(next:String,action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {
                action()
                val before=data?.data?.notices.orEmpty()
                val updated=db.salesState()
                // The final receipt may have been the only reason to show an inactive buyer.
                // Check all dates, including orders and opening balances outside the visible year.
                val leaveCard=next=="client" && updated.historyClients.none {it.id==client}
                val lastPayment=leaveCard && page=="unlink"
                if(leaveCard) {
                    client=""
                    correcting=""
                }
                data=updated
                go(if(leaveCard) "list" else next)
                if(lastPayment) notice="Платёж отвязан. Деньги остались на счёте, контакт сохранён."
                var failed=false
                for(n in updated.data.notices) if(n !in before) {
                    try {schedule(context,n)} catch(_:Exception) {failed=true}
                }
                if(failed) problem="Изменения сохранены. Проверьте напоминания в приложении, Android не обновил расписание."
            } catch(_:ReceiptChanged) {
                problem="Платёж, зачёты или напоминания изменились. Заново откройте продажи и проверьте данные."
            } catch(_:Exception) {
                problem=if(next=="opening") "Не удалось записать долг. Заново откройте продажи и сверьте номер, сумму и погашения."
                    else "Проверьте данные, единицы, доступность товара и суммы. Зачёт не может превышать долг или свободный аванс."
            } finally {busy=false}
        }
    }
    DisposableEffect(Unit) {
        val job=scope.launch {try {
            data=db.salesState()
            data?.data?.deals?.find {it.id==initial}?.let {d->client=d.customer;deal=d.id;go("deal")}
        } catch(_:Exception) {problem="Не удалось открыть список клиентов"}}
        onDispose {job.cancel()}
    }
    fun back() {
        if(busy) return
        when(page) {
            "list"->close()
            "client"->{client="";go("list")}
            "party"->go(if(client.isBlank()) "list" else "client")
            "goods"->go(if(order.isBlank()) "client" else "order")
            "deal"->if(initial.isNotEmpty() && initial==deal) close() else {
                picks=emptyList();deal="";go(if(order.isBlank()) "client" else "order")
            }
            "order"->{order="";go("client")}
            "delivery","time","receipt","notice","freight"->go(if(deal.isBlank()) "client" else "deal")
            else->{deal="";go("client")}
        }
    }
    when(page) {
        "process"->{ProcessScreen(db,order,required,requestedVariant) {write("order") {}};return}
        "batch"->{WorkshopScreen(db,selectedBatch) {write("order") {}};return}
        "bill"->{TradeScreen(db,initialBill=selectedBill) {write("order") {}};return}
    }
    BackHandler {back()}
    key(page,data,client,deal,order) {
        Sheet {
            TextButton({back()}) {Text("Назад")}
            if(problem.isNotBlank()) Text(problem,color=MaterialTheme.colorScheme.error)
            val s=data ?: return@Sheet
            val c=s.trade.data.directory.find {it.id==client}
            val d=s.data.deals.find {it.id==deal}
            val history=s.data.deals.filter {it.customer==client}
            fun caption(id:String)=s.data.deals.first {it.id==id}.caption()
            fun create(h:Deal,lines:List<Sold>)=write("deal") {sales.create(h,lines);deal=h.id}
            if(c!=null && page!="party" && page!="opening") Text(c.name,style=MaterialTheme.typography.titleLarge)
            when(page) {
                "list"-> {
                    Text("Продажи и услуги",style=MaterialTheme.typography.headlineSmall)
                    if(notice.isNotEmpty()) Text(notice)
                    for(n in s.data.notices.filterNot {it.closed}) {
                        val h=s.data.deals.firstOrNull {it.id==n.deal} ?: continue
                        TextButton({client=h.customer;deal=h.id;go("deal")}) {Text(n.due.replace("T"," ")+" · "+n.note)}
                    }
                    Field(query,"Имя, телефон, город, площадка") {query=it}
                    Button({edit=Party(uid(),query,supplier=false,customer=true);go("party")}) {Text("Добавить клиента")}
                    for(p in s.trade.data.directory.filter {it.matches(query)}) {
                        val recorded=p.id in s.customerHistoryIds
                        val details=listOf(p.city,p.phone,p.organization).filter {it.isNotBlank()}.joinToString(" · ")
                        val suffix=when {
                            p.customer->details
                            recorded->listOf("История покупателя",details).filter {it.isNotBlank()}.joinToString(" · ")
                            else->"Добавить роль покупателя"
                        }
                        TextButton({
                            if(p.customer || recorded) {client=p.id;go("client")}
                            else {edit=p.copy(customer=true);go("party")}
                        }) {Text(p.name+" · "+suffix)}
                    }
                }
                "party"->PartyEditor(requireNotNull(edit),s.trade.data.directory) {row->
                    val showCard=row.customer || row.id in s.customerHistoryIds
                    write(if(showCard) "client" else "list") {db.tradeDao().saveParty(row);client=if(showCard) row.id else ""}
                }
                "notice"->ReminderForm(deal,s.data.notices.find {it.deal==deal}) {n->write("deal") {sales.setNotice(n)}}
                "freight"->FreightForm(s,requireNotNull(d)) {input->write("deal") {sales.payFreight(deal,input)}}
                "goods","ordering"->GoodsForm(s,client,order,page=="ordering") {h,doc,parts,selected->
                    if(h==null) write("deal") {
                        val sale=requireNotNull(doc)
                        sales.create(sale,parts)
                        deal=sale.id
                        picks=selected
                    } else write("order") {
                        sales.order(h,parts.map {Ordered(h.id,it.variant,it.quantity,it.price,it.unit)});order=h.id
                    }
                }
                "order"-> {
                    val h=s.data.orders.first {it.id==order}
                    Text("Заказ "+h.id.take(6)+" · "+dateLabel(h.day),style=MaterialTheme.typography.titleLarge)
                    Text(h.note+" · срок "+h.due.takeIf {it.isNotBlank()}?.let(::dateLabel).orEmpty())
                    val positions=s.data.ordered.filter {it.orderId==order}
                    val deals=history.filter {it.orderId==order}
                    val jobs=s.shop.batches.filter {it.orderRef==order}
                    val made=s.shop.stages.filter {stage->jobs.any {it.id==stage.batch}}.map {it.id}.toSet()
                    if(c?.customer==true && positions.any {s.outstanding(it).signum()>0}) Button({go("goods")}) {Text("Выделить продажу")}
                    val availableByProduct=remember(s) {s.stock.active().groupBy {it.item.variant}}
                    val sentByProduct=deals.flatMap {s.shipments(it.id)}.groupBy {it.variant}
                    val madeByProduct=s.stock.moves.filter {it.reason=="Выпуск" && it.reference in made}.groupBy {s.items.getValue(it.item).variant}
                    for(p in positions) {
                        val available=availableByProduct[p.variant].orEmpty().fold(java.math.BigDecimal.ZERO) {a,x->a+x.quantity}
                        val shipped=sentByProduct[p.variant].orEmpty().fold(java.math.BigDecimal.ZERO) {a,x->a+number(x.quantity)}
                        val produced=madeByProduct[p.variant].orEmpty()
                            .fold(java.math.BigDecimal.ZERO) {a,x->a+number(x.after)}
                        val waiting=number(p.quantity)-shipped
                        val need=(waiting-available).max(java.math.BigDecimal.ZERO)
                        HorizontalDivider()
                        Text(s.trade.item(p.variant).name+" · "+p.quantity+" "+p.unit+" × "+p.price+" ₽")
                        Text("На складах "+available.label()+" · выпущено "+produced.label()+" · отгружено "+shipped.label())
                        Text("Осталось исполнить "+waiting.label()+" · вне продаж "+s.outstanding(p).label())
                        if(need.signum()>0) OutlinedButton({requestedVariant=p.variant;required=need.label();go("process")}) {Text("Запланировать "+need.label()+" "+p.unit)}
                    }
                    for(h1 in deals) TextButton({deal=h1.id;go("deal")}) {Text(h1.caption()+" · долг "+display(s.result(h1).due)+" ₽")}
                    for(j in jobs) TextButton({selectedBatch=j.id;go("batch")}) {Text("Производство "+j.id.take(6)+" · "+j.state)}
                    for(bill in s.trade.data.latest.filter {it.orderRef==order})
                        TextButton({selectedBill=bill.id;go("bill")}) {Text("Закупка "+bill.id.take(6)+" · "+dateLabel(bill.day))}
                }
                "service"->ServiceForm(s,client,::create)
                "correct","unlink"->EditReceipt(s,correcting,page=="unlink",busy) {review,reason,resume->
                    write("client") {sales.changeReceipt(review,reason,resume)}
                }
                "receipt"->ReceiptForm(s,client,deal) {input,doc,parts->write(if(deal.isBlank()) "client" else "deal") {
                    if(input!=null) sales.receipt(client,input,parts) else sales.assign(requireNotNull(doc),parts)
                }}
                "delivery"->DeliveryForm(s,requireNotNull(d),picks) {row,used,partial->write("deal") {
                    sales.deliver(row,used,partial)
                    picks=picks.filterNot {it.id in used}
                }}
                "time"->TimeForm(deal,s.shop.times) {write("deal") {db.workshopDao().record(it)}}
                "opening"->if(c!=null) {
                    OpeningEditor(db,s.trade,c,busy) {action->write("opening",action)}
                }
                "client"->if(c!=null) {
                    Text(listOf(c.organization,c.phone,c.address,c.city,c.source,c.channel,c.note).filter {it.isNotBlank()}.joinToString(" · "))
                    TextButton({edit=c;go("party")}) {Text("Изменить контакт")}
                    val debt=history.fold(0L) {a,h->Math.addExact(a,s.result(h).due)}
                    if(c.customer) {
                        Button({order="";go("ordering")}) {Text("Новый заказ")}
                        Button({order="";go("goods")}) {Text("Прямая продажа")}
                        Button({go("service")}) {Text("Новая услуга")}
                        OutlinedButton({deal="";go("receipt")}) {Text("Платёж или аванс")}
                    } else {
                        Text("Роль покупателя выключена. Здесь доступны история и расчёты по прежним сделкам.")
                        TextButton({edit=c.copy(customer=true);go("party")}) {Text("Вернуть роль покупателя")}
                        if(debt>0L) OutlinedButton({deal="";go("receipt")}) {Text("Погасить долг по сделкам")}
                    }
                    val carried=remember(s,client) {s.trade.book.carriedDebt(client)}
                    val total=Math.addExact(debt,carried?.buyer ?: 0L)
                    Text("Долг покупателя за всё время "+display(total)+" ₽",style=MaterialTheme.typography.titleMedium)
                    if(carried!=null) {
                        Text("По сделкам · "+rubles(debt)+" · до переноса · "+rubles(carried.buyer))
                        if(carried.buyer>0L) Text("Для погашения старого долга откройте «Долги до переноса». Новый платёж по сделке его не уменьшит.")
                    }
                    if(c.supplier || client in s.trade.supplierHistoryIds) {
                        val t=s.trade.data
                        val owed=t.latest.sumOf {h->
                            val invoice=t.invoice(h)
                            (if(h.supplier==client) invoice.amount("Товар")-t.paid(h.id,"Товар",s.trade.book) else 0L)+
                                (if(h.carrier==client) h.freight-t.paid(h.id,"Доставка",s.trade.book) else 0L)
                        }
                        Text("Наш долг поставщику "+display(Math.addExact(owed,carried?.supplier ?: 0L))+" ₽")
                        if(carried!=null) Text("По закупкам · "+rubles(owed)+" · до переноса · "+rubles(carried.supplier))
                    }
                    OutlinedButton({go("opening")}) {Text("Долги до переноса")}
                    ToggleLabel("Произвольный период истории",customPeriod) {customPeriod=it}
                    if(customPeriod) {
                        Field(from,"С · ДД.ММ.ГГГГ") {from=it}
                        Field(to,"По · ДД.ММ.ГГГГ") {to=it}
                    } else Field(year,"Год или пусто для всех дат") {year=it}
                    val range=runCatching {
                        if(customPeriod) historyRange("",from,to) else historyRange(year,"","")
                    }.getOrNull()
                    if(range==null) {Text("Проверьте год или границы периода");return@Sheet}
                    val review=remember(s,client,range) {s.historyFor(client,range)}
                    val summary=review.figures
                    Text("Исполнено за период · "+rubles(summary.delivered.sumKnown()))
                    Text("Поступило за период · "+rubles(summary.received.sumKnown()))
                    val dueAtEnd=(summary.open+summary.carried).sumKnown()
                    Text("На конец периода · долг "+rubles(dueAtEnd)+" · аванс "+rubles(summary.advances.sumKnown()))
                    for(row in summary.carried) {
                        Text("До переноса · "+TradeKey.parse(row.settlement).reference+" · на конец периода "+rubles(row.value))
                    }
                    for(row in summary.open) TextButton({deal=row.document;go("deal")}) {
                        Text("Осталось · "+caption(row.document)+" · "+rubles(row.value))
                    }
                    for(row in summary.advances) Text("Свободный аванс · "+dateLabel(row.day)+" · "+rubles(row.value))
                    if(review.reminders.isNotEmpty()) Text("Активные напоминания за все даты")
                    for(n in review.reminders) TextButton({deal=n.deal;go("deal")}) {
                        Text(n.due.replace("T"," ")+" · "+n.note+" · "+caption(n.deal))
                    }
                    for(h in review.orders) {
                        TextButton({order=h.id;go("order")}) {Text("Заказ "+h.id.take(6)+" · "+dateLabel(h.day)+" · "+h.note)}
                    }
                    for((unit,qty) in summary.quantities) Text("Исполнено · "+qty.label()+" "+unit)
                    for(x in summary.delivered.asReversed()) TextButton({deal=x.document;go("deal")}) {
                        Text(dateLabel(x.day)+" · Исполнение · "+caption(x.document)+" · "+rubles(x.value))
                    }
                    for(x in review.work) TextButton({deal=x.reference;go("deal")}) {
                        Text(dateLabel(x.day)+" · "+x.activity+" · "+(x.minutes?.let {"$it мин"} ?: "Время не указано"))
                    }
                    val due=summary.open.associate {it.document to it.value}
                    for(h in review.deals) {
                        TextButton({deal=h.id;go("deal")}) {Text(h.caption()+" · "+rubles(s.dealTotal(h))+" · долг на конец "+rubles(due[h.id] ?: 0L))}
                    }
                    val credits=summary.advances.associate {it.document to it.value}
                    for(payment in summary.received.sortedByDescending {it.day}) {
                        val link=s.receipts.getValue(payment.document)
                        HorizontalDivider()
                        Text(dateLabel(payment.day)+" · "+rubles(payment.value)+" · свободно на конец "+rubles(credits[link.document] ?: 0L))
                        for(a in review.credits[link.document].orEmpty()) Text("Зачтено "+display(a.amount)+" ₽ · "+caption(a.deal))
                        TextButton({correcting=link.document;go("correct")}) {Text("Исправить дату или сумму")}
                        TextButton({correcting=link.document;go("unlink")}) {Text("Снять зачёты и отвязать")}
                    }
                }
                "deal"->if(d!=null) {
                    val r=s.result(d)
                    Text(d.caption(),style=MaterialTheme.typography.titleMedium)
                    Text(d.note)
                    for(l in s.sold(deal)) {
                        val name=d.service.ifBlank {s.trade.item(l.variant).name}
                        Text(name+" · "+l.quantity+" "+l.unit+" × "+l.price+" ₽ · осталось "+s.pending(l).label())
                    }
                    Text("Стоимость "+display(r.total)+" ₽ · получено "+display(r.paid)+" ₽ · долг "+display(r.due)+" ₽")
                    Text("Исполнение · "+(r.fulfilled?.let(::dateLabel) ?: "не завершено"))
                    Text("Полная оплата · "+(r.paidOn?.let(::dateLabel) ?: "ожидается"))
                    Text((r.recognized?.let {"Прибыль на "+dateLabel(it)} ?: "Ожидаемая прибыль")+" · "+
                        (r.expected?.let {display(it)+" ₽"} ?: "нет данных"))
                    Text("За час · "+(r.hourly?.let {display(it)+" ₽"} ?: "нет данных"))
                    val rate=s.shop.goal
                    val hourly=r.hourly
                    if(rate!=null && hourly!=null) Text("Отклонение от цели "+display(hourly-rate)+" ₽/ч")
                    if(d.freight>0) {
                        Text("Перевозчик "+d.carrier+" · "+display(d.freight)+" ₽"+d.perKg()?.let {" · "+display(it)+" ₽/кг"}.orEmpty())
                        if(d.clientPays) Text("Клиент оплачивает напрямую") else {
                            val paid=s.trade.data.paid(deal,OUTBOUND_FREIGHT,s.trade.book)
                            Text("Возмещение "+display(d.compensation)+" ₽ · свои затраты "+display(d.shipping-d.compensation)+" ₽")
                            Text("Перечислено перевозчику · "+rubles(paid))
                            for(link in s.trade.data.links.filter {it.bill==deal && it.role==OUTBOUND_FREIGHT}) key(link.document) {
                                val p=s.cash.getValue(link.document)
                                val name=s.trade.book.wallets.first {it.id==p.wallet}.name
                                Text(dateLabel(p.revision.day)+" · "+name+" · "+rubles(-p.amount))
                                var confirm by remember {mutableStateOf(false)}
                                TextButton({confirm=true}) {Text("Снять привязку платежа")}
                                if(confirm) AlertDialog(onDismissRequest={confirm=false},
                                    title={Text("Снять привязку доставки?")},
                                    text={Text("Деньги на счёт не вернутся. Расход попадёт в общие затраты ИП. Если это тот же платёж, свяжите его заново, чтобы избежать двойного учёта.")},
                                    confirmButton={TextButton({confirm=false;write("deal") {sales.releaseFreight(link)}},enabled=!busy) {Text("Снять привязку")}},
                                    dismissButton={TextButton({confirm=false}) {Text("Назад")}})
                            }
                            if(paid<d.shipping) OutlinedButton({go("freight")}) {Text("Перевозчику осталось "+display(d.shipping-paid)+" ₽")}
                        }
                    }
                    for(h in s.data.transfers.filter {it.deal==deal}) {
                        Text(dateLabel(h.day)+" · "+s.data.delivered.filter {it.delivery==h.id}.joinToString {it.quantity+" "+it.unit})
                        for(m in s.stock.moves.filter {it.reference==h.id})
                            Text(s.trade.item(s.items.getValue(m.item).variant).name+" · "+m.item.take(6)+" · "+(number(m.before)-number(m.after)).label())
                    }
                    if(r.due>0) OutlinedButton({go("notice")}) {
                        Text(s.data.notices.firstOrNull {it.deal==deal && !it.closed}?.let {"Перенести · "+it.due} ?: "Напомнить об оплате")
                    }
                    if(r.fulfilled==null) Button({go("delivery")}) {Text(if(d.service.isBlank()) "Отгрузить" else "Отметить выполнение")}
                    if(r.due>0) Button({go("receipt")}) {Text("Принять оплату")}
                    OutlinedButton({go("time")}) {Text("Добавить работу")}
                    for(t in s.shop.times.filter {it.reference==deal}) Text(dateLabel(t.day)+" · "+t.activity+" · "+(t.minutes?.let {"$it мин"} ?: "нет данных"))
                    for(a in s.data.credits.filter {it.deal==deal}) Text(dateLabel(s.cash.getValue(a.document).revision.day)+" · "+display(a.amount)+" ₽")
                }
            }
            if(busy) LinearProgressIndicator()
            if(problem.isNotBlank()) Text(problem,color=MaterialTheme.colorScheme.error)
        }
    }
}
