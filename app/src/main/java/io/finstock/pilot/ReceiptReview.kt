package io.finstock.pilot

import java.time.LocalDate

internal class ReceiptChanged:IllegalStateException()

internal data class ReceiptEffect(
    val deal:Deal,val before:Long,val after:Long,val due:Long,val nextDue:Long,
    val recognized:String?,val nextRecognized:String?,val notice:DueNotice?
) {
    fun canResume(now:Long)=nextDue>0L && notice?.closed==true && notice.epoch()>now
}

internal data class ReceiptReview(
    val receipt:Posted,val buyer:String,val day:String,val amount:Long,val unlink:Boolean,
    val parts:Map<String,Long>,val advance:Long,val effects:List<ReceiptEffect>
)

// Deal dates depend on all receipts, including those outside the client history filter.
// Keep a credit's original payment date even if it was assigned from an advance later.
internal fun SalesState.reviewReceipt(doc:String,day:String,amount:Long,parts:Map<String,Long>,
                                      unlink:Boolean=false):ReceiptReview {
    val receipt=cash.getValue(doc)
    val buyer=receipts.getValue(doc).party
    require(amount>0 && LocalDate.parse(day).toString()==day)
    require(day>=trade.book.wallets.single {it.id==receipt.wallet}.since)
    if(unlink) require(parts.isEmpty() && day==receipt.revision.day && amount==receipt.amount)
    val previous=data.credits.filter {it.document==doc}.associate {it.deal to it.amount}
    require(previous.keys.containsAll(parts.keys) && parts.values.all {it>0L})
    val free=Math.subtractExact(amount,parts.values.fold(0L,Math::addExact))
    require(free>=0L)
    val deals=data.deals.associateBy {it.id}
    val notices=data.notices.associateBy {it.deal}
    val otherDates=mutableMapOf<String,String>()
    for(c in data.credits) if(c.document!=doc && c.deal in previous) {
        otherDates[c.deal]=maxOf(otherDates[c.deal].orEmpty(),cash.getValue(c.document).revision.day)
    }
    val effects=previous.keys.sorted().map {id->
        val deal=deals.getValue(id)
        require(deal.customer==buyer)
        val result=result(deal)
        val prior=previous.getValue(id)
        val next=parts[id] ?: 0L
        val left=Math.subtractExact(Math.addExact(result.due,prior),next)
        require(left>=0L)
        val recognized=if(left!=0L) null else result.fulfilled?.let {
            maxOf(it,otherDates[id].orEmpty(),if(next>0L) day else "")
        }
        ReceiptEffect(deal,prior,next,result.due,left,result.recognized,recognized,notices[id])
    }
    return ReceiptReview(receipt,buyer,day,amount,unlink,parts.toMap(),if(unlink) 0L else free,effects)
}

internal fun SalesState.reviewUnlink(doc:String):ReceiptReview {
    val tx=cash.getValue(doc)
    return reviewReceipt(doc,tx.revision.day,tx.amount,emptyMap(),true)
}
