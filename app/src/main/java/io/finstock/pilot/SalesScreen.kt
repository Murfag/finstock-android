package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
fun SalesScreen(db:PilotDb,close:()->Unit) {
    val scope=journalScope()
    val sales=remember {Sales(db)}
    var data by remember {mutableStateOf<SalesState?>(null)}
    var page by remember {mutableStateOf("list")}
    var query by remember {mutableStateOf("")}
    var year by remember {mutableStateOf(LocalDate.now().year.toString())}
    var client by remember {mutableStateOf("")}
    var edit by remember {mutableStateOf<Party?>(null)}
    var deal by remember {mutableStateOf("")}
    var order by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    var problem by remember {mutableStateOf("")}
    var unlink by remember {mutableStateOf("")}
    fun go(next:String) {page=next;problem=""}
    fun write(next:String,action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {
                action()
                data=db.salesState()
                go(next)
            } catch(_:Exception) {
                problem="Проверьте данные, единицы, доступность товара и суммы. Зачёт не может превышать долг или свободный аванс."
            } finally {busy=false}
        }
    }
    DisposableEffect(Unit) {
        val job=scope.launch {try {data=db.salesState()} catch(_:Exception) {problem="Не удалось открыть список клиентов"}}
        onDispose {job.cancel()}
    }
    fun back() {
        if(busy) return
        when(page) {
            "list"->close()
            "client"->{client="";go("list")}
            "party"->go(if(client.isBlank()) "list" else "client")
            "delivery","time","receipt"->go(if(deal.isBlank()) "client" else "deal")
            else->{deal="";go("client")}
        }
    }
    BackHandler {back()}
    if(unlink.isNotEmpty()) AlertDialog(onDismissRequest={unlink=""},title={Text("Снять все зачёты платежа?")},
        text={Text("Деньги останутся на счёте. Долги и прибыль будут пересчитаны. Для возврата измените операцию в журнале.")},
        confirmButton={TextButton({val id=unlink;unlink="";write("client") {sales.release(id)}}) {Text("Снять зачёты")}},
        dismissButton={TextButton({unlink=""}) {Text("Назад")}})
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
            if(c!=null && page!="party") Text(c.name,style=MaterialTheme.typography.titleLarge)
            when(page) {
                "list"-> {
                    Text("Продажи и услуги",style=MaterialTheme.typography.headlineSmall)
                    Field(query,"Имя, телефон, город, площадка") {query=it}
                    Button({edit=Party(uid(),query,supplier=false,customer=true);go("party")}) {Text("Добавить клиента")}
                    for(p in s.trade.data.directory.filter {it.matches(query)}) {
                        TextButton({
                            if(p.customer) {client=p.id;go("client")}
                            else {edit=p.copy(customer=true);go("party")}
                        }) {Text(p.name+" · "+if(p.customer) listOf(p.city,p.phone,p.organization).filter {it.isNotBlank()}.joinToString(" · ") else "Добавить роль покупателя")}
                    }
                }
                "party"->PartyEditor(requireNotNull(edit),s.trade.data.directory) {row->
                    write(if(row.customer) "client" else "list") { db.tradeDao().saveParty(row);client=if(row.customer) row.id else "" }
                }
                "service"->ServiceForm(s,client,::create)
                "receipt"->ReceiptForm(s,client,deal) {input,doc,parts->write(if(deal.isBlank()) "client" else "deal") {
                    if(input!=null) sales.receipt(client,input,parts) else sales.assign(requireNotNull(doc),parts)
                }}
                "delivery"->DeliveryForm(s,requireNotNull(d)) {row,used,partial->write("deal") {sales.deliver(row,used,partial)}}
                "time"->TimeForm(deal,s.shop.times) {write("deal") {db.workshopDao().record(it)}}
                "client"->if(c!=null) {
                    Text(listOf(c.organization,c.phone,c.address,c.city,c.source,c.channel,c.note).filter {it.isNotBlank()}.joinToString(" · "))
                    TextButton({edit=c;go("party")}) {Text("Изменить контакт")}
                    Button({go("service")}) {Text("Новая услуга")}
                    OutlinedButton({deal="";go("receipt")}) {Text("Платёж или аванс")}
                    val debt=history.fold(0L) {a,h->Math.addExact(a,s.result(h).due)}
                    Text("Долг покупателя "+display(debt)+" ₽",style=MaterialTheme.typography.titleMedium)
                    if(c.supplier) {
                        val t=s.trade.data
                        val owed=t.latest.sumOf {h->
                            val invoice=t.invoice(h)
                            (if(h.supplier==client) invoice.amount("Товар")-t.paid(h.id,"Товар",s.trade.book) else 0L)+
                                (if(h.carrier==client) h.freight-t.paid(h.id,"Доставка",s.trade.book) else 0L)
                        }
                        Text("Наш долг поставщику "+display(owed)+" ₽")
                    }
                    Field(year,"Год или пусто для всех дат") {year=it}
                    val shipments=s.data.transfers.filter {h->history.any {it.id==h.deal} && h.day.startsWith(year)}
                    val quantities=s.data.delivered.filter {l->shipments.any {it.id==l.delivery}}.groupBy {it.unit}
                    for((unit,rows) in quantities) Text("Исполнено · "+rows.fold(java.math.BigDecimal.ZERO) {a,l->a+number(l.quantity)}.label()+" "+unit)
                    for(x in shipments) TextButton({deal=x.deal;go("deal")}) {Text(dateLabel(x.day)+" · Исполнение · "+caption(x.deal))}
                    for(h in history.filter {it.day.startsWith(year)}) {
                        val r=s.result(h)
                        TextButton({deal=h.id;go("deal")}) {Text(h.caption()+" · "+display(r.total)+" ₽ · долг "+display(r.due)+" ₽")}
                    }
                    for(link in s.receipts.values.filter {it.party==client}) {
                        val cash=s.cash.getValue(link.document)
                        if(!cash.revision.day.startsWith(year)) continue
                        HorizontalDivider()
                        Text(dateLabel(cash.revision.day)+" · "+display(cash.amount)+" ₽ · свободно "+display(s.advance(link.document))+" ₽")
                        for(a in s.data.credits.filter {it.document==link.document}) Text("Зачтено "+display(a.amount)+" ₽ · "+caption(a.deal))
                        TextButton({unlink=link.document}) {Text("Снять зачёты и отвязать")}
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
