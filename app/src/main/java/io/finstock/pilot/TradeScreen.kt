package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.room.withTransaction
import java.time.LocalDate
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun PilotDb.tradingState()=withTransaction {
    TradeState(tradeDao().trading(),stockDao().snapshot(catalogDao().catalog()),journal().ledger(),taxDao().payments().map {it.document}.toSet(),
        journal().tradeOpeningChanges().groupBy {it.source.removePrefix(TRADE_CHANGE_SOURCE)})
}

@Composable
fun TradeScreen(db:PilotDb,request:SupplyRequest?=null,initialBill:String="",close:()->Unit) {
    val scope=journalScope()
    var state by remember { mutableStateOf<TradeState?>(null) }
    var mode by remember { mutableStateOf(if(initialBill.isNotBlank()) "invoice" else if(request==null) "list" else "new") }
    val lookup=remember {PurchaseLookup()}
    var party by remember { mutableStateOf<Party?>(null) }
    var search by remember {mutableStateOf("")}
    var through by remember {mutableStateOf("")}
    var fromHistory by remember {mutableStateOf(false)}
    var advance by remember {mutableStateOf("")}
    var bill by remember { mutableStateOf(initialBill) }
    var role by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val purchases=remember { Purchases(db) }
    fun write(next:String,action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {
                action()
                state=db.tradingState()
                mode=next;problem=""
            } catch (_:Exception) {
                problem=if(next=="opening") "Не удалось записать долг. Снова откройте закупки и сверьте остаток, номер и платежи."
                    else "Проверьте суммы, получателя, доступность платежа и актуальность документа."
            } finally {busy=false}
        }
    }
    DisposableEffect(Unit) {
        val job=scope.launch {
            try {
                if(request!=null) db.catalogDao().seed()
                state=db.tradingState()
            }
            catch (_:Exception) {problem="Не удалось загрузить закупки."}
        }
        onDispose {job.cancel()}
    }
    fun back() {
        if(busy || lookup.busy) return
        problem=""
        if(lookup.page!=null) {lookup.page=null;return}
        when(mode) {
            "list"->close()
            "invoice"->if(initialBill.isNotEmpty() && bill==initialBill) close()
                else mode=if(fromHistory) "supplier" else "list"
            "payment","update"->mode="invoice"
            "allocate","advance"->mode="payments"
            "party"->mode="contacts"
            "opening"->mode=if(fromHistory) "supplier" else "contacts"
            "supplier"->{fromHistory=false;mode="contacts"}
            else->mode="list"
        }
    }
    BackHandler {back()}
    key(mode) {
        Sheet {
            TextButton({back()}) {Text("Назад")}
            if(problem.isNotBlank()) Text(problem,color=MaterialTheme.colorScheme.error)
            val s=state ?: return@Sheet
            val data=s.data
            val h=data.latest.firstOrNull { it.id==bill }
            val invoice=h?.let(data::invoice)
            when(mode) {
                "payments"-> SupplierPayments(s,{mode="advance"}) {advance=it;mode="allocate"}
                "advance"->NewAdvance(s) {id,p->write("allocate") {advance=db.supplierAdvance(id,p)}}
                "allocate"->AllocatePayment(s,advance,busy,
                    {old,parts->write("payments") {db.distributeSupplierPayment(advance,old,parts)}},
                    {link->write("payments") {db.unlinkAdvance(link)}})
                "opening" -> {
                    val contact=requireNotNull(party)
                    OpeningEditor(db,s,contact,busy) {action->write("opening",action)}
                }
                "supplier" -> SupplierHistoryPanel(s,requireNotNull(party),through,{through=it},
                    {mode="opening"},{bill=it;mode="invoice"})
                "contacts" -> {
                    Text("Контрагенты",style=MaterialTheme.typography.titleLarge)
                    Button({party=Party(uid(),"");mode="party"}) {Text("Новый контакт")}
                    Field(search,"Имя, телефон, город или адрес") {search=it}
                    val byParty=remember(data) {
                        data.latest.flatMap {h->listOfNotNull(h.supplier,h.carrier).distinct().map {it to h}}
                            .groupBy({it.first},{it.second})
                    }
                    val matches=remember(data,search) {data.directory.filter {it.matches(search)}}
                    if(matches.isEmpty()) Text("Контрагенты не найдены")
                    for(p in matches) {
                        HorizontalDivider()
                        TextButton({party=p;mode="party"}) {Text(p.name)}
                        TextButton({party=p;mode="opening"}) {Text("Долги до переноса")}
                        Text(listOf(p.city,p.phone,p.channel).filter { it.isNotBlank() }.joinToString(" · "))
                        val bills=byParty[p.id].orEmpty()
                        if(p.supplier || p.id in s.supplierHistoryIds) TextButton({
                            party=p;fromHistory=true;mode="supplier"
                        }) {Text("Расчёты по закупкам")}
                        for(order in bills)
                            TextButton({bill=order.id;mode="invoice";fromHistory=false}) {Text(dateLabel(order.day)+" · "+order.id.take(8))}
                    }
                }
                "party" -> PartyEditor(requireNotNull(party),data.directory) {p->write("contacts") {db.tradeDao().saveParty(p)}}
                "new" -> PurchaseEditor(s,request,db,lookup,busy,{state=it;problem=""}) {header,parts,payments->write("invoice") {
                    purchases.receive(header,parts,payments);bill=header.id
                }}
                "payment" -> PaymentEditor(s,role,requireNotNull(invoice).amount(role)-data.paid(bill,role,s.book)) {
                    write("invoice") {purchases.pay(bill,it)}
                }
                "update" -> if(invoice!=null) {
                    var received by remember { mutableStateOf(dateLabel(h.day)) }
                    val effective=runCatching {parseDate(received)}.getOrNull()
                    val firstIssue=remember(s,bill) {
                        val units=s.stock.moves.filter {it.reason==RECEIPT && it.reference==bill}.map {it.item}.toSet()
                        s.stock.moves.filter {it.item in units && it.reason!=RECEIPT}.minOfOrNull {it.day}
                    }
                    val validDate=effective!=null && (firstIssue==null || effective<=firstIssue)
                    var amounts by remember {mutableStateOf(invoice.lines.map {display(it.total)})}
                    var weights by remember {mutableStateOf(invoice.lines.map {it.kg})}
                    var freight by remember {mutableStateOf(display(h.freight))}
                    var carrier by remember {mutableStateOf(h.carrier)}
                    var why by remember {mutableStateOf("")}
                    Text("Новая оценка · версия "+(h.version+1),style=MaterialTheme.typography.titleLarge)
                    Field(received,"Дата приёмки · ДД.ММ.ГГГГ") {received=it}
                    if(!validDate) Text(if(effective==null) "Проверьте дату" else
                        "Первое выбытие "+dateLabel(requireNotNull(firstIssue))+". Укажите дату не позднее этого дня.")
                    else if(effective!=h.day) Text("Остатки пересчитаются с новой даты. Даты платежей останутся прежними.")
                    invoice.lines.forEachIndexed { index,row->
                        Field(amounts[index],s.item(row.variant).name+" · сумма, ₽") {value->
                            amounts=amounts.toMutableList().apply { set(index,value) }
                        }
                        val unit=s.catalog.typeOf(s.item(row.variant)).unit
                        if(s.catalog.units.first {it.symbol==unit}.dimension=="Масса")
                            Text("Масса по количеству · "+row.kg+" кг")
                        else Field(weights[index],"Масса строки, кг") {value->
                            weights=weights.toMutableList().apply { set(index,value) }
                        }
                    }
                    Field(freight,"Доставка, ₽") {freight=it}
                    Choice("Перевозчик",carrier,listOf(null)+s.suppliers.map {it.id},s::name) {carrier=it}
                    Field(why,"Причина изменения") {why=it}
                    val input=runCatching {
                        require(validDate && why.isNotBlank() && amounts.none {it.isBlank()})
                        RevisionInput(bill,h.version,amounts.map(::moneyOrZero),weights,moneyOrZero(freight),
                            carrier,why,requireNotNull(effective))
                    }.getOrNull()
                    var reviewed by remember { mutableStateOf<PurchaseReview?>(null) }
                    val current=reviewed?.takeIf {it.input==input}
                    OutlinedButton({
                        if(input!=null && !busy) {
                            reviewed=null
                            write("update") {reviewed=db.purchaseReview(input)}
                        }
                    },enabled=input!=null && !busy) {Text("Проверить влияние на склад и продажи")}
                    if(current!=null) {
                        Text("Затронутые документы",style=MaterialTheme.typography.titleMedium)
                        for(line in current.affected) Text(line)
                        Button({
                            reviewed=null
                            write("invoice") {db.purchaseReview(current.input,current)}
                        },enabled=!busy) {Text("Подтвердить пересчёт")}
                    }
                }
                "invoice" -> if(h!=null && invoice!=null) {
                    Text(s.name(h.supplier),style=MaterialTheme.typography.titleLarge)
                    Text(dateLabel(h.day)+" · № "+h.id.take(8)+" · версия "+h.version)
                    Text(s.places.firstOrNull { it.id==h.place }?.name ?: "Архив склада")
                    if(h.note.isNotBlank()) Text(h.note)
                    if(h.orderRef.isNotEmpty()) Text("Заказ · "+h.orderRef)
                    for(kind in listOf("Товар","Доставка")) {
                        val total=invoice.amount(kind)
                        val remaining=total-data.paid(bill,kind,s.book)
                        HorizontalDivider()
                        Text(kind+" · "+display(total)+" ₽",style=MaterialTheme.typography.titleMedium)
                        if(kind=="Доставка" && h.carrier!=null) Text(s.name(h.carrier))
                        Text("Осталось оплатить "+display(remaining)+" ₽")
                        if(remaining>0L) Button({role=kind;mode="payment"}) {Text("Внести платёж")}
                        for(part in data.shares.filter {it.bill==bill && it.role==kind}) {
                            Text("Зачтено из аванса "+part.document.take(8)+" · "+rubles(part.amount))
                        }
                        for(link in data.links.filter { it.bill==bill && it.role==kind }) {
                            val row=s.book.live.firstOrNull {it.revision.document==link.document} ?: continue
                            Text(dateLabel(row.revision.day)+" · "+link.describePayment(row,s.book))
                            TextButton({write("invoice") {db.tradeDao().detach(link.document)}}) {Text("Отвязать без возврата денег")}
                        }
                    }
                    TextButton({mode="update"}) {Text("Уточнить стоимость и доставку")}
                    val stock=s.stock.active().associateBy {it.item.id}
                    for(line in invoice.lines) {
                        HorizontalDivider()
                        val variant=s.item(line.variant)
                        val unit=s.catalog.typeOf(variant).unit
                        Text(variant.name+" · "+line.batch,style=MaterialTheme.typography.titleMedium)
                        Text("Товар "+display(line.total)+" ₽ · доставка "+(line.shipping?.let(::display) ?: "не распределена"))
                        if(line.kg.isNotBlank()) Text("Масса строки · "+line.kg+" кг")
                        else if(line.shipping==null) Text("Не указана масса строки")
                        for(m in s.stock.moves.filter {it.action==bill+"/"+line.position}) {
                            Text(m.item.take(8)+" · "+m.after+" "+unit+" · "+(m.amount?.let {display(it)+" ₽"} ?: "Стоимость неизвестна"))
                            Text("Осталось "+(stock[m.item]?.quantity?.label() ?: "0")+" "+unit)
                        }
                    }
                    Text("Версии оценки",style=MaterialTheme.typography.titleMedium)
                    for(version in data.purchases.filter { it.id==bill }) Text("№"+version.version+" · "+dateLabel(version.day)+" · товар "+
                        display(data.invoice(version).amount("Товар"))+" · доставка "+display(version.freight)+" · "+version.reason)
                }
                "compare" -> Comparison(db)
                else -> {
                    Text("Закупки",style=MaterialTheme.typography.headlineSmall)
                    Button({mode="payments"}) {Text("Авансы и общие платежи")}
                    Button({write("new") {db.catalogDao().seed()}},enabled=!busy) {Text("Новая закупка")}
                    TextButton({mode="contacts"}) {Text("Контрагенты")}
                    TextButton({mode="compare"}) {Text("Сравнить методы оценки")}
                    if(data.latest.isEmpty()) Text("Нет поступлений по закупкам")
                    for(order in data.latest.sortedByDescending {it.day}) {
                        HorizontalDivider()
                        TextButton({bill=order.id;mode="invoice"}) {Text(dateLabel(order.day)+" · "+s.name(order.supplier))}
                        val amount=data.invoice(order).amount("Товар")+order.freight
                        Text(display(amount)+" ₽ · долг "+display(amount-data.paid(order.id,"Товар",s.book)-data.paid(order.id,"Доставка",s.book))+" ₽")
                    }
                }
            }
        }
    }
}

@Composable
private fun Comparison(db:PilotDb) {
    val source by rememberLoad<Result<Analytics>>(db) {
        withContext(Dispatchers.IO) {runCatching {db.analytics()}}
    }
    val ready=source
    if(ready==null) {LinearProgressIndicator();return}
    val model=ready.getOrNull()
    if(model==null) {
        Text("Не удалось загрузить движения. Откройте сравнение заново.",color=MaterialTheme.colorScheme.error)
        return
    }
    val s=model.sales.trade
    val items=remember(model) {
        val ids=s.stock.items.mapTo(hashSetOf()) {it.variant}
        s.catalog.variants.filter {it.id in ids}
    }
    if(items.isEmpty() || s.places.isEmpty()) {Text("Добавьте остатки.");return}
    var v by remember {mutableStateOf(items.first())}
    var place by remember {mutableStateOf(s.places.first())}
    var date by remember {mutableStateOf(dateLabel(LocalDate.now().toString()))}
    var revenue by remember {mutableStateOf("")}
    Text("Сравнение методов",style=MaterialTheme.typography.titleLarge)
    Text("Выбытия выбранной позиции по указанную дату. Перемещения меняют остаток склада и не входят в списание. Пробная выручка не сохраняется.")
    Choice("Склад",place,s.places,{it.name}) {place=it}
    Choice("Позиция",v,items,{it.name+" "+s.stock.label(it)}) {v=it}
    Field(date,"По дату") {date=it}
    Field(revenue,"Выручка за выбранные выбытия, ₽") {revenue=it}
    Text("Выпуск пересчитывается по стоимости сырья. Сверяйте остаток с отчётом по складу на ту же дату.")
    val until=runCatching {parseDate(date)}.getOrNull()
    if(until==null) {Text("Проверьте дату.");return}
    val itemId=v.id
    val site=place.id
    val selection by rememberLoad<Result<List<CostResult>>>(model,itemId,site,until) {
        withContext(Dispatchers.Default) {runCatching {model.compareCosts(itemId,site,until)}}
    }
    val current=selection
    if(current==null) {LinearProgressIndicator();return}
    val amounts=current.getOrNull()
    if(amounts==null) {
        Text("Не удалось рассчитать стоимость. Проверьте движения товара.",color=MaterialTheme.colorScheme.error)
        return
    }
    // Entering revenue must not trigger another warehouse replay.
    val results=runCatching {
        val input=if(revenue.isBlank()) null else moneyOrZero(revenue)
        amounts.map {it.copy(revenue=input)}
    }.getOrNull()
    if(results==null) {Text("Проверьте сумму выручки.");return}
    for(r in results) {
        HorizontalDivider()
        Text(r.method,style=MaterialTheme.typography.titleMedium)
        Text("Списано "+rubles(r.used)+" · остаток "+rubles(r.left))
        r.profit?.let { value->
            Text("Прибыль "+rubles(value)+results.first().profit?.let {" · разница "+rubles(Math.subtractExact(value,it))}.orEmpty())
        }
    }
}
