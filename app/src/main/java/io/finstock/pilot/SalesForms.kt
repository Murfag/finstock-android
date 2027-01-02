package io.finstock.pilot

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
fun ServiceForm(s:SalesState,client:String,done:(Deal,List<Sold>)->Unit) {
    val templates=s.stock.catalog.latest.filter { it.role=="Услуга" && !it.archived }
    if(templates.isEmpty()) {Text("Создайте тип услуги в каталоге");return}
    val id=remember {uid()}
    var template by remember {mutableStateOf(templates.first())}
    var day by remember {mutableStateOf(todayLabel())}
    var title by remember {mutableStateOf(template.name)}
    var note by remember {mutableStateOf("")}
    var price by remember {mutableStateOf("")}
    var direct by remember {mutableStateOf("")}
    var error by remember {mutableStateOf(false)}
    Text("Оказание услуги",style=MaterialTheme.typography.titleLarge)
    Choice("Шаблон",template,templates,{it.name}) {template=it;title=it.name;price=""}
    Field(title,"Услуга") {title=it}
    Field(day,"Дата согласования") {day=it}
    Field(note,"Описание работ") {note=it}
    val previous=runCatching {s.personal(client,template.id,"услуга",parseDate(day))}.getOrNull()
    if(previous!=null) TextButton({price=previous.amount}) {Text("Применить "+previous.amount+" ₽ от "+dateLabel(previous.day))}
    Field(price,"Сумма, ₽") {price=it}
    Field(direct,"Прямые затраты без складских материалов, ₽") {direct=it}
    Button({
        try {
            require(title.isNotBlank())
            done(Deal(id,client,parseDate(day),note,service=title,direct=moneyOrZero(direct)),
                listOf(Sold(id,template.id,"1",price,"услуга")))
        } catch (_:Exception) {error=true}
    }) {Text("Открыть сделку")}
    if(error) Text("Проверьте название, дату и суммы")
}

@Composable
internal fun DeliveryForm(s:SalesState,d:Deal,picks:List<PickedUnit>,done:(Handover,Map<String,String>,Boolean)->Unit) {
    val service=d.service.isNotBlank()
    val choices=remember(s,d,picks) {s.reviewSelection(d.id,picks)}
    fun at(place:Place?)=choices.filter {it.place==place?.id}.associate {it.id to it.amount}
    var site by remember {mutableStateOf(s.trade.places.find {it.id==choices.firstOrNull()?.place} ?: s.trade.places.firstOrNull())}
    var day by remember {mutableStateOf(todayLabel())}
    var selected by remember {mutableStateOf(at(site))}
    var partial by remember {mutableStateOf(false)}
    var query by remember {mutableStateOf("")}
    var error by remember {mutableStateOf(false)}
    val waiting=s.sold(d.id).filter {s.pending(it).signum()>0}
    Text(if(service) "Выполнение услуги" else "Отгрузка",style=MaterialTheme.typography.titleLarge)
    Field(day,"Дата исполнения") {day=it}
    if(service) Text("Использованные материалы можно списать здесь. Если их нет, оставьте список пустым.")
    else waiting.forEach {Text(s.trade.item(it.variant).name+" · осталось "+s.pending(it).label()+" "+it.unit)}
    if(picks.size!=choices.size) Text("Остатки изменились. Проверьте экземпляры заново.")
    if(site!=null) {
        Choice("Склад",requireNotNull(site),s.trade.places,{it.name}) {site=it;selected=at(it);partial=false}
        Field(query,"Поиск позиции") {query=it}
        val items=s.stock.active().filter {it.item.place==site?.id && (service || waiting.any {p->p.variant==it.item.variant})}
        for(x in items) key(x.item.id) {
            val item=x.item
            val v=s.trade.item(item.variant)
            val t=s.stock.catalog.typeOf(v)
            val divisible=if(service) t.partialUse else t.partialSale
            if(item.id in selected || v.name.contains(query,true) || s.stock.label(v).contains(query,true)) {
                ToggleLabel(v.name+" · "+x.quantity.label()+" "+t.unit+" · "+item.id.take(6),item.id in selected) {
                    selected=if(it) selected+(item.id to x.quantity.label()) else selected-item.id
                    partial=false
                }
                if(item.id in selected && divisible) Field(selected.getValue(item.id),"Количество · "+t.unit) {
                    selected=selected+(item.id to it)
                }
            }
        }
        if(!service && items.any {it.partial && it.item.id in selected && !s.stock.catalog.typeOf(s.trade.item(it.item.variant)).partialSale})
            ToggleLabel("Согласована продажа остатка целиком",partial) {partial=it}
    }
    if(!service && selected.isNotEmpty()) for(line in waiting) {
        val values=selected.filterKeys {s.items[it]?.variant==line.variant}.values
        if(values.isEmpty()) continue
        val qty=runCatching {values.fold(java.math.BigDecimal.ZERO) {sum,a->sum+number(a)}}.getOrNull()
        if(qty==null || qty.signum()<=0) Text("Проверьте количество")
        else {
            val delta=s.pending(line)-qty
            Text(s.trade.item(line.variant).name+" · выбрано "+qty.label()+" "+line.unit)
            if(delta.signum()<0) Text("Сверх продажи · "+delta.abs().label()+" "+line.unit,color=MaterialTheme.colorScheme.error)
            else if(delta.signum()>0) Text("Останется отгрузить · "+delta.label()+" "+line.unit)
        }
    }
    Button({
        try {done(Handover(uid(),d.id,parseDate(day),site?.id.orEmpty()),selected,partial)}
        catch(_:Exception) {error=true}
    },enabled=service || selected.isNotEmpty()) {Text(if(service) "Подтвердить выполнение" else "Подтвердить отгрузку")}
    if(error) Text("Проверьте дату")
}

@Composable
fun ReceiptForm(s:SalesState,client:String,current:String,done:(SettlementInput?,String?,Map<String,Long>)->Unit) {
    val accounts=s.trade.accounts
    val dues=s.data.deals.filter {it.customer==client && s.result(it).due>0}
    val free=s.receipts.values.filter {it.party==client && s.advance(it.document)>0}.map {it.document}
    val linkable=s.cash.values.filter {r->r.revision.business && r.revision.kind==1 && accounts.any {it.id==r.wallet} &&
        s.trade.data.links.none {it.document==r.revision.document} && s.trade.book.settlements.none {it.document==r.revision.document}}
    var kind by remember {mutableStateOf("Новый платёж")}
    var day by remember {mutableStateOf(todayLabel())}
    var wallet by remember {mutableStateOf(accounts.firstOrNull())}
    val total=dues.firstOrNull {it.id==current}?.let {display(s.result(it).due)}.orEmpty()
    var amount by remember {mutableStateOf(total)}
    var allocations by remember {mutableStateOf<Map<String,String>>(if(total.isBlank()) emptyMap() else mapOf(current to total))}
    var existing by remember {mutableStateOf(linkable.firstOrNull())}
    var advance by remember {mutableStateOf(free.firstOrNull())}
    var error by remember {mutableStateOf(false)}
    Text("Оплата и зачёт",style=MaterialTheme.typography.titleLarge)
    val opts=listOf("Новый платёж")+listOfNotNull(if(free.isEmpty()) null else "Из аванса",if(linkable.isEmpty()) null else "Из журнала")
    Choice("Источник",kind,opts,{it}) {kind=it}
    when(kind) {
        "Из аванса"-> Choice("Аванс",requireNotNull(advance),free,
            {dateLabel(s.cash.getValue(it).revision.day)+" · "+display(s.advance(it))+" ₽ · "+it.take(6)}) {advance=it}
        "Из журнала"-> Choice("Доход",requireNotNull(existing),linkable,
            {dateLabel(it.revision.day)+" · "+it.revision.title+" · "+display(it.amount)+" ₽ · "+it.revision.document.take(6)}) {existing=it}
        else-> {
            if(accounts.isEmpty()) {Text("Добавьте рублёвый кошелёк");return}
            Choice("Куда",requireNotNull(wallet),accounts,{it.name}) {wallet=it}
            Field(day,"Дата оплаты") {day=it}
            Field(amount,"Поступило, ₽") {amount=it}
        }
    }
    val needsFullAllocation=kind!="Из аванса" && s.clients.none {it.id==client}
    if(needsFullAllocation) Text("Распределите весь платёж по прежним сделкам. Чтобы оставить новый аванс, верните роль покупателя в карточке.")
    else Text("Распределите сумму. Остаток сохранится как аванс клиента.")
    for(d in dues) {
        Text(d.caption()+" · долг "+display(s.result(d).due)+" ₽")
        Field(allocations[d.id].orEmpty(),"Зачесть, ₽") {allocations=allocations+(d.id to it)}
    }
    Button({
        try {
            val split=allocations.filterValues {it.isNotBlank()}.mapValues {minor(it.value)}
            if(needsFullAllocation) {
                val incoming=if(kind=="Из журнала") requireNotNull(existing).amount else minor(amount)
                require(split.values.fold(0L,Math::addExact)==incoming)
            }
            when(kind) {
                "Из аванса"->{require(split.isNotEmpty());done(null,advance,split)}
                "Из журнала"->requireNotNull(existing).let {done(SettlementInput(CLIENT_PAYMENT,it.revision.day,it.amount,it.wallet,it.revision.document),null,split)}
                else->done(SettlementInput(CLIENT_PAYMENT,parseDate(day),minor(amount),requireNotNull(wallet).id),null,split)
            }
        } catch(_:Exception) {error=true}
    }) {Text("Подтвердить оплату")}
    if(error) Text(if(needsFullAllocation) "Проверьте дату и распределите всю сумму платежа" else "Проверьте дату и положительные суммы")
}

fun Deal.caption()=dateLabel(day)+" · "+service.ifBlank {"Продажа"}+" · "+id.take(6)

@Composable
internal fun EditReceipt(s:SalesState,doc:String,unlink:Boolean,busy:Boolean,
                         done:(ReceiptReview,String,Set<String>)->Unit) {
    val old=s.cash.getValue(doc)
    var day by remember {mutableStateOf(dateLabel(old.revision.day))}
    var amount by remember {mutableStateOf(display(old.amount))}
    var reason by remember {mutableStateOf("")}
    var parts by remember {mutableStateOf(s.data.credits.filter {it.document==doc}.associate {it.deal to display(it.amount)})}
    val deals=remember(s) {s.data.deals.associateBy {it.id}}
    Text(if(unlink) "Снять все зачёты платежа?" else "Исправление оплаты",style=MaterialTheme.typography.titleLarge)
    Text("Было "+display(old.amount)+" ₽ · "+dateLabel(old.revision.day)+" · № "+doc.takeLast(8))
    if(unlink) {
        Text("Деньги останутся на счёте. Платёж больше не будет связан с клиентом. Для повторного зачёта выберите доход из журнала.")
        val available=s.advance(doc)
        if(available>0L) {
            Text("Свободный аванс по этому платежу уменьшится на "+rubles(available))
            val buyer=s.receipts.getValue(doc).party
            if(s.clients.none {it.id==buyer}) Text("Чтобы снова записать эту сумму как аванс, верните контакту роль покупателя.")
        }
    } else {
        Field(day,"Дата оплаты") {day=it}
        Field(amount,"Поступило, ₽") {amount=it}
        for((id,value) in parts) {
            Text(deals.getValue(id).caption())
            Field(value,"Зачтено, ₽ · пусто для снятия") {parts=parts+(id to it)}
        }
        Field(reason,"Причина изменения") {reason=it}
    }
    val review=remember(s,doc,day,amount,parts,unlink) {
        runCatching {
            if(unlink) s.reviewUnlink(doc)
            else s.reviewReceipt(doc,parseDate(day),minor(amount),parts.filterValues {it.isNotBlank()}.mapValues {minor(it.value)})
        }.getOrNull()
    }
    if(review==null) {
        Text("Проверьте дату и суммы. Зачёт не может превышать долг по продаже или сумму платежа.",
            color=MaterialTheme.colorScheme.error)
        return
    }
    if(!unlink) Text("Останется авансом "+display(review.advance)+" ₽")
    var resume by remember(review) {mutableStateOf(emptySet<String>())}
    val now=remember(review) {System.currentTimeMillis()}
    if(review.effects.isNotEmpty()) {
        Text("Как изменятся продажи",style=MaterialTheme.typography.titleMedium)
        Text("Учтены все оплаты и передачи, в том числе за пределами выбранного периода.")
    }
    for(line in review.effects) {
        HorizontalDivider()
        Text(line.deal.caption(),style=MaterialTheme.typography.titleMedium)
        Text("Зачёт · "+rubles(line.before)+" → "+rubles(line.after))
        Text("Долг · "+rubles(line.due)+" → "+rubles(line.nextDue))
        Text("Признание прибыли · "+(line.recognized?.let(::dateLabel) ?: "нет")+" → "+
            (line.nextRecognized?.let(::dateLabel) ?: "нет"))
        val notice=line.notice ?: continue
        val id=line.deal.id
        if(line.canResume(now)) {
            ToggleLabel("Вернуть напоминание · "+notice.due.replace("T"," "),id in resume) {
                resume=if(it) resume+id else resume-id
            }
        } else if(!notice.closed && line.nextDue==0L) Text("Напоминание закроется при полной оплате")
        else if(notice.closed && line.nextDue>0L) Text("Срок напоминания прошёл. Выберите новую дату в продаже.")
    }
    Button({done(review,reason,resume)},enabled=!busy && (unlink || reason.isNotBlank())) {
        Text(if(unlink) "Снять зачёты" else "Сохранить исправление")
    }
}
