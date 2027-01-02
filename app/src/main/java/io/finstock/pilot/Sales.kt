package io.finstock.pilot

import androidx.room.*
import java.time.LocalDate
import java.math.BigDecimal
import java.math.RoundingMode

const val CLIENT_PAYMENT="Оплата покупателя"
const val OUTBOUND_FREIGHT="Отправка"
@Entity(indices=[Index("customer"),Index("day")])
data class CustomerOrder(@PrimaryKey val id:String,val customer:String,val day:String,val due:String,val note:String)
@Entity(primaryKeys=["orderId","variant"])
data class Ordered(val orderId:String,val variant:String,val quantity:String,val price:String,val unit:String)

@Entity(indices=[Index("customer"),Index("orderId"),Index("day")])
data class Deal(@PrimaryKey val id:String,val customer:String,val day:String,val note:String="",val orderId:String="",
    val currency:String="RUB",val service:String="",val direct:Long=0,val freight:Long=0,val compensation:Long=0,
    val carrier:String="",val clientPays:Boolean=false,val kg:String="") {
    val shipping get()=if(clientPays) 0L else freight
    fun perKg():Long?=if(kg.isBlank()) null else freight.toBigDecimal().divide(number(kg),0,RoundingMode.HALF_UP).longValueExact()
}

@Entity(primaryKeys=["deal","variant"])
data class Sold(val deal:String,val variant:String,val quantity:String,val price:String,val unit:String) {
    fun total()=(number(quantity)*number(price,6)).movePointRight(2).setScale(0,RoundingMode.HALF_UP).longValueExact()
}

@Entity(indices=[Index("deal"),Index("day")])
data class Handover(@PrimaryKey val id:String,val deal:String,val day:String,val place:String="")
@Entity(primaryKeys=["delivery","variant"])
data class Delivered(val delivery:String,val variant:String,val quantity:String,val unit:String)
@Entity(primaryKeys=["document","deal"])
data class Credit(val document:String,val deal:String,val amount:Long)
@Entity
data class DueNotice(@PrimaryKey val deal:String,val due:String,val note:String,val closed:Boolean=false)
data class PersonalPrice(val amount:String,val day:String)
data class DealResult(val total:Long,val paid:Long,val fulfilled:String?,val recognized:String?,val expected:Long?,
                      val hours:BigDecimal?,val paidOn:String?) {
    val due get()=total-paid
    val earned get()=expected?.takeIf {recognized!=null}
    val hourly get()=earnedPerHour(earned,hours)
}
data class ClientData(val orders:List<CustomerOrder>,val ordered:List<Ordered>,val deals:List<Deal>,val lines:List<Sold>,
    val transfers:List<Handover>,val delivered:List<Delivered>,val credits:List<Credit>,val notices:List<DueNotice>)
data class SalesState(val trade:TradeState,val data:ClientData,val shop:ShopData) {
    // The flag controls new business. Historical reports must also cover parties
    // that only have an order, a free advance or an imported balance.
    val clients=trade.data.directory.filter {it.customer}
    internal val customerHistoryIds by lazy {
        buildSet<String> {
            data.orders.mapTo(this) {it.customer}
            data.deals.mapTo(this) {it.customer}
            receipts.values.mapTo(this) {it.party}
            trade.priorKeys.filter {it.customer}.mapTo(this) {it.party}
        }
    }
    internal val historyClients by lazy {
        trade.data.directory.filter {it.customer || it.id in customerHistoryIds}
    }
    val stock=trade.stock
    val receipts=trade.data.links.filter {it.role==CLIENT_PAYMENT}.associateBy {it.document}
    val cash=trade.book.live.associateBy {it.revision.document}
    val minutes by lazy {shop.minutesByItem(stock)}
    private val lastWorkDay by lazy {shop.times.maxOfOrNull {it.day}.orEmpty()}
    internal fun minutesThrough(end:String):Map<String,BigDecimal> =
        if(end>=lastWorkDay) minutes else shop.minutesByItem(stock,end)
    val items by lazy {stock.items.associateBy {it.id}}
    fun personal(client:String,variant:String,unit:String,day:String,currency:String="RUB"):PersonalPrice? {
        val history=data.lines.filter { it.variant==variant && it.unit==unit }.associateBy {it.deal}
        return data.deals.firstOrNull { it.currency==currency && it.customer==client && it.day<=day && it.id in history }
            ?.let { PersonalPrice(history.getValue(it.id).price,it.day) }
    }
    fun advance(doc:String):Long {
        require(doc in receipts)
        return cash.getValue(doc).amount-data.credits.filter {it.document==doc}.fold(0L) {a,v->Math.addExact(a,v.amount)}
    }
    private val byDeal by lazy {data.lines.groupBy {it.deal}}
    private val handovers by lazy {data.transfers.groupBy {it.deal}}
    private val shipmentsById by lazy {data.delivered.groupBy {it.delivery}}
    private val paymentsByDeal by lazy {data.credits.groupBy {it.deal}}
    private val timings by lazy {shop.times.groupBy {it.reference}}
    internal val movementsByRef by lazy {stock.moves.filter {it.handoverDebit}.groupBy {it.reference}}
    fun sold(id:String)=byDeal[id].orEmpty()
    fun shipments(id:String):List<Delivered> {
        return handovers[id].orEmpty().flatMap {shipmentsById[it.id].orEmpty()}
    }
    fun pending(line:Sold)=number(line.quantity)-shipments(line.deal).filter {it.variant==line.variant}
        .fold(BigDecimal.ZERO) {a,l->a+number(l.quantity)}
    fun outstanding(o:Ordered):BigDecimal {
        val ids=data.deals.filter {it.orderId==o.orderId}.map {it.id}.toSet()
        return number(o.quantity)-data.lines.filter {it.deal in ids && it.variant==o.variant}
            .fold(BigDecimal.ZERO) {a,l->a+number(l.quantity)}
    }
    internal fun dealTotal(d:Deal)=sold(d.id).fold(d.compensation) {a,l->Math.addExact(a,l.total())}
    fun result(d:Deal):DealResult {
        val lines=sold(d.id)
        val total=dealTotal(d)
        val credit=paymentsByDeal[d.id].orEmpty()
        val paid=credit.fold(0L) {a,l->Math.addExact(a,l.amount)}
        val paidOn=if(paid==total) credit.maxOfOrNull {cash.getValue(it.document).revision.day} else null
        val transfers=handovers[d.id].orEmpty()
        val ids=transfers.map {it.id}.toSet()
        val finished=if(lines.all {pending(it).signum()==0}) transfers.maxOfOrNull {it.day} else null
        val day=if(finished!=null && paidOn!=null) maxOf(finished,paidOn) else null
        val movements=ids.flatMap {movementsByRef[it].orEmpty()}
        val profit=if(finished==null || movements.any {it.amount==null}) null else {
            val cost=movements.fold(Math.addExact(d.direct,d.shipping)) {a,r->Math.addExact(a,requireNotNull(r.amount))}
            Math.subtractExact(total,cost)
        }
        return DealResult(total,paid,finished,day,profit,effort(d.id,movements,"9999-12-31"),paidOn)
    }

    internal fun hoursThrough(deal:String,end:String,through:Map<String,BigDecimal> = minutesThrough(end)):BigDecimal? {
        val moves=handovers[deal].orEmpty().filter {it.day<=end}.flatMap {movementsByRef[it.id].orEmpty()}
        return effort(deal,moves,end,through)
    }

    private fun effort(deal:String,movements:List<StockMove>,end:String,production:Map<String,BigDecimal> = minutes):BigDecimal? {
        var time=timings[deal].orEmpty().filter {it.day<=end}.sumOf {it.minutes?.toLong() ?: 0L}.toBigDecimal()
        for(m in movements) {
            val effort=production[m.item] ?: continue
            time+=(effort*(number(m.before)-number(m.after))).divide(number(items.getValue(m.item).initial),12,RoundingMode.HALF_UP)
        }
        return time.takeIf {it.signum()>0}?.divide(60.toBigDecimal(),10,RoundingMode.HALF_UP)
    }
}

@Dao
abstract class SalesDao {
    @Query("""SELECT customer FROM CustomerOrder UNION SELECT customer FROM Deal
        UNION SELECT party FROM TradeLink WHERE role=:payment""")
    abstract suspend fun customerIds(payment:String):List<String>

    @Query("""SELECT s.price AS amount,d.day AS day FROM Sold s JOIN Deal d ON d.id=s.deal
        WHERE d.customer=:client AND d.currency='RUB' AND d.day<=:day AND s.variant=:variant
        AND s.unit=:unit AND d.service='' ORDER BY d.day DESC,d.rowid DESC LIMIT 1""")
    abstract suspend fun stockPrice(client:String,variant:String,unit:String,day:String):PersonalPrice?
    @Query("SELECT * FROM CustomerOrder ORDER BY day DESC,rowid DESC") abstract suspend fun orders():List<CustomerOrder>
    @Query("SELECT * FROM Ordered ORDER BY rowid") abstract suspend fun ordered():List<Ordered>
    @Query("SELECT * FROM Deal ORDER BY day DESC,rowid DESC") abstract suspend fun deals():List<Deal>
    @Query("SELECT * FROM Sold ORDER BY rowid") abstract suspend fun lines():List<Sold>
    @Query("SELECT * FROM Handover ORDER BY day DESC,rowid DESC") abstract suspend fun transfers():List<Handover>
    @Query("SELECT * FROM Delivered ORDER BY rowid") abstract suspend fun delivered():List<Delivered>
    @Query("SELECT * FROM Credit") abstract suspend fun credits():List<Credit>
    @Query("SELECT * FROM DueNotice ORDER BY due") abstract suspend fun notices():List<DueNotice>
    @Insert abstract suspend fun record(row:CustomerOrder)
    @Insert abstract suspend fun orderParts(parts:List<Ordered>)
    @Insert abstract suspend fun record(row:Deal)
    @Insert abstract suspend fun sell(parts:List<Sold>)
    @Insert abstract suspend fun record(row:Handover)
    @Insert abstract suspend fun ship(parts:List<Delivered>)
    @Upsert abstract suspend fun credit(part:Credit)
    @Upsert abstract suspend fun remind(row:DueNotice)
    @Query("DELETE FROM Credit WHERE document=:id") abstract suspend fun release(id:String)
    suspend fun state()=ClientData(orders(),ordered(),deals(),lines(),transfers(),delivered(),credits(),notices())
}
suspend fun PilotDb.salesState()=withTransaction {SalesState(tradingState(),salesDao().state(),workshopDao().data())}

// Keep the report picker lightweight even with a large stock and sales journal.
internal suspend fun PilotDb.reportBuyers():Map<String,String> = withTransaction {
    val used=salesDao().customerIds(CLIENT_PAYMENT).toMutableSet()
    for(w in journal().wallets()) if(w.isTradeOpening) {
        val key=w.checkPrincipal()
        if(key.customer) used.add(key.party)
    }
    tradeDao().parties().filter {it.customer || it.id in used}.associate {it.id to it.name}
}

// Only for lookup and warnings. Never rewrite a contact or merge two records.
private fun String.contactNumber():String {
    val digits=filter(Char::isDigit)
    return if(digits.length==11 && digits.startsWith("8") && !trimStart().startsWith("+"))
        "7"+digits.drop(1) else digits
}

internal fun Party.possibleDuplicates(contacts:List<Party>):List<Party> {
    val number=phone.contactNumber()
    return contacts.filter {other->other.id!=id && (
        (name.isNotBlank() && name.trim().equals(other.name.trim(),true)) ||
        (number.length>=5 && number==other.phone.contactNumber()))}
}

fun Party.matches(search:String):Boolean {
    val digits=search.filter(Char::isDigit)
    return listOf(name,organization,channel,city,address,phone,source,note).any {it.contains(search.trim(),true)} ||
        (digits.length>=3 && (phone.filter(Char::isDigit).contains(digits) ||
            (digits.length==11 && search.contactNumber()==phone.contactNumber())))
}

class Sales(private val db:PilotDb) {
    private val dao=db.salesDao()
    suspend fun order(row:CustomerOrder,parts:List<Ordered>)=db.withTransaction {
        val s=db.salesState()
        require(s.clients.any {it.id==row.customer} && parts.isNotEmpty())
        LocalDate.parse(row.day)
        if(row.due.isNotBlank()) require(LocalDate.parse(row.due)>=LocalDate.parse(row.day))
        for(p in parts) {
            require(p.orderId==row.id)
            validate(s,Sold(row.id,p.variant,p.quantity,p.price,p.unit))
        }
        dao.record(row)
        dao.orderParts(parts)
    }
    private fun validate(s:SalesState,p:Sold) {
        val v=s.trade.item(p.variant)
        val type=s.stock.catalog.typeOf(v)
        require(!v.archived && type.role!="Услуга" && p.unit==type.unit)
        require(s.stock.catalog.units.first {it.symbol==type.unit}.read(p.quantity).signum()>0 && p.total()>0)
    }
    suspend fun create(d:Deal,parts:List<Sold>)=db.withTransaction {
        val s=db.salesState()
        require(s.clients.any {it.id==d.customer} && d.currency=="RUB" && d.direct>=0)
        LocalDate.parse(d.day)
        require(d.freight>=0 && d.compensation>=0 && d.compensation<=d.freight && (!d.clientPays || d.compensation==0L))
        require(d.kg.isBlank() || number(d.kg).signum()>0)
        require(parts.isNotEmpty() && parts.all {it.deal==d.id && it.total()>0})
        if(d.service.isNotBlank()) {
            require(parts.single().unit=="услуга" && parts.single().quantity=="1" && d.orderId.isBlank())
        } else parts.forEach {validate(s,it)}
        if(d.orderId.isNotBlank()) {
            val order=s.data.orders.first {it.id==d.orderId && it.customer==d.customer}
            require(order.day<=d.day)
            for(line in parts) {
                val p=s.data.ordered.single {it.orderId==order.id && it.variant==line.variant}
                require(s.outstanding(p)>=number(line.quantity))
            }
        }
        parts.fold(d.compensation) {a,p->Math.addExact(a,p.total())}
        dao.record(d)
        dao.sell(parts)
    }
    suspend fun deliver(row:Handover,used:Map<String,String>,allowRemainder:Boolean=false)=db.withTransaction {
        val s=db.salesState()
        val d=s.data.deals.first {it.id==row.deal}
        require(LocalDate.parse(row.day)>=LocalDate.parse(d.day) && s.result(d).fulfilled==null)
        val service=d.service.isNotBlank()
        val parts=if(service) {
            val line=s.sold(d.id).single()
            listOf(Delivered(row.id,line.variant,"1","услуга"))
        } else {
            require(used.isNotEmpty())
            used.entries.groupBy {s.items.getValue(it.key).variant}.map { (v,entries)->
                val line=s.sold(d.id).single {it.variant==v}
                val quantity=entries.fold(BigDecimal.ZERO) {a,l->a+number(l.value)}
                require(quantity<=s.pending(line))
                Delivered(row.id,v,quantity.label(),line.unit)
            }
        }
        dao.record(row)
        if(used.isNotEmpty()) db.stockDao().issue("delivery/"+row.id,row.place,row.day,if(service) USE else SHIP,
            used,row.id,approveRemainder=allowRemainder)
        dao.ship(parts)
    }
    suspend fun receipt(client:String,input:SettlementInput,parts:Map<String,Long>):String=db.withTransaction {
        val s=db.salesState()
        val who=s.historyClients.first {it.id==client}
        if(!who.customer) require(parts.values.fold(0L,Math::addExact)==input.amount)
        require(input.amount>0 && s.trade.accounts.any {it.id==input.wallet})
        val journal=db.journal()
        val doc=if(input.existing==null) {
            val row=Draft(kind=1,wallet=input.wallet,amount=display(input.amount),day=input.day,business=true,label=CLIENT_PAYMENT,title=who.name)
            check(journal.commit(row,source=CLIENT_PAYMENT))
            row.document
        } else {
            val row=s.cash.getValue(input.existing)
            require(!journal.isTax(input.existing) && row.wallet==input.wallet && row.revision.day==input.day && row.revision.kind==1 && row.revision.business &&
                row.amount==input.amount && journal.links(input.existing).isEmpty() && s.trade.book.settlements.none {it.document==input.existing})
            input.existing
        }
        db.tradeDao().attach(TradeLink(doc,doc,client,CLIENT_PAYMENT))
        assign(doc,parts)
        doc
    }
    suspend fun assign(doc:String,parts:Map<String,Long>)=db.withTransaction {
        val s=db.salesState()
        val owner=s.receipts.getValue(doc).party
        require(parts.values.fold(0L,Math::addExact)<=s.advance(doc))
        for((id,amount) in parts) {
            val deal=s.data.deals.single {it.id==id && it.customer==owner}
            val due=s.result(deal).due
            require(amount in 1..due)
            val previous=s.data.credits.find {it.document==doc && it.deal==id}?.amount ?: 0L
            dao.credit(Credit(doc,id,Math.addExact(previous,amount)))
            if(amount==due) s.data.notices.find {it.deal==id}?.let {dao.remind(it.copy(closed=true))}
        }
    }
    suspend fun payFreight(id:String,p:SettlementInput)=db.withTransaction {
        val s=db.salesState()
        val d=s.data.deals.first {it.id==id}
        val left=d.shipping-s.trade.data.paid(id,OUTBOUND_FREIGHT,s.trade.book)
        require(p.amount in 1..left && s.trade.accounts.any {it.id==p.wallet})
        val j=db.journal()
        val document=if(p.existing==null) {
            val row=Draft(kind=0,wallet=p.wallet,amount=display(p.amount),day=p.day,business=true,
                label=OUTBOUND_FREIGHT,title=d.carrier,note="Доставка по продаже "+id)
            check(j.commit(row,source=OUTBOUND_FREIGHT))
            row.document
        } else {
            val r=s.cash.getValue(p.existing)
            require(r.wallet==p.wallet && r.revision.day==p.day && r.amount== -p.amount &&
                r.revision.business && r.revision.kind==0 && !j.isTax(p.existing) &&
                j.tradeLink(p.existing)==null && j.links(p.existing).isEmpty() &&
                s.trade.book.settlements.none {it.document==p.existing})
            p.existing
        }
        db.tradeDao().attach(TradeLink(document,id,d.customer,OUTBOUND_FREIGHT))
    }
    suspend fun releaseFreight(link:TradeLink)=db.withTransaction {
        require(link.role==OUTBOUND_FREIGHT && db.journal().tradeLink(link.document)==link)
        db.tradeDao().detach(link.document)
    }
    suspend fun setNotice(n:DueNotice)=db.withTransaction {
        val s=db.salesState()
        val d=s.data.deals.first {it.id==n.deal}
        require(n.closed || s.result(d).due>0)
        n.epoch()
        dao.remind(n)
    }
    internal suspend fun correctReceipt(doc:String,version:Int,day:String,amount:Long,parts:Map<String,Long>,reason:String)=db.withTransaction {
        val state=db.salesState()
        require(state.cash.getValue(doc).revision.version==version)
        applyReview(state,state.reviewReceipt(doc,day,amount,parts),reason,emptySet())
    }

    internal suspend fun release(doc:String)=db.withTransaction {
        val state=db.salesState()
        applyReview(state,state.reviewUnlink(doc),"",emptySet())
    }

    internal suspend fun changeReceipt(seen:ReceiptReview,reason:String,resume:Set<String>)=db.withTransaction {
        val state=db.salesState()
        val fresh=runCatching {
            state.reviewReceipt(seen.receipt.revision.document,seen.day,seen.amount,seen.parts,seen.unlink)
        }.getOrNull()
        if(fresh==null || fresh!=seen) throw ReceiptChanged()
        applyReview(state,fresh,reason,resume)
    }

    private suspend fun applyReview(state:SalesState,review:ReceiptReview,reason:String,resume:Set<String>) {
        val doc=review.receipt.revision.document
        val owner=state.receipts.getValue(doc)
        val now=System.currentTimeMillis()
        if(!review.effects.filter {it.canResume(now)}.map {it.deal.id}.containsAll(resume)) throw ReceiptChanged()
        require(review.unlink || reason.isNotBlank())
        dao.release(doc)
        db.tradeDao().detach(doc)
        if(!review.unlink) {
            val row=review.receipt.edit().copy(day=review.day,amount=display(review.amount),note=reason.trim())
            check(db.journal().commit(row,source="Исправление оплаты"))
            db.tradeDao().attach(owner)
            assign(doc,review.parts)
        }
        for(effect in review.effects) if(effect.deal.id in resume)
            dao.remind(requireNotNull(effect.notice).copy(closed=false))
    }
}
