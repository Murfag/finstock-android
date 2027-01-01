package io.finstock.pilot

import androidx.room.Embedded
import java.math.BigInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class RecordedEvidence(
    @Embedded val line:TaxBasis, val day:String, val label:String, val title:String,
    val kind:Int, val business:Boolean, val wallet:String, val posting:Long
)

internal data class RecordedSelection(
    val bill:TaxBill, val byId:Map<String,RecordedEvidence>,
    val income:BigInteger, val expenses:BigInteger, val excluded:BigInteger,
    val calculation:RuleTrace?=null
) {
    val difference get()=income-expenses
}

internal data class EvidenceChange(
    val document:String, val before:RecordedEvidence?, val after:RecordedEvidence?,
    val latest:Posted?, val otherBills:List<Pair<TaxBill,TaxBasis>>
) {
    val changed get()=before==null || after==null ||
        before.line.copy(version=after.line.version)!=after.line
    val needsCheck get()=after!=null && latest?.revision?.version!=after.line.revision
    val status get()=when {
        before==null -> "Добавлена"
        after==null -> "Убрана"
        changed -> "Изменена"
        else -> "Без изменений"
    }
}

internal data class TaxComparison(
    val before:RecordedSelection?, val after:RecordedSelection, val rows:List<EvidenceChange>
) {
    val amountDelta=before?.let {after.bill.total.toBigInteger()-it.bill.total.toBigInteger()}
    val differenceDelta=before?.let {after.difference-it.difference}
    val changes=rows.count {it.changed}
    val stale=rows.count {it.needsCheck}
}

// Uses the same snapshot as the open tax card. Persisted revisions are immutable.
// Missing join rows must fail visibly, never turn a historical amount into zero.
internal suspend fun TaxDao.compareEvidence(state:Taxes,bill:TaxBill,rules:RuleBook=approvedRules):TaxComparison=withContext(Dispatchers.Default) {
    require(bill in state.history)
    val prior=if(bill.version==1) null else state.history.single {it.id==bill.id && it.version==bill.version-1}
    val versions=listOfNotNull(prior?.version,bill.version)
    val recorded=recordedEvidence(bill.id,versions).groupBy {it.line.version}
    fun selection(h:TaxBill):RecordedSelection {
        val rows=recorded[h.version].orEmpty()
        val byId=rows.associateBy {it.line.document}
        val sources=state.sources(h)
        check(rows.size==byId.size && sources.size==rows.size && sources.all {byId[it.document]?.line==it})
        var income=BigInteger.ZERO
        var expenses=BigInteger.ZERO
        var excluded=BigInteger.ZERO
        for(row in rows) {
            val amount=row.line.amount.toBigInteger()
            check(row.kind in 0..1 && amount.signum()>=0 && amount<=row.posting.toBigInteger().abs())
            if(!row.line.included) excluded+=amount
            else if(row.kind==1) income+=amount
            else expenses+=amount
        }
        val calculation=if(h.rule==MANUAL_RULE) null else {
            val scope=requireNotNull(state.scope(h))
            rules.forRecord(scope,h).replay(scope,h,rows)
        }
        return RecordedSelection(h,byId,income,expenses,excluded,calculation)
    }
    val before=prior?.let(::selection)
    val after=selection(bill)
    val other=state.latest.filter {it.id!=bill.id && it.business==bill.business}
        .flatMap {h->state.sources(h).filter {it.included}.map {h to it}}
        .groupBy {it.second.document}
    val old=before?.byId.orEmpty()
    val rows=(after.byId.keys+old.keys).map {id->
        EvidenceChange(id,old[id],after.byId[id],state.cash[id],other[id].orEmpty())
    }
    TaxComparison(before,after,rows)
}
