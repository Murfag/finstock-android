package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
fun ReconcilePanel(a:Analytics,range:ClosedRange<String>,busy:Boolean,
                   save:(CostTarget,Posted,String,Boolean)->Unit) {
    val s=a.sales
    val choices=remember(s) {s.costTargets()}
    val payments=remember(s,range) {
        val rub=s.trade.book.wallets.filter {it.currency=="RUB"}.map {it.id}.toSet()
        val excluded=s.trade.book.settlements.map {it.document}.toSet()+a.allocated
        s.trade.book.live.filter {it.revision.business && it.revision.kind==0 && it.revision.day in range &&
            it.wallet in rub && it.revision.document !in excluded}
    }
    val suppliers=s.trade.data.directory.filter {it.supplier}
    Text("Прямые расходы",style=MaterialTheme.typography.titleLarge)
    Text("Если затрата уже включена в стоимость этапа или сделки, свяжите с ней платёж. Он останется в журнале и перестанет уменьшать прибыль второй раз.")
    Text("Период ограничивает список свободных платежей. Цели и уже установленные связи показаны за всё время.")
    if(choices.isEmpty()) {Text("Прямые затраты пока не указаны");return}
    val links=s.trade.data.links.filter {it.role in directRoles}.groupBy {it.bill to it.role}
    var search by remember {mutableStateOf("")}
    Field(search,"Поиск по названию, дате или номеру") {search=it}
    val filtered=choices.filter {listOf(it.title,it.id,dateLabel(it.day)).any {text->text.contains(search.trim(),true)}}
    var page by remember(search,s) {mutableIntStateOf(0)}
    if(page>0) TextButton({page--}) {Text("Назад по списку")}
    for(target in filtered.drop(page*10).take(10)) key(target) {
        ExpenseTarget(s,target,links[target.id to target.role].orEmpty(),payments,suppliers,busy,save)
    }
    if(filtered.size>(page+1)*10) TextButton({page++}) {Text("Следующие")}
}

@Composable
private fun ExpenseTarget(s:SalesState,target:CostTarget,links:List<TradeLink>,payments:List<Posted>,
                          suppliers:List<Party>,busy:Boolean,save:(CostTarget,Posted,String,Boolean)->Unit) {
    HorizontalDivider()
    Text(target.title+" · "+dateLabel(target.day)+" · "+target.id.take(6))
    Text("Прямые затраты "+rubles(target.cost)+" · без привязки "+rubles(target.left))
    var show by remember {mutableStateOf(false)}
    TextButton({show=!show}) {Text(if(show) "Свернуть" else "Сверить платежи")}
    if(!show) return
    for(link in links) {
        val row=s.cash.getValue(link.document)
        Text(dateLabel(row.revision.day)+" · "+s.trade.name(link.party)+" · "+rubles(-row.amount))
        var confirm by remember(link) {mutableStateOf(false)}
        TextButton({confirm=true},enabled=!busy) {Text("Отвязать")}
        if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Вернуть платёж в общие расходы?")},
            text={Text("Баланс не изменится. Сумма снова уменьшит прибыль периода оплаты.")},
            confirmButton={Button({confirm=false;save(target,row,link.party,true)},enabled=!busy) {Text("Отвязать")}},
            dismissButton={TextButton({confirm=false}) {Text("Отмена")}})
    }
    if(target.left<=0) return
    val allowed=payments.filter {-it.amount in 1..target.left}
    if(allowed.isEmpty()) {Text("Нет свободных расходов ИП в рублях на подходящую сумму. Проверьте период.");return}
    if(suppliers.isEmpty()) {Text("Для привязки добавьте поставщика в закупках");return}
    var party by remember {mutableStateOf("")}
    var id by remember(payments) {mutableStateOf("")}
    Choice("Получатель",party,listOf("")+suppliers.map {it.id},{s.trade.name(it)}) {party=it}
    Choice("Платёж",id,listOf("")+allowed.map {it.revision.document},{doc->
        s.cash[doc]?.let {dateLabel(it.revision.day)+" · "+it.revision.label+" · "+it.revision.title+" · "+rubles(-it.amount)+" · "+doc.take(6)} ?: "Не выбран"
    }) {id=it}
    val row=allowed.firstOrNull {it.revision.document==id}
    if(row!=null && party.isNotBlank()) {
        Text("Из общих расходов будет исключено "+rubles(-row.amount)+". Деньги и стоимость документа сохранятся.")
        Button({save(target,row,party,false)},enabled=!busy) {Text("Связать без нового списания")}
    }
}
