package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun SupplierPayments(s:TradeState,create:()->Unit,choose:(String)->Unit) {
    Text("Платежи до приёмки и общие платежи",style=MaterialTheme.typography.titleLarge)
    Text("Аванс уменьшает остаток денег сразу. Распределение погашает долги без повторного списания.")
    Button(create) {Text("Внести аванс")}
    val cash=s.book.live.associateBy {it.revision.document}
    for(link in s.data.links.filter {it.role==SUPPLIER_CASH}.sortedByDescending {cash[it.document]?.revision?.day}) {
        val p=cash.getValue(link.document)
        HorizontalDivider()
        Text(s.name(link.party)+" · "+dateLabel(p.revision.day)+" · "+link.document.take(8))
        Text("Перечислено "+link.describePayment(p,s.book)+" · свободно "+rubles(s.remaining(link.document)))
        TextButton({choose(link.document)}) {Text("Распределить по закупкам")}
    }
}

@Composable
internal fun NewAdvance(s:TradeState,save:(String,SettlementInput)->Unit) {
    if(s.suppliers.isEmpty()) {Text("Добавьте поставщика или перевозчика в разделе «Контрагенты».");return}
    var supplier by remember { mutableStateOf(s.suppliers.first()) }
    Choice("Получатель",supplier,s.suppliers,{it.name+" · "+it.id.take(6)}) {supplier=it}
    key(supplier.id) {
        PaymentEditor(s,SUPPLIER_CASH,Long.MAX_VALUE) {save(supplier.id,it)}
    }
}

@Composable
internal fun AllocatePayment(s:TradeState,doc:String,busy:Boolean,
    save:(List<SupplierShare>,List<SupplierShare>)->Unit,release:(TradeLink)->Unit) {
    val link=s.data.links.single {it.document==doc}
    val cash=s.book.live.single {it.revision.document==doc}
    val old=s.data.shares.filter {it.document==doc}
    val amount=link.creditRub(cash)
    val limits=remember(s,doc) {
        buildMap {
            for(h in s.data.latest.sortedBy {it.day}) {
                for(role in listOf("Товар","Доставка")) {
                    if(link.party!=(if(role=="Товар") h.supplier else h.carrier)) continue
                    val existing=old.find {it.bill==h.id && it.role==role}?.amount ?: 0L
                    val due=s.data.invoice(h).amount(role)-s.data.paid(h.id,role,s.book)+existing
                    if(due>0) put(h.id to role,due)
                }
            }
        }
    }
    var selected by remember(doc) {mutableStateOf(old.associate { (it.bill to it.role) to display(it.amount) })}
    val rows=runCatching {
        limits.mapNotNull { (k,max)->
            val value=selected[k].orEmpty()
            val n=if(value.isBlank()) 0L else moneyOrZero(value)
            require(n in 0..max)
            if(n==0L) null else SupplierShare(doc,k.first,k.second,n)
        }
    }.getOrNull()
    val left=runCatching {requireNotNull(rows).fold(amount) {n,p->Math.subtractExact(n,p.amount)}}.getOrNull()
    Text(s.name(link.party),style=MaterialTheme.typography.titleLarge)
    Text(dateLabel(cash.revision.day)+" · "+link.describePayment(cash,s.book)+" · "+doc.take(8))
    if(limits.isEmpty()) Text("Нет неоплаченных начислений у этого получателя. Аванс сохранён.")
    val dates=s.data.latest.associate {it.id to dateLabel(it.day)}
    for((k,max) in limits) {
        val id=k.first
        Field(selected[k].orEmpty(),dates.getValue(id)+" · "+id.take(8)+" · "+k.second) {selected=selected+(k to it)}
        Text("Можно зачесть до "+rubles(max))
    }
    if(left==null || left<0) Text("Проверьте суммы по закупкам и общий платёж.",color=MaterialTheme.colorScheme.error)
    else Text("Останется авансом · "+rubles(left))
    if(limits.isNotEmpty()) Button({save(old,requireNotNull(rows))},enabled=!busy && left!=null && left>=0 && rows?.toSet()!=old.toSet()) {
        Text("Сохранить распределение")
    }
    if(old.isEmpty()) {
        var confirm by remember {mutableStateOf(false)}
        TextButton({confirm=true}) {Text("Снять привязку к поставщику")}
        if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Снять привязку?")},
            text={Text("Запись останется расходом ИП и попадёт в общие расходы. Деньги на счёт не вернутся.")},
            confirmButton={TextButton({confirm=false;release(link)},enabled=!busy) {Text("Снять привязку")}},
            dismissButton={TextButton({confirm=false}) {Text("Назад")}})
    } else Text("Чтобы вернуть деньги в аванс, очистите суммы и сохраните распределение.")
}
