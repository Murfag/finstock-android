package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException

// A one-shot decision about retaining an existing override, not a statutory
// calculation. Only immutable bill versions and evidence go into the journal.
internal data class AdjustmentReview(
    val previous:TaxBill,val next:TaxBill,val scope:TaxScope?,
    val selected:Map<String,TaxBasis>,val paid:Long,val overlaps:Set<String>,
    val originalRevisions:Map<String,Int?>
)

internal class AdjustmentChanged:IllegalStateException()

internal fun Taxes.retainedAdjustment(next:TaxBill,items:List<TaxBasis>,selectedScope:TaxScope?):AdjustmentReview? {
    if(next.adjustment==null) return null
    val old=latest.singleOrNull {it.id==next.id} ?: return null
    if(old.adjustment!=next.adjustment) return null
    val prior=sources(old).associateBy {it.document}
    val selected=items.associateBy {it.document}
    require(selected.size==items.size)
    // A new version number alone is not a change of evidence.
    val sameLines=prior.size==selected.size && selected.all {(id,row)->
        prior[id]?.copy(version=next.version)==row
    }
    if(sameLines && !stale(old) && scope(old)==selectedScope &&
        old.start==next.start && old.end==next.end && old.direction==next.direction &&
        old.regime==next.regime && old.business==next.business && old.source==next.source &&
        old.rule==next.rule && old.amount==next.amount) return null
    return AdjustmentReview(old,next.copy(confirmed=false),selectedScope,selected,paid(old.id),
        preview(next,items).overlaps,prior.keys.associateWith {cash[it]?.revision?.version})
}

private data class OriginalSelection(val value:RecordedSelection?)

@Composable
internal fun EvidencePreview(dao:TaxDao,state:Taxes,old:TaxBill,current:BasisSummary?,items:List<TaxBasis>) {
    val saved by rememberLoad<OriginalSelection>(dao,state,old) {
        try {OriginalSelection(dao.compareEvidence(state,old).after)}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {OriginalSelection(null)}
    }
    val result=saved
    when {
        result==null -> Text("Загружаем предыдущий состав…")
        result.value==null -> Text("Не удалось получить сохранённые суммы. Сверьте историю начисления.",
            color=MaterialTheme.colorScheme.error)
        else -> {
            val recorded=result.value
            val byId=remember(items) {items.associateBy {it.document}}
            val removed=recorded.byId.keys.count {it !in byId}
            val added=byId.keys.count {it !in recorded.byId}
            val changed=byId.count {(id,line)->
                val first=recorded.byId[id]?.line
                first!=null && first.copy(version=line.version)!=line
            }
            Text("Операции к версии "+old.version+" · добавлено "+added+" · убрано "+removed+" · изменено "+changed)
            if(current==null || current.unresolved.isNotEmpty()) {
                Text("Сравнение сумм появится после проверки всех выбранных операций.")
                return
            }
            Text("Выбранные суммы до и после правки",style=MaterialTheme.typography.titleMedium)
            Text("Доходы · "+recorded.income.calendarMoney()+" → "+rubles(current.income))
            Text("Расходы · "+recorded.expenses.calendarMoney()+" → "+rubles(current.expenses))
            Text("Исключено · "+recorded.excluded.calendarMoney()+" → "+rubles(current.excluded))
            val difference=current.income.toBigInteger()-current.expenses.toBigInteger()
            Text("Изменение разницы доходов и расходов · "+(difference-recorded.difference).calendarMoney())
        }
    }
}
