package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException

// A one-shot decision about retaining an existing override, not a statutory
// calculation. Only immutable bill versions and evidence go into the journal.
internal data class AdjustmentReview(
    val previous:TaxBill,val next:TaxBill,val scope:TaxScope?,
    val selected:Map<String,TaxBasis>,val paid:Long,val overlaps:Set<String>,
    val originalRevisions:Map<String,Int?>,val shared:List<SharedEvidence>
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
        preview(next,items).overlaps,prior.keys.associateWith {cash[it]?.revision?.version},
        sharedEvidence(next,items))
}

internal data class OriginalSelection(val value:RecordedSelection?)

@Composable
internal fun rememberOriginalSelection(dao:TaxDao,state:Taxes,old:TaxBill):OriginalSelection? {
    val saved by rememberLoad<OriginalSelection>(dao,state,old) {
        try {OriginalSelection(dao.compareEvidence(state,old).after)}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {OriginalSelection(null)}
    }
    return saved
}

@Composable
internal fun EvidencePreview(result:OriginalSelection?,old:TaxBill,current:BasisSummary?,items:List<TaxBasis>) {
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

// A shared movement may be deliberate. Report arithmetic only and keep the
// automatic rule gate closed even when the portions add up exactly.
internal data class OtherPortion(val bill:TaxBill,val line:TaxBasis)

internal data class SharedEvidence(
    val own:TaxBasis,val others:List<OtherPortion>,val currentRevision:Int?,val full:java.math.BigInteger?
) {
    val sum=others.fold(own.amount.toBigInteger()) {total,part->total+part.line.amount.toBigInteger()}
    val difference=full?.let {sum-it}
}

internal fun Taxes.sharedEvidence(h:TaxBill,items:Collection<TaxBasis>):List<SharedEvidence> {
    val selected=items.filter {it.included && it.amount>0}.associateBy {it.document}
    if(selected.isEmpty()) return emptyList()
    val others=latest.asSequence().filter {it.id!=h.id && it.business==h.business}
        .flatMap {bill->sources(bill).asSequence().filter {it.included && it.document in selected}
            .map {OtherPortion(bill,it)}}
        .groupBy {it.line.document}
    return others.map {(id,parts)->
        val own=selected.getValue(id)
        val row=cash[id]
        val rev=row?.revision?.version
        val full=if(row!=null && own.revision==rev && row.revision.kind in 0..1 &&
            row.revision.day in h.start..h.end && parts.all {it.line.revision==rev} &&
            book.wallets.any {it.id==row.wallet && it.currency=="RUB"}) row.amount.toBigInteger().abs() else null
        SharedEvidence(own,parts.sortedBy {it.bill.id},rev,full)
    }.sortedBy {it.own.document}
}

@Composable
internal fun SharedEvidencePanel(state:Taxes,h:TaxBill,items:Collection<TaxBasis>) {
    val rows=remember(state,h,items) {state.sharedEvidence(h,items)}
    if(rows.isEmpty()) return
    var open by remember(h.id) {mutableStateOf(false)}
    TextButton({open=!open}) {
        Text(if(open) "Скрыть распределение" else "Сверить доли по обязательствам · "+rows.size)
    }
    if(!open) return
    Text("Сравниваем выбранные части одной операции. Основания для каждого начисления проверьте отдельно.")
    ReportPage(rows) {row->
        HorizontalDivider()
        val tx=state.cash[row.own.document]
        val title=if(tx==null) "Операция недоступна" else
            listOf(dateLabel(tx.revision.day),tx.revision.label,tx.revision.title).filter {it.isNotBlank()}.joinToString(" · ")
        Text(title+" · "+row.own.document.take(6))
        Text("Здесь · "+rubles(row.own.amount)+" · версия операции "+row.own.revision)
        for(part in row.others) {
            Text(part.bill.name+" · версия начисления "+part.bill.version+" · "+rubles(part.line.amount))
            Text(dateLabel(part.bill.start)+" — "+dateLabel(part.bill.end)+" · версия операции "+part.line.revision)
            Text("Основание · "+part.line.reason)
        }
        val delta=row.difference
        when {
            delta==null || row.full==null -> Text("Операция изменилась, отменена или вне периода. Сверьте версии до сравнения долей.",
                color=MaterialTheme.colorScheme.error)
            else -> {
                Text("Выбрано "+row.sum.calendarMoney()+" из "+row.full.calendarMoney())
                when {
                    delta.signum()>0 -> Text("Сверх суммы операции · "+delta.calendarMoney(),color=MaterialTheme.colorScheme.error)
                    delta.signum()<0 -> Text("Разница до полной суммы · "+delta.abs().calendarMoney())
                    else -> Text("Выбранные части совпадают с суммой операции.")
                }
            }
        }
    }
}

// The journal can change independently of a saved tax selection. A row that
// has left the period needs a visible decision, even when a search is active.
internal data class UnavailableBasis(
    val line:TaxBasis, val recorded:RecordedEvidence?, val latest:Posted?, val reasons:List<String>
)

internal fun Taxes.unavailableBasis(
    items:Collection<TaxBasis>,recorded:RecordedSelection?,start:String,end:String
):List<UnavailableBasis> {
    val currencies=book.wallets.associate {it.id to it.currency}
    return items.mapNotNull {item->
        val latest=cash[item.document]
        val reasons=buildList {
            if(latest==null) add("В журнале операция отменена")
            else {
                val rev=latest.revision
                if(rev.day !in start..end) add("За пределами периода · "+dateLabel(rev.day))
                if(rev.kind !in 0..1) add("В журнале теперь перевод")
                if(currencies[latest.wallet]!="RUB") add("Счёт в другой валюте")
            }
        }
        val original=recorded?.byId?.get(item.document)?.takeIf {it.line.revision==item.revision}
        if(reasons.isEmpty()) null else UnavailableBasis(item,original,latest,reasons)
    }
}

@Composable
internal fun UnavailableBasisPanel(
    state:Taxes,chosen:Map<String,TaxBasis>,saved:OriginalSelection?,start:String,end:String,
    removed:Map<String,TaxBasis>,remove:(TaxBasis)->Unit,restore:(TaxBasis)->Unit
) {
    val issues=remember(state,chosen,saved,start,end) {
        state.unavailableBasis(chosen.values,saved?.value,start,end)
    }
    if(issues.isEmpty() && removed.isEmpty()) return
    val wallets=remember(state) {state.book.wallets.associateBy {it.id}}
    if(issues.isNotEmpty()) {
        Text("Недоступные операции · "+issues.size,style=MaterialTheme.typography.titleMedium)
        Text("Проверьте период и исходную запись. Удаление из уточнения не меняет журнал и предыдущие начисления.")
        ReportPage(issues) {row->
            HorizontalDivider()
            val item=row.line
            val original=row.recorded
            Text("Операция · "+item.document.take(8))
            if(original!=null) {
                Text(listOf(dateLabel(original.day),original.label,original.title,
                    wallets[original.wallet]?.name.orEmpty()).filter {it.isNotBlank()}.joinToString(" · "))
                Text((if(original.kind==1) "Поступление" else "Расход")+" по документу · "+
                    original.posting.toBigInteger().abs().calendarMoney())
            }
            if(item.amount>=0) Text((if(item.included) "Включено" else "Исключено")+" · "+rubles(item.amount))
            else Text("Сумма в уточнении не заполнена")
            if(item.reason.isNotBlank()) Text("Основание · "+item.reason)
            for(reason in row.reasons) Text(reason,color=MaterialTheme.colorScheme.error)
            row.latest?.let {tx->
                val account=wallets[tx.wallet]
                Text(listOf("Сейчас",dateLabel(tx.revision.day),tx.revision.label,tx.revision.title,
                    account?.name.orEmpty(),display(tx.amount)+" "+account?.currency.orEmpty())
                    .filter {it.isNotBlank()}.joinToString(" · "))
            }
            OutlinedButton({remove(item)}) {Text("Убрать из уточнения · "+item.document.take(8))}
        }
    }
    if(removed.isNotEmpty()) {
        Text("Убрано из уточнения · "+removed.size)
        ReportPage(removed.values.toList()) {line->
            val original=saved?.value?.byId?.get(line.document)?.takeIf {it.line.revision==line.revision}
            val name=original?.label ?: state.cash[line.document]?.revision?.label.orEmpty()
            TextButton({restore(line)}) {
                Text(listOf("Вернуть в уточнение",name,line.document.take(8)).filter {it.isNotBlank()}.joinToString(" · "))
            }
        }
    }
}
