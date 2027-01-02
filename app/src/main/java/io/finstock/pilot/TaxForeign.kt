package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.math.BigInteger

// Review in original units only. A wallet's carrying value or an exchange
// rate entered for a trip is not evidence of a tax conversion rule.
internal data class ForeignTaxRow(val payment:Posted,val wallet:Wallet)
internal class ForeignTaxGroup(val currency:String,val rows:List<ForeignTaxRow>) {
    private fun sum(kind:Int)=rows.fold(BigInteger.ZERO) {total,row->
        val p=row.payment
        if(p.revision.kind==kind) total+p.amount.toBigInteger().abs() else total
    }
    val income=sum(1)
    val expenses=sum(0)
    fun caption():String {
        fun value(n:BigInteger)=n.toBigDecimal(2).toPlainString().replace('.',',')
        return currency+" · доходы "+value(income)+" · расходы "+value(expenses)
    }
}

internal fun Taxes.foreignTaxRows(h:TaxBill):List<ForeignTaxRow> {
    val wallets=book.wallets.filter {it.currency!="RUB"}.associateBy {it.id}
    if(wallets.isEmpty()) return emptyList()
    return book.inPeriod(h.start..h.end).mapNotNull {p->
        val account=wallets[p.wallet] ?: return@mapNotNull null
        if(p.revision.kind in 0..1 && p.revision.business==h.business) ForeignTaxRow(p,account) else null
    }
}

internal fun Taxes.foreignTaxGroups(h:TaxBill)=foreignTaxRows(h)
    .groupBy {it.wallet.currency}.toSortedMap().map { (currency,rows)->ForeignTaxGroup(currency,rows) }

@Composable
internal fun ForeignTaxPanel(state:Taxes,h:TaxBill) {
    val groups=remember(state,h.business,h.start,h.end) {state.foreignTaxGroups(h)}
    if(groups.isEmpty()) return
    var opened by remember(groups) {mutableStateOf("")}
    val owner=if(h.business) "ИП" else "Личное"
    Text("Валютные операции · "+owner+" · "+groups.sumOf {it.rows.size},style=MaterialTheme.typography.titleMedium)
    Text("Сверьте отдельно с документами. В рублёвые суммы эти операции не входят. Курс кошелька здесь не применяется.")
    for(group in groups) {
        Text(group.caption())
        val currency=group.currency
        val show=opened==currency
        TextButton({opened=if(show) "" else currency}) {
            Text((if(show) "Скрыть операции " else "Показать операции ")+currency)
        }
        if(show) key(currency) {
            ReportPage(group.rows) {row->
                val p=row.payment
                val r=p.revision
                HorizontalDivider()
                Text(dateLabel(r.day)+" · "+(if(r.kind==1) "Доход" else "Расход")+" · "+
                    display(Math.abs(p.amount))+" "+currency)
                Text(listOf(row.wallet.name,r.label,r.title,r.document.take(8)).filter {it.isNotBlank()}.joinToString(" · "))
            }
        }
    }
}
