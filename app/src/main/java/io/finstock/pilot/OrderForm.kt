package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
fun GoodsForm(s:SalesState,client:String,orderId:String,ordering:Boolean,save:(CustomerOrder?,Deal?,List<Sold>)->Unit) {
    val id=remember {uid()}
    val template=s.data.ordered.filter {it.orderId==orderId && s.outstanding(it).signum()>0}
    val items=s.stock.catalog.variants.filter {v-> !v.archived && s.stock.catalog.typeOf(v).role!="Услуга" &&
        (orderId.isEmpty() || template.any {it.variant==v.id}) }
    if(items.isEmpty()) {Text(if(orderId.isEmpty()) "Добавьте товар в каталог" else "Все позиции уже распределены по продажам");return}
    var day by remember {mutableStateOf(todayLabel())}
    var due by remember {mutableStateOf("")}
    var note by remember {mutableStateOf("")}
    var search by remember {mutableStateOf("")}
    var v by remember {mutableStateOf(items.first())}
    val type=s.stock.catalog.typeOf(v)
    val existing=template.find {it.variant==v.id}
    val at=runCatching {parseDate(day)}.getOrDefault("")
    val previous=s.personal(client,v.id,type.unit,at)
    var price by remember(v,previous) {mutableStateOf(existing?.price ?: previous?.amount ?: v.price.takeIf {v.priceUnit==type.unit}.orEmpty())}
    var qty by remember(v) {mutableStateOf(existing?.let {s.outstanding(it).label()}.orEmpty())}
    var lines by remember {mutableStateOf(emptyList<Sold>())}
    var clientPays by remember {mutableStateOf(false)}
    var freight by remember {mutableStateOf("")}
    var refund by remember {mutableStateOf("")}
    var carrier by remember {mutableStateOf("")}
    var weight by remember {mutableStateOf("")}
    var error by remember {mutableStateOf(false)}
    Text(if(ordering) "Новый заказ" else "Продажа",style=MaterialTheme.typography.titleLarge)
    Field(day,"Дата согласования") {day=it}
    if(ordering) Field(due,"Срок · ДД.ММ.ГГГГ") {due=it}
    Field(note,"Описание и условия доставки") {note=it}
    for(line in lines) {
        Text(s.trade.item(line.variant).name+" · "+line.quantity+" "+line.unit+" × "+line.price+" ₽")
        TextButton({lines=lines-line}) {Text("Убрать")}
    }
    HorizontalDivider()
    Field(search,"Поиск позиции") {search=it}
    Choice("Товар",v,items.filter {it.name.contains(search,true) || s.stock.label(it).contains(search,true)},
        {it.name+" · "+s.stock.label(it)}) {v=it}
    if(existing!=null) Text("Осталось распределить "+s.outstanding(existing).label()+" "+type.unit)
    else if(previous!=null) Text("Последняя цена "+previous.amount+" ₽ от "+dateLabel(previous.day))
    Field(qty,"Количество, "+type.unit) {qty=it}
    Field(price,"Цена за "+type.unit+", ₽") {price=it}
    OutlinedButton({
        try {
            val part=Sold(id,v.id,qty,price,type.unit)
            require(s.stock.catalog.units.first {it.symbol==type.unit}.read(qty).signum()>0 && part.total()>0)
            require(existing==null || s.outstanding(existing)>=number(qty))
            lines=lines.filterNot {it.variant==v.id}+part
            error=false
        } catch(_:Exception){error=true}
    }) {Text(if(lines.any {it.variant==v.id}) "Заменить строку" else "Добавить строку")}
    Text("Указано строк "+lines.size+" · "+display(lines.sumOf {it.total()})+" ₽")
    if(!ordering) {
        ToggleLabel("Клиент платит перевозчику напрямую",clientPays) {clientPays=it}
        Field(carrier,"Перевозчик") {carrier=it}
        Field(freight,"Стоимость доставки, ₽") {freight=it}
        if(!clientPays) Field(refund,"Возмещает клиент, ₽") {refund=it}
        Field(weight,"Вес отправления, кг") {weight=it}
    }
    Button({
        try {
            if(ordering) save(CustomerOrder(id,client,parseDate(day),if(due.isBlank()) "" else parseDate(due),note),null,lines)
            else save(null,Deal(id,client,parseDate(day),note,orderId,freight=moneyOrZero(freight),carrier=carrier,
                compensation=if(clientPays) 0 else moneyOrZero(refund),clientPays=clientPays,kg=weight),lines)
        } catch(_:Exception) {error=true}
    },enabled=lines.isNotEmpty()) {Text(if(ordering) "Сохранить заказ" else "Открыть продажу")}
    if(error) Text("Проверьте даты, количество и цену")
}

@Composable
fun FreightForm(s:SalesState,d:Deal,done:(SettlementInput)->Unit) {
    val paid=s.trade.data.paid(d.id,OUTBOUND_FREIGHT,s.trade.book)
    val left=d.shipping-paid
    if(left<=0 || s.trade.accounts.isEmpty()) return
    var wallet by remember {mutableStateOf(s.trade.accounts.first())}
    var day by remember {mutableStateOf(todayLabel())}
    var amount by remember {mutableStateOf(display(left))}
    var error by remember {mutableStateOf(false)}
    Choice("Счёт",wallet,s.trade.accounts,{it.name}) {wallet=it}
    Field(day,"Дата расчёта с перевозчиком") {day=it}
    Field(amount,"Оплата доставки, ₽") {amount=it}
    Button({
        try {done(SettlementInput(OUTBOUND_FREIGHT,parseDate(day),minor(amount),wallet.id))}
        catch(_:Exception) {error=true}
    }) {Text("Оплатить перевозчику")}
    if(error) Text("Проверьте дату и сумму")
}
