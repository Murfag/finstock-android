package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.RoundingMode

internal fun Ledger.explainMovement(id:String):OperationValue?=Valuation(wallets,rows,id).trace

private fun unitPrice(numerator:Long,denominator:Long):String =
    numerator.toBigDecimal().divide(denominator.toBigDecimal(),10,RoundingMode.HALF_UP)
        .stripTrailingZeros().toPlainString().replace('.',',')

internal fun Posted.rateLines(source:Wallet,target:Wallet):List<String> {
    if(source.currency==target.currency) return emptyList()
    val from=source.currency
    val to=target.currency
    val paid=Math.negateExact(amount)
    val credited=requireNotNull(received)
    return buildList {
        val raw=revision.rate
        if(raw.isNotBlank()) add("Введённый курс · 1 $to = "+raw.replace('.',',')+" $from")
        add("По суммам без комиссии · 1 $to ≈ "+unitPrice(paid,credited)+" $from")
        add("1 $from ≈ "+unitPrice(credited,paid)+" $to")
    }
}

// Show the current end balances if the transfer and its fee are both reversed.
// Valuation of later consumption is recalculated independently by Ledger.impact.
internal fun Ledger.transferReversal(row:Posted):List<String> {
    val to=row.target ?: return emptyList()
    val accounts=wallets.associateBy {it.id}
    fun change(id:String,delta:Long):String {
        val wallet=accounts.getValue(id)
        val current=balances.getValue(id)
        val projected=Math.addExact(current,delta)
        return wallet.name+" · "+display(current)+" → "+display(projected)+" "+wallet.currency
    }
    return buildList {
        add("Остатки после отмены")
        add(change(row.wallet,Math.subtractExact(row.fee,row.amount)))
        add(change(to,Math.negateExact(requireNotNull(row.received))))
        if(row.fee>0) add("Комиссия тоже отменится · "+display(row.fee)+" "+accounts.getValue(row.wallet).currency)
    }
}

private fun WalletStep.label(state:CurrencyState):String {
    val amount=display(state.quantity)+" "+wallet.currency
    return if(wallet.currency=="RUB") amount else amount+" · "+rubles(state.rub)
}

@Composable
internal fun MovementHistory(ledger:Ledger,row:Posted) {
    val id=row.revision.document
    var show by remember(row.revision.action) {mutableStateOf(false)}
    TextButton({show=!show}) {Text(if(show) "Скрыть расчёт" else "Как изменились остатки")}
    if(!show) return
    val result by rememberLoad<Result<OperationValue?>>(ledger,id) {
        withContext(Dispatchers.Default) {runCatching {ledger.explainMovement(id)}}
    }
    if(result==null) { LinearProgressIndicator();return }
    val trace=result?.getOrNull()
    if(trace==null) {Text("Расчёт недоступен. Проверьте текущую версию операции.");return}
    Text("На момент операции · "+dateLabel(row.revision.day))
    for(step in listOfNotNull(trace.source,trace.target)) {
        Text(step.wallet.name,style=MaterialTheme.typography.titleMedium)
        Text("До · "+step.label(step.before))
        Text("После · "+step.label(step.after))
    }
    if(trace.source.wallet.currency!="RUB" || trace.target?.wallet?.currency?.let {it!="RUB"}==true) {
        Text("Учётная стоимость · "+rubles(trace.cost.rub))
        Text(trace.cost.origin)
    }
    if(row.fee>0) Text("Стоимость комиссии · "+rubles(trace.cost.fee))
    if(row.target!=null) Text("Сумма перевода не входит в доходы и расходы. Комиссия учитывается отдельно.")
}
