package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SupplierCharge(val day:String,val bill:String,val role:String,val total:Long,val left:Long)
internal data class SupplierDebit(val link:TradeLink,val row:Posted,val unused:Long)

internal data class SupplierHistory(
    val charges:List<SupplierCharge>,val debits:List<SupplierDebit>,val carried:List<Figure>
) {
    fun owed(role:String)=charges.filter {it.role==role}.fold(0L) {sum,it->Math.addExact(sum,it.left)}
    val goods=owed("Товар")
    val freight=owed("Доставка")
    val prior=requireNotNull(carried.sumKnown())
    val total=Math.addExact(Math.addExact(goods,freight),prior)
    val advances=debits.fold(0L) {sum,it->Math.addExact(sum,it.unused)}
}

// Resolve roles by invoice and payment IDs, never by a display name. The
// closing calculation already limits allocation to documents present by end.
internal fun TradeState.supplierHistory(party:String,end:String):SupplierHistory {
    require(party.isNotBlank() && data.directory.any {it.id==party})
    require(LocalDate.parse(end).toString()==end)
    val cash=book.live.associateBy {it.revision.document}
    val cut=supplierClosing(end,cash)
    val unpaid=cut.due.associateBy {it.document to it.purchaseRole}
    val free=cut.advances.associateBy {it.document}
    val charges=buildList<SupplierCharge> {
        for(h in data.latest) {
            if(h.day>end) continue
            fun line(role:String,total:Long) {
                add(SupplierCharge(h.day,h.id,role,total,unpaid[h.id to role]?.value ?: 0L))
            }
            if(h.supplier==party) line("Товар",data.invoice(h).amount("Товар"))
            if(h.carrier==party && h.freight>0L) line("Доставка",h.freight)
        }
    }.sortedByDescending {it.day}
    val debits=data.links.mapNotNull {link->
        if(link.party!=party || (link.role!=SUPPLIER_CASH && link.role!="Товар" && link.role!="Доставка"))
            return@mapNotNull null
        val row=cash.getValue(link.document)
        if(row.revision.day>end) null else SupplierDebit(link,row,free[link.document]?.value ?: 0L)
    }.sortedByDescending {it.row.revision.day}
    val prior=if(book.wallets.any {it.isTradeOpening && it.since<=end})
        book.walletPeriods(end..end,emptyList()).tradeDues(false,party) else emptyList()
    return SupplierHistory(charges,debits,prior)
}

@Composable
internal fun SupplierHistoryPanel(state:TradeState,party:Party,date:String,setDate:(String)->Unit,
    opening:()->Unit,invoice:(String)->Unit) {
    Text(party.name,style=MaterialTheme.typography.titleLarge)
    Text("Расчёты по закупкам",style=MaterialTheme.typography.titleMedium)
    Field(date,"На конец дня · ДД.ММ.ГГГГ") {setDate(it)}
    TextButton({setDate(dateLabel(LocalDate.now().toString()))}) {Text("На сегодня")}
    TextButton({setDate("")}) {Text("Все даты")}
    val end=runCatching {historyRange("","",date).endInclusive}.getOrNull()
    if(end==null) {
        Text("Проверьте дату",color=MaterialTheme.colorScheme.error)
        return
    }
    val loaded by rememberLoad<Result<SupplierHistory>>(state,party.id,end) {
        withContext(Dispatchers.Default) {runCatching {state.supplierHistory(party.id,end)}}
    }
    val result=loaded
    if(result==null) {
        LinearProgressIndicator()
        return
    }
    val history=result.getOrNull()
    if(history==null) {
        Text("Не удалось сверить накладные и платежи. Проверьте документы в закупках.",color=MaterialTheme.colorScheme.error)
        return
    }
    Text(if(date.isBlank()) "Все записи, включая будущие" else "На конец "+dateLabel(end))
    Text("Наш долг · "+rubles(history.total),style=MaterialTheme.typography.titleMedium)
    Text("За товар · "+rubles(history.goods))
    Text("За доставку до склада · "+rubles(history.freight))
    Text("До переноса · "+rubles(history.prior))
    Text("Аванс отдельно · "+rubles(history.advances))
    Text("Расчёт по последним версиям. Авансы и встречные продажи не уменьшают долг автоматически.")
    for(row in history.carried) Text(TradeKey.parse(row.settlement).reference+" · "+rubles(row.value))
    TextButton(opening) {Text("Долги до переноса")}
    HorizontalDivider()
    Text("Поступления и доставка",style=MaterialTheme.typography.titleMedium)
    Text("Накладная открывается со всеми платежами, включая более поздние.")
    key(end,party.id) {
        var bills by remember {mutableStateOf(20)}
        var payments by remember {mutableStateOf(20)}
        if(history.charges.isEmpty()) Text("Нет поступлений")
        for(line in history.charges.take(bills)) {
            TextButton({invoice(line.bill)}) {
                Text(dateLabel(line.day)+" · "+line.role+" · № "+line.bill.take(8))
            }
            Text("Начислено "+rubles(line.total)+" · зачтено "+rubles(line.total-line.left)+" · долг "+rubles(line.left))
        }
        if(history.charges.size>bills) TextButton({bills+=20}) {Text("Ещё поступления")}
        HorizontalDivider()
        Text("Платежи по закупкам",style=MaterialTheme.typography.titleMedium)
        if(history.debits.isEmpty()) Text("Нет платежей")
        for(p in history.debits.take(payments)) {
            val link=p.link
            val purpose=if(link.role==SUPPLIER_CASH) "Общий платёж" else link.role+" · № "+link.bill.take(8)
            Text(dateLabel(p.row.revision.day)+" · "+purpose+" · "+link.describePayment(p.row,state.book))
            val paid=link.creditRub(p.row)
            Text("Зачтено "+rubles(paid-p.unused)+" · аванс "+rubles(p.unused))
        }
        if(history.debits.size>payments) TextButton({payments+=20}) {Text("Ещё платежи")}
    }
}
