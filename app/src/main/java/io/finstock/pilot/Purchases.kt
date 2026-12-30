package io.finstock.pilot

import androidx.room.*
import java.time.LocalDate

@Entity
data class Party(@PrimaryKey val id:String,val name:String,val phone:String="",val city:String="",val address:String="",
                 val note:String="",val channel:String="",val supplier:Boolean=true,val customer:Boolean=false,
                 @ColumnInfo(defaultValue="''") val organization:String="",@ColumnInfo(defaultValue="''") val source:String="")

@Entity(primaryKeys=["id","version"],foreignKeys=[
    ForeignKey(Party::class,["id"],["supplier"]),ForeignKey(Party::class,["id"],["carrier"]),
    ForeignKey(Place::class,["id"],["place"])],indices=[Index("supplier"),Index("carrier"),Index("place"),Index("day")])
data class Purchase(val id:String,val version:Int,val supplier:String,val carrier:String?,val place:String,
                    val day:String,val freight:Long,val note:String="",val reason:String="",val orderRef:String="")

@Entity(primaryKeys=["bill","version","position"],foreignKeys=[
    ForeignKey(Purchase::class,["id","version"],["bill","version"]),ForeignKey(Variant::class,["id"],["variant"])],
    indices=[Index("variant")])
data class PurchaseLine(val bill:String,val version:Int,val position:Int,val variant:String,val quantities:String,
                        val total:Long,val kg:String,val batch:String,val shipping:Long?) {
    fun part()=PurchasePart(variant,quantities.split(';'),total,kg,batch)
}

@Entity(foreignKeys=[ForeignKey(Document::class,["id"],["document"]),ForeignKey(Party::class,["id"],["party"])],
    indices=[Index("bill"),Index("party")])
data class TradeLink(@PrimaryKey val document:String,val bill:String,val party:String,val role:String,val settledRub:Long?=null)

data class Invoice(val header:Purchase,val lines:List<PurchaseLine>) {
    fun amount(role:String)=if(role=="Товар") lines.fold(0L) { total,row->Math.addExact(total,row.total) } else header.freight
}

data class Trading(val directory:List<Party>,val purchases:List<Purchase>,val lines:List<PurchaseLine>,val links:List<TradeLink>,val shares:List<SupplierShare>) {
    val latest=purchases.distinctBy { it.id }
    private val details by lazy {lines.groupBy {it.bill to it.version}}
    fun invoice(bill:Purchase)=Invoice(bill,details[bill.id to bill.version].orEmpty())
    fun paid(id:String,role:String,book:Ledger):Long {
        val selected=links.filter { it.bill==id && it.role==role }.associateBy {it.document}
        return book.live.filter { it.revision.document in selected }.fold(assigned(id,role)) { a,r ->
            Math.addExact(a,selected.getValue(r.revision.document).creditRub(r))
        }
    }
}

@Dao
abstract class TradeDao {
    @Query("SELECT * FROM Party ORDER BY name") abstract suspend fun parties():List<Party>
    @Query("SELECT * FROM Purchase ORDER BY version DESC,rowid DESC") abstract suspend fun purchases():List<Purchase>
    @Query("SELECT * FROM PurchaseLine ORDER BY position") abstract suspend fun lines():List<PurchaseLine>
    @Query("SELECT * FROM TradeLink") abstract suspend fun links():List<TradeLink>
    @Query("SELECT * FROM SupplierShare ORDER BY rowid") abstract suspend fun shares():List<SupplierShare>
    @Query("DELETE FROM SupplierShare WHERE document=:id") abstract suspend fun clearShares(id:String)
    @Insert abstract suspend fun allocate(rows:List<SupplierShare>)
    @Transaction open suspend fun trading()=Trading(parties(),purchases(),lines(),links(),shares())
    @Upsert protected abstract suspend fun save(row:Party)
    @Transaction open suspend fun saveParty(row:Party) {
        require(row.name.isNotBlank() && (row.supplier || row.customer))
        save(row.copy(name=row.name.trim()))
    }
    @Insert abstract suspend fun record(row:Purchase)
    @Insert abstract suspend fun detail(row:PurchaseLine)
    @Insert abstract suspend fun attach(row:TradeLink)
    @Query("DELETE FROM TradeLink WHERE document=:id") abstract suspend fun detach(id:String)
}

data class SettlementInput(val role:String,val day:String,val amount:Long,val wallet:String,val existing:String?=null,val foreign:Long?=null)
class Purchases(private val db:PilotDb) {
    private val dao=db.tradeDao()
    private val stock=db.stockDao()

    suspend fun receive(header:Purchase,parts:List<PurchasePart>,payments:List<SettlementInput> = emptyList())=db.withTransaction {
        check(header.version==1 && parts.isNotEmpty())
        require(header.freight==0L || header.carrier!=null)
        val catalog=db.catalogDao().catalog()
        val normalized=parts.map { line->
            val v=catalog.variants.first { it.id==line.variant }
            val unit=catalog.units.first { it.symbol==catalog.typeOf(v).unit }
            val amount=line.quantities.fold(java.math.BigDecimal.ZERO) { total,q->total+unit.read(q) }
            val kg=if(unit.dimension=="Масса") (amount*number(unit.factor,12)).label() else line.weightKg
            if(kg.isNotBlank()) require(number(kg).signum()>0)
            line.copy(weightKg=kg)
        }
        val fees=splitPurchase(normalized,header.freight)
        dao.record(header)
        normalized.forEachIndexed { index,part->
            val fee=fees[index]
            val row=PurchaseLine(header.id,1,index,part.variant,part.quantities.joinToString(";"),
                part.total,part.weightKg,part.batch,fee.freight)
            dao.detail(row)
            val units=part.quantities.mapIndexed { i,text->Intake(text,fee.total(i)) }
            stock.receive(header.id+"/"+index,part.variant,header.place,header.day,part.batch,RECEIPT,units,header.id)
        }
        payments.forEach { pay(header.id,it) }
    }

    suspend fun pay(bill:String,input:SettlementInput)=db.withTransaction {
        val data=dao.trading()
        val invoice=data.invoice(data.latest.first { it.id==bill })
        val party=when(input.role) {
            "Товар"->invoice.header.supplier
            "Доставка"->requireNotNull(invoice.header.carrier)
            else->error("Вид платежа")
        }
        val journal=db.journal()
        val book=journal.ledger()
        val account=book.wallets.first { it.id==input.wallet && !it.archived }
        val debit=input.debit(account)
        require(input.amount>0 && input.amount<=invoice.amount(input.role)-data.paid(bill,input.role,book))
        LocalDate.parse(input.day)
        val document=if(input.existing==null) {
            val row=Draft(kind=0,wallet=account.id,amount=display(debit),day=input.day,business=true,
                label=if(input.role=="Товар") "Закупка" else "Доставка",note="Закупка "+bill,title=data.directory.first { it.id==party }.name)
            check(journal.commit(row,source="Закупка"))
            row.document
        } else {
            val row=book.live.first { it.revision.document==input.existing }
            require(!journal.isTax(input.existing) && row.wallet==input.wallet && row.revision.day==input.day && row.revision.kind==0 &&
                row.revision.business && -row.amount==debit && journal.links(input.existing).isEmpty())
            require(book.settlements.none { it.document==input.existing })
            row.revision.document
        }
        dao.attach(TradeLink(document,bill,party,input.role,input.settledRub()))
    }

    suspend fun revise(bill:String,expectedVersion:Int,prices:List<Long>,weights:List<String>,freight:Long,
                       carrier:String?,reason:String,receivedOn:String?=null)=db.withTransaction {
        val data=dao.trading()
        val old=data.invoice(data.latest.first { it.id==bill })
        check(expectedVersion==old.header.version && prices.size==old.lines.size && weights.size==prices.size)
        require(reason.isNotBlank() && (freight==0L || carrier!=null))
        if(carrier!=old.header.carrier) require(data.links.none {it.bill==bill && it.role=="Доставка"} && data.assigned(bill,"Доставка")==0L)
        val day=receivedOn ?: old.header.day
        require(LocalDate.parse(day).toString()==day && day.length==10)
        val next=old.header.copy(day=day,version=expectedVersion+1,freight=freight,carrier=carrier,reason=reason)
        val book=db.journal().ledger()
        require(prices.fold(0L,Math::addExact)>=data.paid(bill,"Товар",book) && freight>=data.paid(bill,"Доставка",book))
        val catalog=db.catalogDao().catalog()
        val byId=catalog.variants.associateBy {it.id}
        val lines=old.lines.mapIndexed { i,line->
            val type=catalog.typeOf(byId.getValue(line.variant))
            val unit=catalog.units.first {it.symbol==type.unit}
            val supplied=weights[i].trim()
            val weight=if(unit.dimension=="Масса") {
                val expected=line.part().quantities.fold(java.math.BigDecimal.ZERO) {sum,q->sum+unit.read(q)}*number(unit.factor,12)
                require(supplied.isEmpty() || number(supplied).compareTo(expected)==0)
                expected.label()
            } else supplied.ifBlank {line.kg}
            if(weight.isNotBlank()) require(number(weight).signum()>0)
            line.copy(version=next.version,total=prices[i],kg=weight)
        }
        val fees=splitPurchase(lines.map {it.part()},freight)
        dao.record(next)
        lines.forEachIndexed { i,line->
            dao.detail(line.copy(shipping=fees[i].freight))
            val moves=stock.actionRows(bill+"/"+i)
            check(moves.size==line.part().quantities.size)
            moves.forEachIndexed { j,move->
                check(move.reference==bill && move.day==old.header.day && move.reason==RECEIPT)
                if(day!=move.day) stock.correctReceiptDate(move,day)
                stock.revalue(move.item,fees[i].total(j))
            }
        }
        Workshop(db).reprice()
    }
}
