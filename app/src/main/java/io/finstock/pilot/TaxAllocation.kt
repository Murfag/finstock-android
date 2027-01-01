package io.finstock.pilot

import androidx.room.withTransaction
import java.time.LocalDate

internal data class AllocationLine(val bill:TaxBill,val paid:Long,val before:Long,val after:Long) {
    val dueBefore get()=bill.total-paid
    val dueAfter=bill.total-Math.addExact(Math.subtractExact(paid,before),after)
}

internal data class AllocationReview(val expense:Posted,val version:Int,val lines:List<AllocationLine>,val reason:String)

internal fun Taxes.allocationReview(document:String,parts:Map<String,Long>,reason:String):AllocationReview {
    val tx=cash.getValue(document)
    val prior=payments.filter {it.document==document}.associate {it.bill to it.amount}
    require(prior.isNotEmpty() && prior!=parts && tx.revision.kind==0 && tx.amount<0)
    require(reason.isNotBlank() && reason.length<=256)
    for(values in listOf(prior,parts)) {
        require(values.values.all {it>0L})
        require(values.values.fold(0L,Math::addExact)==Math.negateExact(tx.amount))
    }
    val bills=latest.associateBy {it.id}
    val lines=(prior.keys+parts.keys).sorted().map {id->
        val bill=bills.getValue(id)
        require(bill.business==tx.revision.business)
        AllocationLine(bill,paid(id),prior[id] ?: 0L,parts[id] ?: 0L)
    }
    val last=allocationChanges.asSequence().filter {it.document==document}.maxOfOrNull {it.version} ?: 0
    return AllocationReview(tx,Math.incrementExact(last),lines,reason.trim())
}

internal suspend fun PilotDb.reallocateTaxPayment(seen:AllocationReview)=withTransaction {
    val doc=seen.expense.revision.document
    val parts=seen.lines.filter {it.after>0}.associate {it.bill.id to it.after}
    val current=taxes()
    val fresh=runCatching {current.allocationReview(doc,parts,seen.reason)}.getOrNull()
    if(fresh==null || fresh!=seen) throw TaxPaymentChanged()
    val date=LocalDate.now().toString()
    val dao=taxDao()
    check(dao.clearAllocation(doc)==fresh.lines.count {it.before>0})
    dao.bind(parts.map {(id,amount)->TaxPayment(doc,id,amount)})
    dao.recordAllocation(fresh.lines.map {
        TaxAllocationChange(doc,fresh.version,it.bill.id,it.bill.version,it.before,it.after,date,fresh.reason)
    })
}
