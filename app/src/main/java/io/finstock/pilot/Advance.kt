package io.finstock.pilot

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.withTransaction
import java.time.LocalDate

const val SUPPLIER_CASH="Аванс поставщику"

@Entity(primaryKeys=["document","bill","role"],indices=[Index("bill","role")],
    foreignKeys=[ForeignKey(TradeLink::class,["document"],["document"])])
data class SupplierShare(val document:String,val bill:String,val role:String,val amount:Long)

internal fun Trading.assigned(id:String,role:String):Long =
    shares.filter {it.bill==id && it.role==role}.fold(0L) {a,p->Math.addExact(a,p.amount)}

internal fun TradeState.remaining(doc:String):Long {
    val link=data.links.single {it.document==doc}
    require(link.role==SUPPLIER_CASH)
    val amount=link.creditRub(book.live.single {it.revision.document==doc})
    return data.shares.filter {it.document==doc}.fold(amount) {a,p->Math.subtractExact(a,p.amount)}
}

internal fun TradeState.checkSupplierShares() {
    val advances=data.links.filter {it.role==SUPPLIER_CASH}.associateBy {it.document}
    val bills=data.latest.associateBy {it.id}
    val totals=mutableSetOf<Pair<String,String>>()
    for(p in data.shares) {
        val cash=advances.getValue(p.document)
        val bill=bills.getValue(p.bill)
        require(p.amount>0 && p.role in setOf("Товар","Доставка"))
        require(cash.party==if(p.role=="Товар") bill.supplier else bill.carrier)
        totals.add(p.bill to p.role)
    }
    for((id,role) in totals) {
        require(data.paid(id,role,book)<=data.invoice(bills.getValue(id)).amount(role))
    }
    for(doc in advances.keys) require(remaining(doc)>=0)
}

internal suspend fun PilotDb.supplierAdvance(party:String,p:SettlementInput):String=withTransaction {
    val s=tradingState()
    val j=journal()
    val debit=p.debit(s.book.wallets.single {it.id==p.wallet && !it.archived})
    require(LocalDate.parse(p.day).toString()==p.day)
    val supplier=s.suppliers.single {it.id==party}
    val doc=if(p.existing!=null) {
        val prior=s.book.live.single {it.revision.document==p.existing}
        require(prior.wallet==p.wallet && prior.amount== -debit && prior.revision.day==p.day &&
            prior.revision.business && prior.revision.kind==0 && !j.isTax(p.existing) &&
            j.links(p.existing).isEmpty() && s.book.settlements.none {it.document==p.existing})
        p.existing
    } else {
        val row=Draft(kind=0,wallet=p.wallet,amount=display(debit),day=p.day,business=true,
            label=SUPPLIER_CASH,title=supplier.name,note="Платёж до распределения")
        check(j.commit(row,source="Закупка"))
        row.document
    }
    tradeDao().attach(TradeLink(doc,doc,party,SUPPLIER_CASH,p.settledRub()))
    doc
}

internal suspend fun PilotDb.distributeSupplierPayment(doc:String,prior:List<SupplierShare>,parts:List<SupplierShare>)=withTransaction {
    val dao=tradeDao()
    fun List<SupplierShare>.index()=associateBy {it.bill to it.role}
    val state=tradingState()
    val current=state.data.shares.filter {it.document==doc}
    require(prior.size==current.size && prior.index()==current.index())
    require(parts.all {it.document==doc && it.amount>0} && parts.index().size==parts.size)
    state.remaining(doc)
    dao.clearShares(doc)
    if(parts.isNotEmpty()) dao.allocate(parts)
    tradingState().checkSupplierShares()
}

internal suspend fun PilotDb.unlinkAdvance(expected:TradeLink)=withTransaction {
    val state=tradingState()
    require(expected.role==SUPPLIER_CASH && expected in state.data.links && state.data.shares.none {it.document==expected.document})
    tradeDao().detach(expected.document)
}
