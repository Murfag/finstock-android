package io.finstock.pilot

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.time.LocalDate
import java.math.RoundingMode

data class TradeState(val data:Trading,val stock:Stock,val book:Ledger,val taxDocs:Set<String> = emptySet(),
    val openingChanges:Map<String,List<SourceRow>> = emptyMap()) {
    val tender=book.wallets.filterNot {it.archived || it.isLoanSettlement}.sortedBy {it.currency!="RUB"}
    val accounts=tender.filter {it.currency=="RUB"}
    val suppliers=data.directory.filter { it.supplier }
    internal val priorKeys by lazy {book.wallets.filter {it.isTradeOpening}.map {it.checkPrincipal()}}
    internal val supplierHistoryIds by lazy {
        buildSet<String> {
            for(h in data.latest) {
                add(h.supplier)
                h.carrier?.let {add(it)}
            }
            data.links.filter {it.role==SUPPLIER_CASH}.mapTo(this) {it.party}
            priorKeys.filterNot {it.customer}.mapTo(this) {it.party}
        }
    }
    val places=stock.places.filterNot { it.archived }
    val catalog=stock.catalog
    private val byParty by lazy {data.directory.associateBy {it.id}}
    private val byVariant by lazy {catalog.variants.associateBy {it.id}}
    fun name(id:String?)=byParty[id]?.name ?: "Не выбран"
    fun item(id:String)=byVariant.getValue(id)
}

@Composable
fun PartyEditor(start:Party,contacts:List<Party> = emptyList(),forPurchase:Boolean=false,
    busy:Boolean=false,pick:((Party)->Unit)?=null,save:(Party)->Unit) {
    var p by remember { mutableStateOf(start) }
    Text("Контрагент",style=MaterialTheme.typography.titleLarge)
    Field(p.name,"Имя или организация") {p=p.copy(name=it)}
    Field(p.organization,"Организация") {p=p.copy(organization=it)}
    Field(p.source,"Источник обращения") {p=p.copy(source=it)}
    Field(p.phone,"Телефон") {p=p.copy(phone=it)}
    Field(p.city,"Город") {p=p.copy(city=it)}
    Field(p.address,"Адрес") {p=p.copy(address=it)}
    Field(p.channel,"Источник или площадка") {p=p.copy(channel=it)}
    Field(p.note,"Примечание") {p=p.copy(note=it)}
    if(forPurchase) Text("Роль · поставщик или перевозчик")
    else ToggleLabel("Поставщик или перевозчик",p.supplier) {p=p.copy(supplier=it)}
    ToggleLabel("Покупатель",p.customer) {p=p.copy(customer=it)}
    if((start.customer && !p.customer) || (start.supplier && !p.supplier))
        Text("История и долги сохранятся. Для новых документов снова включите нужную роль.")
    val similar=remember(contacts,p.id,p.name,p.phone) {p.possibleDuplicates(contacts)}
    if(similar.isNotEmpty()) Text("Возможный дубль · "+similar.joinToString {it.name},color=MaterialTheme.colorScheme.error)
    if(pick!=null) for(match in similar) {
        val label=listOf(match.name,match.organization,match.city,match.phone,match.address).filter {it.isNotBlank()}.joinToString(" · ")
        val action=if(match.supplier) "Выбрать" else "Добавить роль поставщика"
        TextButton({pick(match)},enabled=!busy) {Text(action+" · "+label)}
    }
    Button({save(p)},enabled=!busy && p.name.isNotBlank() && (p.supplier || p.customer)) {Text("Сохранить контакт")}
}

fun moneyOrZero(value:String)=if(value.isBlank() || value.matches(Regex("0([.,]0{1,2})?"))) 0L else minor(value)

internal fun TradeState.availablePayments(maximum:Long)=book.live.filter { row->
    row.revision.kind==0 && row.revision.business &&
        accounts.any {it.id==row.wallet} && -row.amount<=maximum &&
        row.revision.document !in taxDocs && data.links.none {it.document==row.revision.document} &&
        book.settlements.none {it.document==row.revision.document}
}

@Composable
internal fun PurchaseEditor(state:TradeState,request:SupplyRequest?,db:PilotDb,lookup:PurchaseLookup,
    busy:Boolean,refresh:(TradeState)->Unit,save:(Purchase,List<PurchasePart>,List<SettlementInput>)->Unit) {
    val catalog=state.catalog
    val choices=catalog.variants.filter { !it.archived && catalog.typeOf(it).role!="Услуга" }
    val id=remember {uid()}
    var supplierId by remember { mutableStateOf(state.suppliers.firstOrNull()?.id) }
    var carrier by remember { mutableStateOf<String?>(null) }
    var placeId by remember {mutableStateOf(state.places.find {it.id==request?.place}?.id ?: state.places.firstOrNull()?.id)}
    var day by remember {mutableStateOf(dateLabel(LocalDate.now().toString()))}
    var lines by remember {mutableStateOf(listOf<PurchasePart>())}
    var variantId by remember {mutableStateOf(choices.find {it.id==request?.row?.rule?.variant}?.id ?: choices.firstOrNull()?.id)}
    var quantities by remember {mutableStateOf(request?.row?.purchase?.label().orEmpty())}
    var weight by remember {mutableStateOf("")}
    var batch by remember {mutableStateOf("")}
    var price by remember {mutableStateOf("")}
    var fixed by remember {mutableStateOf(false)}
    var freight by remember {mutableStateOf("")}
    var note by remember {mutableStateOf("")}
    var order by remember {mutableStateOf(request?.order.orEmpty())}
    var account by remember {mutableStateOf(state.tender.firstOrNull())}
    var debitGoods by remember {mutableStateOf("")}
    var debitShipping by remember {mutableStateOf("")}
    var goodsPaid by remember {mutableStateOf("")}
    var shippingPaid by remember {mutableStateOf("")}
    var ownTrip by remember {mutableStateOf(false)}
    var trip by remember {mutableStateOf<Posted?>(null)}
    var search by remember {mutableStateOf("")}
    var error by remember {mutableStateOf("")}
    val supplier=state.suppliers.find {it.id==supplierId}
    val place=state.places.find {it.id==placeId}
    val variant=choices.find {it.id==variantId}
    var nextVariant by remember {mutableStateOf<String?>(null)}
    val pending=variant!=null && listOf(quantities,weight,price,batch).any {it.isNotBlank()}
    val page=lookup.page
    if(page!=null) {
        PurchaseLookupEditor(db,state,lookup,page,variant) {updated,chosen->
            refresh(updated)
            when(page) {
                Lookup.SUPPLIER->supplierId=chosen
                Lookup.CARRIER->carrier=chosen
                Lookup.PLACE->placeId=chosen
                Lookup.ITEM->if(pending) nextVariant=chosen else {variantId=chosen;nextVariant=null}
            }
        }
        return
    }
    Text("Приёмка",style=MaterialTheme.typography.titleLarge)
    if(request!=null) Text("По плану нужно докупить "+request.row.purchase.label()+" "+request.row.baseUnit+". Для поэкземплярного учёта укажите фактические веса раздельно.")
    if(supplier!=null) Choice("Поставщик",supplier,state.suppliers,{it.name}) {supplierId=it.id}
    else if(state.suppliers.isNotEmpty()) Choice("Поставщик",supplierId,listOf(null)+state.suppliers.map {it.id},state::name) {supplierId=it}
    else Text("Выберите или добавьте поставщика")
    TextButton({lookup.page=Lookup.SUPPLIER},enabled=!busy) {Text("Добавить поставщика")}
    if(place!=null) Choice("Склад",place,state.places,{it.name}) {placeId=it.id}
    else Text("Для приёмки нужен склад")
    TextButton({lookup.page=Lookup.PLACE},enabled=!busy) {Text("Добавить склад")}
    Field(day,"Дата получения") {day=it}
    Field(note,"Описание") {note=it}
    Field(order,"Заказ · номер или ссылка") {order=it}
    Text("Строки документа",style=MaterialTheme.typography.titleMedium)
    lines.forEachIndexed { index,line->
        Text(state.item(line.variant).name+" · "+line.quantities.joinToString(" + ")+" · "+display(line.total)+" ₽")
        TextButton({lines=lines.filterIndexed { i,_->i!=index }}) { Text("Убрать строку "+(index+1)) }
    }
    HorizontalDivider()
    TextButton({lookup.page=Lookup.ITEM},enabled=!busy) {Text("Создать позицию")}
    nextVariant?.let {next->
        Text("После добавления начатой строки будет выбрана позиция «"+state.item(next).name+"».")
        TextButton({nextVariant=null}) {Text("Оставить текущую позицию")}
    }
    if(variant==null) Text("Создайте товар или материал для закупки")
    else {
        val type=catalog.typeOf(variant)
        val unit=catalog.units.first {it.symbol==type.unit}
        Choice("Позиция",variant,choices,{ it.name+" · "+state.stock.label(it) }) { variantId=it.id;nextVariant=null;quantities="";weight="";price="";batch="" }
        Field(batch,"Партия") {batch=it}
        Field(quantities,"Количество в "+unit.symbol+if(type.individual) " · через ;" else "") {quantities=it}
        ToggleLabel("Указать сумму строки",fixed) {fixed=it}
        Field(price,if(fixed) "Сумма, ₽" else "Цена, ₽/"+unit.symbol) {price=it}
        if(unit.dimension!="Масса") Field(weight,"Общая масса строки в кг · для доставки") {weight=it}
        OutlinedButton({
            try {
                val parts=quantities.split(';').map {it.trim()}
                require(type.individual || parts.size==1)
                val qty=parts.map {unit.read(it).also { x->require(x.signum()>0) }}.reduce {a,b->a+b}
                val amount=if(fixed) moneyOrZero(price) else (qty*number(price,6)).movePointRight(2).setScale(0,RoundingMode.HALF_UP).longValueExact()
                require(amount>=0 && price.isNotBlank())
                val kg=if(unit.dimension=="Масса") (qty*number(unit.factor,12)).label() else weight.trim()
                if(kg.isNotBlank()) require(number(kg).signum()>0)
                lines=lines+PurchasePart(variant.id,parts,amount,kg,batch)
                price="";quantities="";batch="";weight="";error=""
                nextVariant?.let {variantId=it;nextVariant=null}
            } catch (_:Exception) {error="Проверьте количество, массу и цену строки."}
        }) {Text("Добавить строку")}
    }
    Text("Товар · "+display(lines.sumOf { it.total })+" ₽")
    ToggleLabel("Включить ранее оплаченную поездку в стоимость закупки",ownTrip) {
        ownTrip=it
        trip=null
        freight=""
        carrier=null
        shippingPaid=""
        debitShipping=""
    }
    if(ownTrip) {
        Text("Выберите один полный расход ИП, например оплату топлива. Сумма распределится по массе и уйдёт из общих расходов. Нового списания не будет.")
        Field(search,"Поиск расхода по названию или категории") {search=it}
        val options=remember(state,search) {state.availablePayments(Long.MAX_VALUE).filter {
            (it.revision.title+" "+it.revision.label).contains(search.trim(),true)
        }}
        fun caption(row:Posted)=dateLabel(row.revision.day)+" · "+row.revision.label+" "+row.revision.title+" · "+display(-row.amount)+" ₽ · "+
            state.accounts.first {it.id==row.wallet}.name+" · "+row.revision.document.take(6)
        if(options.isEmpty()) Text("Нет доступных расходов. Сначала внесите поездку в журнале.")
        else Choice("Поездка",trip,listOf(null)+options,{it?.let(::caption) ?: "Не выбрана"}) {
            trip=it
            freight=it?.let {r->display(-r.amount)}.orEmpty()
        }
        trip?.let {Text("В себестоимость · "+caption(it))}
    } else {
        Text("Если поездка остаётся общим расходом ИП, не включайте её повторно в доставку.")
        Field(freight,"Входящая доставка, ₽") {freight=it}
    }
    Choice(if(ownTrip) "Кому заплачено за поездку" else "Перевозчик",carrier,listOf(null)+state.suppliers.map {it.id},state::name) {carrier=it}
    TextButton({lookup.page=Lookup.CARRIER},enabled=!busy) {Text(if(ownTrip) "Добавить получателя" else "Добавить перевозчика")}
    if(lines.any { it.weightKg.isBlank() } && freight.isNotBlank()) {
        Text("Нет веса у строк "+lines.indices.filter { lines[it].weightKg.isBlank() }.joinToString { (it+1).toString() }+
            ". Доставка останется нераспределённой.")
    }
    account?.let { current->
        Choice("Оплата сейчас",current,state.tender,{it.name+" · "+it.currency}) {
            if(it.id!=current.id) {debitGoods="";debitShipping=""}
            account=it
        }
        Field(goodsPaid,"Поставщику, ₽ · пусто для оплаты позже") {goodsPaid=it}
        if(!ownTrip) Field(shippingPaid,"Перевозчику, ₽") {shippingPaid=it}
        if(current.currency!="RUB") {
            val unit=current.currency
            Text("В рублях укажите зачёт по накладной. С кошелька спишется фактическая сумма в "+unit+".")
            if(goodsPaid.isNotBlank()) {
                Field(debitGoods,"Списать за товар, "+unit) {debitGoods=it}
                supplierRate(goodsPaid,debitGoods,unit)?.let {Text(it)}
            }
            if(!ownTrip && shippingPaid.isNotBlank()) {
                Field(debitShipping,"Списать за доставку, "+unit) {debitShipping=it}
                supplierRate(shippingPaid,debitShipping,unit)?.let {Text(it)}
            }
        }
    }
    if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
    if(pending) {
        Text("Добавьте начатую строку перед сохранением.")
        TextButton({
            price="";quantities="";batch="";weight="";error=""
            nextVariant?.let {variantId=it;nextVariant=null}
        }) {Text("Очистить начатую строку")}
    }
    Button({
        try {
            val date=parseDate(day)
            val payments=listOf("Товар" to goodsPaid,"Доставка" to shippingPaid).mapNotNull { (role,input)->
                val paid=moneyOrZero(input)
                if(paid==0L) null else {
                    val payer=requireNotNull(account)
                    val debit=if(payer.currency=="RUB") null else minor(if(role=="Товар") debitGoods else debitShipping)
                    SettlementInput(role,date,paid,payer.id,foreign=debit)
                }
            }
            val due=moneyOrZero(freight)
            require(due==0L || carrier!=null)
            val chosen=if(ownTrip) requireNotNull(trip) else null
            val linked=if(chosen==null) payments else payments+SettlementInput("Доставка",
                chosen.revision.day,-chosen.amount,chosen.wallet,chosen.revision.document)
            val description=if(ownTrip) "Своя поездка · "+note else note
            save(Purchase(id,1,requireNotNull(supplier).id,carrier,requireNotNull(place).id,date,due,description,orderRef=order),lines,linked)
        } catch (_:Exception) {error="Проверьте дату, суммы и получателя доставки."}
    },enabled=!busy && supplier!=null && place!=null && lines.isNotEmpty() && !pending && (!ownTrip || (trip!=null && carrier!=null))) {Text("Принять на склад")}
}

@Composable
fun PaymentEditor(state:TradeState,role:String,due:Long,save:(SettlementInput)->Unit) {
    if(role==SUPPLIER_CASH) Text("Общий платёж или аванс") else Text(role+" · остаток "+display(due)+" ₽")
    val options=state.tender
    if(options.isEmpty()) {Text("Нужен действующий кошелёк");return}
    var day by remember {mutableStateOf(dateLabel(LocalDate.now().toString()))}
    var value by remember {mutableStateOf(if(role==SUPPLIER_CASH) "" else display(due))}
    var account by remember {mutableStateOf(options.first())}
    var debit by remember {mutableStateOf("")}
    var error by remember {mutableStateOf(false)}
    val fx=account.currency!="RUB"
    Choice("Кошелёк",account,options,{it.name+" · "+it.currency}) {account=it;debit="";error=false}
    Field(day,"Дата платежа или аванса") {day=it}
    Field(value,if(fx) "Зачесть по договорённости, ₽" else "Сумма, ₽") {value=it}
    if(fx) {
        Field(debit,"Списать с кошелька, "+account.currency) {debit=it}
        supplierRate(value,debit,account.currency)?.let {Text(it)}
        Text("Для старого расхода возьмём дату и сумму из журнала. Укажите рублёвый зачёт выше.")
    }
    if(error) Text("Проверьте сумму зачёта, списание и дату.")
    Button({
        try {
            val rub=minor(value).also {require(it<=due)}
            save(SettlementInput(role,parseDate(day),rub,account.id,foreign=if(fx) minor(debit) else null))
        } catch (_:Exception) {error=true}
    }) {Text("Записать новый расход")}
    Text("Или выбрать существующий расход ИП",style=MaterialTheme.typography.titleMedium)
    val valid=remember(state,account,due) {
        if(!fx) state.availablePayments(due).filter {it.wallet==account.id}
        else state.book.live.filter {row->
            row.wallet==account.id && row.revision.kind==0 && row.revision.business &&
                row.revision.document !in state.taxDocs &&
                state.data.links.none {it.document==row.revision.document} &&
                state.book.settlements.none {it.document==row.revision.document}
        }
    }
    if(valid.isEmpty()) Text("Нет свободных платежей на подходящую сумму")
    else ReportPage(valid) {row->
        val amount=Math.negateExact(row.amount)
        TextButton({
            try {
                val rub=if(fx) minor(value).also {require(it<=due)} else amount
                save(SettlementInput(role,row.revision.day,rub,row.wallet,row.revision.document,if(fx) amount else null))
            } catch(_:Exception) {error=true}
        }) {Text(dateLabel(row.revision.day)+" · "+row.revision.label+" · "+display(amount)+" "+account.currency+
            if(fx) " · "+(supplierRate(value,display(amount),account.currency) ?: "укажите зачёт") else "")}
    }
}
