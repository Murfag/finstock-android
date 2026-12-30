package io.finstock.pilot

import androidx.room.withTransaction

const val DEAL_EXPENSE="Прямой расход сделки"
const val STAGE_EXPENSE="Прямой расход производства"
val directRoles=setOf(DEAL_EXPENSE,STAGE_EXPENSE)

data class CostTarget(val id:String,val role:String,val day:String,val title:String,val cost:Long,val paid:Long) {
    val left get()=Math.subtractExact(cost,paid)
}

fun SalesState.costTargets():List<CostTarget> {
    val linked=trade.data.links.filter {it.role in directRoles}.groupBy {it.bill to it.role}
    fun paid(id:String,role:String)=linked[id to role].orEmpty().fold(0L) {sum,link->
        Math.subtractExact(sum,cash.getValue(link.document).amount)
    }
    val products=shop.outputs.groupBy {it.action}
    return buildList {
        for(d in data.deals) if(d.direct>0) add(CostTarget(d.id,DEAL_EXPENSE,d.day,
            trade.name(d.customer)+" · "+d.service.ifBlank {"Продажа"},d.direct,paid(d.id,DEAL_EXPENSE)))
        for(c in shop.stages) {
            val total=products[c.id].orEmpty().fold(c.direct) {sum,p->Math.addExact(sum,p.direct)}
            if(total>0) add(CostTarget(c.id,STAGE_EXPENSE,c.day,
                "Партия "+c.batch.take(6)+" · этап "+c.stage,total,paid(c.id,STAGE_EXPENSE)))
        }
    }.sortedByDescending {it.day}
}

fun SalesState.checkTradeLinks(taxDocs:Set<String>) {
    trade.checkSupplierShares()
    val contracts=trade.book.settlements.map {it.document}.toSet()
    val rub=trade.book.wallets.filter {it.currency=="RUB"}.map {it.id}.toSet()
    val bills=trade.data.latest.associateBy {it.id}
    val sales=data.deals.associateBy {it.id}
    val targets=costTargets().associateBy {it.id to it.role}
    for((pair,links) in trade.data.links.groupBy {it.bill to it.role}) {
        val (id,role)=pair
        val paid=links.fold(0L) {sum,l->
            val row=cash.getValue(l.document)
            require(l.document !in taxDocs && l.document !in contracts && row.revision.business)
            if(row.wallet in rub) require(l.settledRub==null)
            else require(role in listOf("Товар","Доставка",SUPPLIER_CASH) && (l.settledRub ?: 0L)>0L)
            require(row.revision.kind==if(role==CLIENT_PAYMENT) 1 else 0)
            Math.addExact(sum,if(role==CLIENT_PAYMENT) row.amount else l.creditRub(row))
        }
        when(role) {
            SUPPLIER_CASH->require(links.single().document==id && paid>0)
            CLIENT_PAYMENT->require(links.single().document==id && paid>0)
            OUTBOUND_FREIGHT-> {
                val d=sales.getValue(id)
                require(paid<=d.shipping && links.all {it.party==d.customer})
            }
            "Товар","Доставка"-> {
                val bill=bills.getValue(id)
                require(links.all {it.party==if(role=="Товар") bill.supplier else bill.carrier})
                require(Math.addExact(paid,trade.data.assigned(id,role))<=trade.data.invoice(bill).amount(role))
            }
            in directRoles->require(targets.getValue(pair).left>=0)
            else->throw ImportIssue("TradeLink · неизвестная роль")
        }
    }
}

suspend fun PilotDb.reconcileExpense(target:CostTarget,row:Posted,party:String,remove:Boolean)=withTransaction {
    val state=salesState()
    val id=row.revision.document
    require(state.cash[id]==row && target in state.costTargets())
    require(journal().links(id).isEmpty() && !journal().isTax(id))
    val link=TradeLink(id,target.id,party,target.role)
    if(remove) {
        require(journal().tradeLink(id)==link)
        tradeDao().detach(id)
    } else {
        require(journal().tradeLink(id)==null && state.trade.data.directory.any {it.id==party && it.supplier})
        require(row.amount<0 && Math.negateExact(row.amount)<=target.left)
        tradeDao().attach(link)
    }
    salesState().checkTradeLinks(taxes().payments.map {it.document}.toSet())
}
