package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

internal data class PickedUnit(val id:String,val variant:String,val place:String,val amount:String)

internal fun OnHand.pick()=PickedUnit(item.id,item.variant,item.place,quantity.label())

internal fun List<PickedUnit>.quantity():String {
    require(distinctBy {it.id}.size==size && map {it.variant}.distinct().size<=1)
    return if(isEmpty()) "" else fold(java.math.BigDecimal.ZERO) {sum,x->sum+number(x.amount)}.label()
}

internal data class RollPrice(val total:Long,val perKg:String?)

// A fixed price per roll can be represented by one per-kg rate only when
// the selected weights agree and no rounding of the rate is necessary.
internal fun List<PickedUnit>.fromRollPrice(price:String):RollPrice {
    val amount=number(price,6)
    require(amount.signum()>0 && isNotEmpty())
    val weight=number(quantity())
    require(all {number(it.amount).signum()>0})
    val total=Sold("",first().variant,size.toString(),price,"рулон").total()
    val rate=if(all {number(it.amount).compareTo(number(first().amount))==0}) runCatching {
        val exact=(amount*size.toBigDecimal()).divide(weight,6,java.math.RoundingMode.UNNECESSARY)
        val result=number(exact.label(),6).label()
        require(Sold("",first().variant,quantity(),result,"кг").total()==total)
        result
    }.getOrNull() else null
    return RollPrice(total,rate)
}

// This suggestion is scoped to the currently opened sale. It is not a reservation.
internal fun SalesState.reviewSelection(deal:String,chosen:List<PickedUnit>):List<PickedUnit> {
    if(chosen.isEmpty()) return emptyList()
    val available=stock.active().associateBy {it.item.id}
    val lines=sold(deal).associateBy {it.variant}
    return chosen.groupBy {it.variant}.flatMap { (id,group)->
        val line=lines[id] ?: return@flatMap emptyList<PickedUnit>()
        if(group.any {available[it.id]?.pick()!=it} || number(group.quantity())>pending(line)) emptyList()
        else group
    }
}

@Composable
internal fun GoodsForm(s:SalesState,client:String,orderId:String,ordering:Boolean,save:(CustomerOrder?,Deal?,List<Sold>,List<PickedUnit>)->Unit) {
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
    val mustPick=!ordering && type.individual && !type.partialSale
    val existing=template.find {it.variant==v.id}
    val at=runCatching {parseDate(day)}.getOrDefault("")
    val previous=s.personal(client,v.id,type.unit,at)
    val units=remember(v,s.stock.catalog.units) {s.stock.catalog.priceUnits(v)}
    val suggested=remember(v,units) {if(v.priceUnit==type.unit) v.price else units?.stockPrice(v.price)}
    var price by remember(v,previous) {mutableStateOf(existing?.price ?: previous?.amount ?: suggested.orEmpty())}
    var input by remember(v) {mutableStateOf(if(mustPick) "" else existing?.let {s.outstanding(it).label()}.orEmpty())}
    var usePriceUnit by remember(v) {mutableStateOf(false)}
    val qty=if(usePriceUnit) units?.quantity(input).orEmpty() else input
    var picked by remember(v) {mutableStateOf(emptyList<PickedUnit>())}
    var usedRollPrice by remember(v,previous) {mutableStateOf(false)}
    fun clearRollPrice() {
        if(usedRollPrice) price=existing?.price ?: previous?.amount ?: suggested.orEmpty()
        usedRollPrice=false
    }
    var assigned by remember {mutableStateOf(emptyList<PickedUnit>())}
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
        TextButton({lines=lines-line;assigned=assigned.filterNot {it.variant==line.variant}}) {Text("Убрать")}
    }
    HorizontalDivider()
    Field(search,"Поиск позиции") {search=it}
    Choice("Товар",v,items.filter {it.name.contains(search,true) || s.stock.label(it).contains(search,true)},
        {it.name+" · "+s.stock.label(it)}) {v=it}
    if(existing!=null) Text("Осталось распределить "+s.outstanding(existing).label()+" "+type.unit)
    else if(previous!=null) Text("Последняя цена "+previous.amount+" ₽ от "+dateLabel(previous.day))
    if(type.individual && !type.partialSale) {
        var orderBy by remember(v) {mutableStateOf("По поступлению")}
        val options=remember(s,v,orderBy) {
            val all=s.stock.active().filter {it.item.variant==v.id}
            when(orderBy) {
                "Сначала меньше" -> all.sortedBy {it.quantity}
                "Сначала больше" -> all.sortedByDescending {it.quantity}
                else -> all.sortedBy {it.events.first().day}
            }
        }
        if(mustPick && options.isEmpty()) Text("Нет доступных экземпляров. Оформите заказ или зарегистрируйте поступление.")
        var show by remember(v) {mutableStateOf(false)}
        var limit by remember(v) {mutableIntStateOf(20)}
        if(options.isNotEmpty()) OutlinedButton({show=!show}) {
            Text(if(show) "Свернуть список" else "Выбрать экземпляры · "+options.size)
        }
        if(show) {
            Choice("Сортировка",orderBy,listOf("По поступлению","Сначала меньше","Сначала больше"),{it}) {orderBy=it}
            for(x in options.take(limit)) key(x.item.id) {
                val item=x.pick()
                val place=s.stock.places.first {it.id==item.place}
                val mark=if(x.partial) " · остаток" else ""
                val title=place.name+" · "+item.amount+" "+type.unit+" · "+item.id.take(6)+mark
                OutlinedButton({
                    clearRollPrice()
                    picked=if(item in picked) picked-item else picked+item
                    usePriceUnit=false
                    input=picked.quantity()
                }) {Text(if(item in picked) "Убрать · "+title else title)}
            }
            if(options.size>limit) TextButton({limit+=20}) {Text("Показать ещё")}
        }
        if(picked.isNotEmpty()) {
            val value=runCatching {Sold(id,v.id,qty,price,type.unit).total()}.getOrNull()
            Text("Выбрано "+picked.size+" экз. · "+qty+" "+type.unit+(value?.let {" · "+display(it)+" ₽"} ?: ""))
            Text(if(ordering) "В заказ войдёт количество. Резерв не создаётся."
                else "Выбор сохранится до выхода из продажи. Перед отгрузкой проверьте склад и экземпляры.")
            if(picked.map {it.place}.distinct().size>1) Text("Оформите отдельную отгрузку с каждого склада.")
        }
    }
    if(!mustPick) {
        if(units!=null && v.priceUnit!=type.unit) {
            val alternative=when {
                input.isBlank() -> ""
                usePriceUnit -> units.quantity(input)
                else -> PriceUnits(units.priced,units.stock).quantity(input)
            }
            TextButton({
                input=alternative.orEmpty()
                usePriceUnit=!usePriceUnit
            },enabled=alternative!=null) {Text("Переключить на · "+(if(usePriceUnit) type.unit else v.priceUnit))}
            if(alternative==null) Text("Для смены единицы исправьте или очистите количество")
        }
        Field(input,"Количество, "+(if(usePriceUnit) v.priceUnit else type.unit)) {clearRollPrice();input=it;picked=emptyList()}
        if(usePriceUnit && input.isNotBlank()) {
            if(qty.isBlank()) Text("Проверьте точность количества в "+type.unit,color=MaterialTheme.colorScheme.error)
            else Text("К отгрузке · "+qty+" "+type.unit)
        }
    } else if(picked.isEmpty()) Text("Для продажи выберите целые экземпляры")
    if(v.priceUnit!=type.unit && v.price.isNotBlank()) {
        val perRoll=if(v.priceUnit=="рулон" && type.unit=="кг" && type.individual && picked.isNotEmpty())
            runCatching {picked.fromRollPrice(v.price)}.getOrNull() else null
        val total=perRoll?.total ?: runCatching {units?.total(number(qty),v.price)}.getOrNull()
        Text("По каталогу · "+v.price+" ₽/"+v.priceUnit+(total?.let {" · "+display(it)+" ₽"} ?: ""))
        if(perRoll?.perKg!=null) TextButton({
            price=perRoll.perKg
            usedRollPrice=true
        }) {Text("Взять цену каталога · "+perRoll.perKg+" ₽/кг")}
        else if(suggested==null && existing==null && previous==null)
            Text("Точного пересчёта цены нет. Укажите согласованную цену за "+type.unit)
    }
    Field(price,"Цена за "+type.unit+", ₽") {usedRollPrice=false;price=it}
    OutlinedButton({
        try {
            require(!mustPick || (picked.isNotEmpty() && picked.quantity()==qty))
            val part=Sold(id,v.id,qty,price,type.unit)
            require(s.stock.catalog.units.first {it.symbol==type.unit}.read(qty).signum()>0 && part.total()>0)
            require(existing==null || s.outstanding(existing)>=number(qty))
            assigned=assigned.filterNot {it.variant==v.id}+picked
            lines=lines.filterNot {it.variant==v.id}+part
            error=false
        } catch(_:Exception){error=true}
    },enabled=(!mustPick || picked.isNotEmpty()) && (!usePriceUnit || qty.isNotEmpty())) {Text(if(lines.any {it.variant==v.id}) "Заменить строку" else "Добавить строку")}
    Text("Указано строк "+lines.size+" · "+display(lines.sumOf {it.total()})+" ₽")
    if(!ordering) {
        if(orderId.isNotBlank()) {
            val terms=s.data.orders.first {it.id==orderId}.note
            if(terms.isNotBlank()) Text("Условия заказа · "+terms)
            Text("Отдельная продажа получит свою дату прибыли после исполнения и полной оплаты. При нескольких отгрузках одной продажи нужно дождаться последней.")
        }
        ToggleLabel("Клиент платит перевозчику напрямую",clientPays) {clientPays=it}
        Field(carrier,"Перевозчик") {carrier=it}
        Field(freight,"Стоимость доставки, ₽") {freight=it}
        if(!clientPays) Field(refund,"Возмещает клиент, ₽") {refund=it}
        Field(weight,"Вес отправления, кг") {weight=it}
        if(lines.isNotEmpty() && lines.all {it.unit=="кг"}) {
            val kg=lines.fold(java.math.BigDecimal.ZERO) {sum,l->sum+number(l.quantity)}.label()
            TextButton({weight=kg}) {Text("Взять вес товаров · "+kg+" кг")}
        }
    }
    Button({
        try {
            if(ordering) save(CustomerOrder(id,client,parseDate(day),if(due.isBlank()) "" else parseDate(due),note),null,lines,emptyList())
            else save(null,Deal(id,client,parseDate(day),note,orderId,freight=moneyOrZero(freight),carrier=carrier,
                compensation=if(clientPays) 0 else moneyOrZero(refund),clientPays=clientPays,kg=weight),lines,assigned)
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
    Text("Доставка · "+d.carrier+" · осталось "+rubles(left),style=MaterialTheme.typography.titleMedium)
    Text("Если вы уже внесли расход, выберите его ниже. Нового списания не будет.")
    Choice("Счёт",wallet,s.trade.accounts,{it.name}) {wallet=it}
    Field(day,"Дата расчёта с перевозчиком") {day=it}
    Field(amount,"Оплата доставки, ₽") {amount=it}
    Button({
        try {done(SettlementInput(OUTBOUND_FREIGHT,parseDate(day),minor(amount),wallet.id))}
        catch(_:Exception) {error=true}
    }) {Text("Оплатить перевозчику")}
    if(error) Text("Проверьте дату и сумму")
    val options=s.trade.availablePayments(left)
    if(options.isNotEmpty()) {
        Text("Связать с расходом ИП",style=MaterialTheme.typography.titleMedium)
        ReportPage(options) {p->
            val row=p.revision
            val name=s.trade.accounts.first {it.id==p.wallet}.name
            TextButton({done(SettlementInput(OUTBOUND_FREIGHT,row.day,-p.amount,p.wallet,row.document))}) {
                Text(dateLabel(row.day)+" · "+name+" · "+row.label+" · "+rubles(-p.amount)+" · "+row.document.take(8))
            }
        }
    }
}
