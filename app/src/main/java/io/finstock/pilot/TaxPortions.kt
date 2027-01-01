package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.math.BigInteger

// A decision describes an amount within one bill. Even an explicitly
// excluded portion is accounted for here. Never infer how to treat the rest.
internal data class TaxPortion(val source:Posted,val decision:TaxBasis,val full:Long) {
    val remainder=full-decision.amount
}

internal class TaxPortions(val rows:List<TaxPortion>) {
    val ids=rows.mapTo(linkedSetOf()) {it.decision.document}
    private fun sum(kind:Int)=rows.fold(BigInteger.ZERO) {total,row->
        if(row.source.revision.kind==kind) total+row.remainder.toBigInteger() else total
    }
    val income=sum(1)
    val expenses=sum(0)
}

// Resolve against the live revision like Taxes.preview. A void, stale,
// invalid or out-of-period choice belongs in the separate review of errors.
// During editing a line may still carry the preceding bill version.
internal fun Taxes.partialEvidence(h:TaxBill,items:Collection<TaxBasis>):TaxPortions {
    val rub=book.wallets.filter {it.currency=="RUB"}.map {it.id}.toSet()
    val rows=items.mapNotNull {line->
        val tx=cash[line.document] ?: return@mapNotNull null
        val rev=tx.revision
        if(line.bill!=h.id || rev.version!=line.revision || rev.kind !in 0..1 ||
            rev.day !in h.start..h.end || tx.wallet !in rub || rev.voided) return@mapNotNull null
        val amount=kotlin.math.abs(tx.amount)
        if(line.amount !in 0L until amount || line.included && line.amount==0L) return@mapNotNull null
        TaxPortion(tx,line,amount)
    }
    return TaxPortions(rows.sortedWith(compareByDescending<TaxPortion> {it.source.revision.day}
        .thenBy {it.decision.document}))
}

@Composable
internal fun TaxPortionsPanel(h:TaxBill,parts:TaxPortions) {
    if(parts.rows.isEmpty()) return
    var expanded by remember(h.id,h.start,h.end) {mutableStateOf(false)}
    Text("Остаток по частично выбранным операциям · "+parts.rows.size)
    Text("Доходы "+parts.income.calendarMoney()+" · расходы "+parts.expenses.calendarMoney())
    TextButton({expanded=!expanded}) {Text(if(expanded) "Скрыть остатки" else "Проверить остатки по операциям")}
    if(!expanded) return
    Text("Здесь показана разница между полной суммой и указанной частью только для этого начисления. Часть может быть включена или исключена. Проверьте другие обязательства отдельно.")
    ReportPage(parts.rows) {row->
        val rev=row.source.revision
        val line=row.decision
        HorizontalDivider()
        Text(listOf(dateLabel(rev.day),if(rev.kind==1) "Доход" else "Расход",rev.label,rev.title,
            rev.document.take(8)).filter {it.isNotBlank()}.joinToString(" · "))
        Text("В журнале "+rubles(row.full)+" · "+(if(line.included) "включено " else "исключено ")+rubles(line.amount))
        Text("Остаток по операции · "+rubles(row.remainder))
        if(line.reason.isNotBlank()) Text("Основание · "+line.reason)
    }
}
