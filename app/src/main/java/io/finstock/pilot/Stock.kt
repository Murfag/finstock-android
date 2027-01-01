package io.finstock.pilot

import androidx.room.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

@Entity
data class Place(@PrimaryKey val id:String,val name:String,val primary:Boolean=false,val archived:Boolean=false)

@Entity(foreignKeys=[ForeignKey(Variant::class,["id"],["variant"]),ForeignKey(Place::class,["id"],["place"])],
    indices=[Index("variant"),Index("place")])
data class StockItem(@PrimaryKey val id:String,val variant:String,val place:String,val batch:String,
                     val initial:String,val cost:Long?,val source:String,val original:String,
                     val measured:String="",val estimated:String="",val method:String="",val parameters:String="",
                     val note:String="")

@Entity(foreignKeys=[ForeignKey(StockItem::class,["id"],["item"]),ForeignKey(Place::class,["id"],["place"])],
    indices=[Index("item"),Index("place"),Index("day"),Index("action","item",unique=true)])
data class StockMove(@PrimaryKey val id:String,val action:String,val item:String,val place:String,val day:String,
                     val reason:String,val before:String,val after:String,val amount:Long?,val reference:String)

// Both the preview and the actual issue subtract rounded residual values.
// Pricing each cut independently would lose the last kopeck on a divided roll.
internal fun residualStockCost(start:BigDecimal,price:Long,remaining:BigDecimal):Long =
    (remaining*price.toBigDecimal()).divide(start,0,RoundingMode.HALF_UP).longValueExact()

internal fun StockItem.costBetween(before:BigDecimal,after:BigDecimal):Long?=cost?.let {price->
    val start=number(initial)
    Math.subtractExact(residualStockCost(start,price,before),residualStockCost(start,price,after))
}

data class OnHand(val item:StockItem,val quantity:BigDecimal,val remainingCost:Long?,val events:List<StockMove>) {
    val partial get()=quantity<number(item.initial)
}
data class Stock(val catalog:Catalog,val places:List<Place>,val items:List<StockItem>,val moves:List<StockMove>) {
    fun on(day:String):List<OnHand> {
        val history=moves.filter { it.day<=day }.groupBy { it.item }
        return items.mapNotNull { item->
            val events=history[item.id] ?: return@mapNotNull null
            val cost=item.cost?.let { opening->events.drop(1).fold(opening) { current,m->Math.subtractExact(current,requireNotNull(m.amount)) } }
            // Keep the original place in StockItem for receipts and revaluation.
            // The selected day's last event owns the unit in this projection.
            val site=events.last().place
            OnHand(if(site==item.place) item else item.copy(place=site),number(events.last().after),cost,events)
        }
    }
    // One physical transfer, two warehouse projections. The projections share
    // an ID and carry exactly the same value. Neither is written to Room.
    internal val bySite:List<StockMove> by lazy {
        if(moves.none {it.reason==RELOCATE}) moves else {
            val original=items.associateBy {it.id}
            buildList {
                for(m in moves) if(m.reason!=RELOCATE) add(m) else {
                    val item=original.getValue(m.item)
                    val value=item.costBetween(number(m.before),BigDecimal.ZERO)
                    add(m.copy(place=m.fromPlace,reason=SITE_OUT,after="0",amount=value))
                    add(m.copy(reason=SITE_IN,before="0",amount=value))
                }
            }
        }
    }
    fun active()=on("9999-12-31").filter { it.quantity.signum()>0 }
    fun label(v:Variant):String {
        // Only deliberately public dimensions. Never include cost, notes, site or internal IDs.
        val type=catalog.typeOf(v)
        val fields=catalog.template(type).fields
        val values=catalog.values[v.id].orEmpty()
        val public=fields.filter { it.key in listOf("material","colour","clarity","shape","width","length","gauge","grade") }
            .mapNotNull { f->values[f.key]?.takeIf { it.isNotBlank() }?.let { it+" "+f.unit } }
        return public.joinToString(" · ").ifBlank { v.name }
    }

    fun quote(v:Variant,rows:List<OnHand>,price:String=v.price):Pair<String,Long?> {
        require(rows.isNotEmpty() && rows.all { it.item.variant==v.id && it.quantity.signum()>0 })
        require(rows.distinctBy { it.item.id }.size==rows.size)
        val t=catalog.typeOf(v)
        val amount=rows.fold(BigDecimal.ZERO) { a,r->a+r.quantity }
        val count=rows.size
        val total=when {
            price.isBlank()->null
            v.priceUnit=="рулон" && t.individual && v.priceUnit!=t.unit ->
                (count.toBigDecimal()*number(price,6)).movePointRight(2).setScale(0,RoundingMode.HALF_UP).longValueExact()
            else->catalog.priceUnits(v)?.total(amount,price)
        }
        val text=buildString {
            append(label(v))
            if(price.isNotBlank()) append(" · "+price+" ₽/"+v.priceUnit)
            if(t.individual) append("\n"+rows.joinToString(", ") { it.quantity.label()+" "+t.unit })
            append("\nВсего "+(if(t.individual) "$count экз. · " else "")+amount.label()+" "+t.unit)
            if(total!=null) append(" · "+display(total)+" ₽")
        }
        return text to total
    }
}

data class Intake(val value:String,val cost:Long?=null,val measurement:LengthResult?=null,
                  val parameters:String="",val note:String="")
const val START_STOCK="Начальный остаток"
const val RECEIPT="Приход"
const val SHIP="Отгрузка"
const val USE="На производство"
internal const val RELOCATE="Перемещение"
internal const val SITE_OUT="Отправлено на другой склад"
internal const val SITE_IN="Принято с другого склада"
internal val StockMove.fromPlace get()=reference.removePrefix("from/")
internal val StockMove.internalLeg get()=reason==SITE_OUT || reason==SITE_IN

data class Relocation(val token:String,val source:Place,val destination:Place,val day:String,val units:List<OnHand>)
class RelocationChanged:IllegalStateException("Склад или выбранные остатки изменились. Выберите экземпляры заново.")

// Completion and Handover IDs are local to their own tables. Both can debit
// material using USE, so a reference alone cannot identify the source.
internal val StockMove.standaloneIssue:Boolean
    get()=(reason==SHIP || reason==USE) && action.isNotBlank() && '/' !in action

internal fun StockMove.sameIssueAs(other:StockMove):Boolean =
    standaloneIssue && other.standaloneIssue && action==other.action &&
        day==other.day && place==other.place && reason==other.reason && reference==other.reference

internal class ReversalConflict:IllegalStateException("Выбытие изменилось или уже есть последующее движение. Откройте историю заново.")

internal val StockMove.stageDebit:Boolean
    get()=reason==USE && action=="use/"+reference+"/"+place
internal val StockMove.handoverDebit:Boolean
    get()=(reason==SHIP || reason==USE) && action=="delivery/"+reference
internal val StockMove.reasonLabel:String
    get()=if(reason==USE && handoverDebit) "На услугу" else reason

data class StockDocument(val movement:String,val bill:String?,val production:String?,val sale:String?) {
    val caption get()=when {
        bill!=null -> "Открыть закупку"
        production!=null -> "Открыть производство"
        sale!=null -> "Открыть сделку"
        else -> ""
    }
}

@Dao
abstract class StockDao {
    @Query("""SELECT m.id AS movement,p.id AS bill,c.batch AS production,h.deal AS sale
        FROM StockMove m
        LEFT JOIN Purchase p ON m.reference=p.id AND p.version=1 AND m.reason='Приход'
            AND substr(m.action,1,length(p.id)+1)=p.id || '/'
        LEFT JOIN Completion c ON m.reference=c.id AND (
            (m.reason='Выпуск' AND substr(m.action,1,5)='make/') OR
            (m.reason='На производство' AND substr(m.action,1,4)='use/'))
        LEFT JOIN Handover h ON m.reference=h.id AND m.action='delivery/' || h.id
        WHERE m.item=:item AND (p.id IS NOT NULL OR c.id IS NOT NULL OR h.id IS NOT NULL)
        ORDER BY m.day,m.rowid""")
    abstract suspend fun documents(item:String):List<StockDocument>
    // A single consistent read includes depleted items. The latest event
    // uses the same ordering as last(item), including same-day issues.
    @Query("""
        SELECT m.`action` AS receiptAction, i.id AS itemId, p.name AS site,
               i.initial AS initial, i.measured AS metres, i.cost AS cost,
               v.type AS kind, p.id AS siteId,
               EXISTS(SELECT 1 FROM StockMove f WHERE f.item=m.item AND f.day>:through) AS later,
               (SELECT e.`after` FROM StockMove e WHERE e.item=m.item AND e.day<=:through
                ORDER BY e.day DESC,e.rowid DESC LIMIT 1) AS remaining
        FROM StockMove m
        JOIN StockItem i ON m.item=i.id
        JOIN Place p ON p.id=(SELECT e.place FROM StockMove e WHERE e.item=m.item AND e.day<=:through
                ORDER BY e.day DESC,e.rowid DESC LIMIT 1)
        JOIN Variant v ON i.variant=v.id
        WHERE m.day<=:through AND (m.action=:base OR substr(m.action,1,length(:base)+1)=:base || '@')
        ORDER BY m.rowid
    """)
    abstract suspend fun notebookItems(base:String,through:String):List<NotebookItem>

    @Query("SELECT * FROM Place ORDER BY `primary` DESC,name") abstract suspend fun places():List<Place>
    @Query("SELECT * FROM StockItem ORDER BY rowid") abstract suspend fun items():List<StockItem>
    @Query("SELECT * FROM StockMove ORDER BY day,rowid") abstract suspend fun moves():List<StockMove>
    @Query("SELECT * FROM StockMove WHERE item=:item ORDER BY day DESC,rowid DESC LIMIT 1")
    protected abstract suspend fun last(item:String):StockMove?
    @Query("SELECT * FROM StockMove WHERE action=:action ORDER BY rowid")
    abstract suspend fun actionRows(action:String):List<StockMove>
    @Query("SELECT * FROM Variant WHERE id=:id") protected abstract suspend fun variant(id:String):Variant
    @Query("SELECT * FROM ItemType WHERE id=:type AND version=:version") protected abstract suspend fun type(type:String,version:Int):ItemType
    @Query("SELECT * FROM Measure WHERE symbol=:unit") protected abstract suspend fun measure(unit:String):Measure
    @Query("SELECT * FROM StockItem WHERE id=:id") protected abstract suspend fun item(id:String):StockItem
    @Query("UPDATE Place SET `primary`=0") protected abstract suspend fun clearPrimary()
    @Upsert protected abstract suspend fun storePlace(row:Place)
    @Insert protected abstract suspend fun addItem(row:StockItem)
    @Insert protected abstract suspend fun addMove(row:StockMove)

    @Transaction
    open suspend fun snapshot(catalog:Catalog)=Stock(catalog,places(),items(),moves())

    @Transaction
    open suspend fun savePlace(row:Place) {
        val places=places()
        require(row.name.isNotBlank() && places.none { it.id!=row.id && it.name.equals(row.name.trim(),true) })
        if(row.archived) {
            val today=LocalDate.now().toString()
            val history=moves()
            require(history.filter {it.day<=today}.associateBy {it.item}.values.none {
                it.place==row.id && number(it.after).signum()>0
            } && history.none {it.day>today && it.place==row.id && number(it.after).signum()>0})
            require(places.any { it.id!=row.id && !it.archived })
        }
        val primary=!row.archived && (row.primary || places.none { it.id!=row.id && it.primary })
        if(primary) clearPrimary()
        storePlace(row.copy(name=row.name.trim(),primary=primary))
        if(places().none { it.primary }) storePlace(places().first { !it.archived }.copy(primary=true))
    }

    @Transaction
    open suspend fun receive(action:String,variantId:String,place:String,day:String,batch:String,reason:String,
                             lines:List<Intake>,reference:String=""):List<String> {
        require(reason in listOf(START_STOCK,RECEIPT,"Выпуск") && action.isNotBlank() && lines.isNotEmpty())
        require(LocalDate.parse(day).toString()==day && day.length==10)
        require(places().any { it.id==place && !it.archived })
        val v=variant(variantId)
        val t=type(v.type,v.version)
        require(t.role!="Услуга" && !v.archived)
        val unit=measure(t.unit)
        val previous=actionRows(action)
        if(previous.isNotEmpty()) {
            check(lines.size==previous.size && previous.zip(lines).all { (m,line)->
                val old=item(m.item)
                m.day==day && m.reason==reason && m.reference==reference && old.variant==variantId &&
                    old.place==place && old.batch==batch && old.original==line.value && old.cost==line.cost &&
                    old.parameters==line.parameters && old.note==line.note && old.method==line.measurement?.method.orEmpty() &&
                    old.measured==line.measurement?.measured?.label().orEmpty() &&
                    old.estimated==line.measurement?.estimate?.label().orEmpty()
            })
            return previous.map { it.item }
        }
        return lines.map { line->
            val quantity=unit.read(line.value)
            require(quantity.signum()>0 && (line.cost==null || line.cost>=0))
            val length=line.measurement
            if(length!=null) {
                require(t.lengthTool && t.unit=="кг" && length.net.compareTo(quantity)==0)
                if(length.difference?.signum()?.let { it!=0 }==true) require(line.note.isNotBlank())
            }
            val row=StockItem(uid(),v.id,place,batch,quantity.label(),line.cost,reason,line.value,
                length?.measured?.label().orEmpty(),length?.estimate?.label().orEmpty(),length?.method.orEmpty(),line.parameters,line.note)
            addItem(row)
            addMove(StockMove(uid(),action,row.id,place,day,reason,"0",row.initial,line.cost,reference))
            row.id
        }
    }

    @Update protected abstract suspend fun updateItem(row:StockItem)
    @Update protected abstract suspend fun updateMove(row:StockMove)
    @Query("SELECT * FROM StockMove WHERE item=:item ORDER BY day,rowid")
    protected abstract suspend fun events(item:String):List<StockMove>

    @Transaction
    open suspend fun relocate(request:Relocation) {
        val (token,from,to,day,units)=request
        require(day.length==10 && LocalDate.parse(day).toString()==day)
        require(from.id!=to.id && !from.archived && !to.archived && units.isNotEmpty())
        require(units.distinctBy {it.item.id}.size==units.size)
        require(token.isNotBlank() && '/' !in token)
        val action="move/"+token
        val sites=places()
        if(from !in sites || to !in sites || actionRows(action).isNotEmpty()) throw RelocationChanged()
        for(unit in units) {
            val original=item(unit.item.id)
            val last=last(original.id) ?: throw RelocationChanged()
            val amount=number(last.after)
            if(last!=unit.events.lastOrNull() || last.place!=from.id || last.day>day ||
                amount.signum()<=0 || amount.compareTo(unit.quantity)!=0 ||
                original.copy(place=from.id)!=unit.item ||
                original.costBetween(amount,BigDecimal.ZERO)!=unit.remainingCost) throw RelocationChanged()
            addMove(StockMove(uid(),action,original.id,to.id,day,RELOCATE,last.after,last.after,
                original.cost?.let {0L},"from/"+from.id))
        }
    }

    @Transaction
    open suspend fun correctReceiptDate(move:StockMove,day:String) {
        val history=events(move.item)
        require(move.reason==RECEIPT && history.first()==move)
        require(LocalDate.parse(day).toString()==day && day.length==10)
        require(history.drop(1).all {it.day>=day}) {"Приёмка не может быть позже выбытия"}
        updateMove(move.copy(day=day))
    }

    @Transaction
    open suspend fun revalue(id:String,cost:Long?) {
        val row=item(id)
        val quantity=number(row.initial)
        updateItem(row.copy(cost=cost))
        events(id).forEachIndexed { index,move->
            val value=if(index==0) cost else cost?.let { price->
                residualStockCost(quantity,price,number(move.before))-residualStockCost(quantity,price,number(move.after))
            }
            updateMove(move.copy(amount=value))
        }
    }

    @Transaction
    open suspend fun supplyCost(id:String,value:Long,reason:String) {
        val row=item(id)
        require(row.source==START_STOCK && row.cost==null && value>0 && reason.isNotBlank())
        val audit=LocalDate.now().toString()+" · начальная стоимость уточнена до "+display(value)+" ₽ · "+reason.trim()
        updateItem(row.copy(note=listOf(row.note,audit).filter {it.isNotBlank()}.joinToString("\n")))
        revalue(id,value)
    }

    // Standalone issues only. The caller must reverse the full originating document.
    @Transaction
    open suspend fun reverseIssue(action:String,expectedCount:Int,reviewed:List<StockMove>?=null) {
        val lines=actionRows(action)
        val reversal="reverse/"+action
        if(lines.isEmpty() || lines.size!=expectedCount || (reviewed!=null && lines!=reviewed) ||
            places().none {it.id==lines.first().place && !it.archived} ||
            lines.any {!it.sameIssueAs(lines.first()) || last(it.item)?.id!=it.id} ||
            actionRows(reversal).isNotEmpty()) throw ReversalConflict()
        for(line in lines) {
            addMove(StockMove(uid(),reversal,line.item,line.place,line.day,"Отмена выбытия",
                line.after,line.before,line.amount?.let { -it },action))
        }
    }

    // Independent stock form only. Keep the check of every selected movement
    // inside the very same transaction as the write, including on resume.
    @Transaction
    open suspend fun issueReviewed(draft:IssueDraft,approveRemainder:Boolean) {
        val day=parseDate(draft.day)
        if(actionRows(draft.action).isNotEmpty() ||
            places().none {it.id==draft.place && !it.archived}) throw StaleIssue()
        for(line in draft.lines) {
            val row=last(line.item)
            if(!line.matches(row) || row?.place!=draft.place || item(line.item).variant!=draft.variant)
                throw StaleIssue()
        }
        issue(draft.action,draft.place,day,draft.reason,draft.lines.associate {it.item to it.amount},
            draft.reference,approveRemainder)
    }

    @Transaction
    open suspend fun issue(action:String,place:String,day:String,reason:String,quantities:Map<String,String>,
                           reference:String="",approveRemainder:Boolean=false) {
        require(action.isNotBlank() && reason in listOf(SHIP,USE) && quantities.isNotEmpty())
        require(LocalDate.parse(day).toString()==day && day.length==10)
        val previous=actionRows(action)
        if(previous.isNotEmpty()) {
            if('/' !in action && actionRows("reverse/"+action).isNotEmpty()) throw ReversalConflict()
            check(previous.size==quantities.size && previous.all { m-> m.place==place && m.day==day &&
                m.reason==reason && m.reference==reference && (number(m.before)-number(m.after)).compareTo(number(quantities.getValue(m.item)))==0 })
            return
        }
        for((id,input) in quantities) {
            val row=item(id)
            val last=requireNotNull(last(id))
            require(last.day<=day && last.place==place)
            val v=variant(row.variant)
            val t=type(v.type,v.version)
            val amount=measure(t.unit).read(input)
            val available=number(last.after)
            require(amount.signum()>0 && amount<=available)
            if(reason==SHIP && !t.partialSale) {
                require(amount.compareTo(available)==0)
                require(approveRemainder || available.compareTo(number(row.initial))==0)
            }
            if(reason==USE && !t.partialUse) require(amount.compareTo(available)==0)
            val rest=available-amount
            val cost=row.costBetween(available,rest)
            addMove(StockMove(uid(),action,id,place,day,reason,last.after,rest.label(),cost,reference))
        }
    }
}

suspend fun PilotDb.completeOpeningCost(id:String,total:Long,reason:String)=withTransaction {
    stockDao().supplyCost(id,total,reason)
    Workshop(this@completeOpeningCost).reprice()
}

// One original intake or one explicitly numbered multi-site notebook line.
// Never infer a group from equal names, dates or weights.
// Keep the reviewed movements so a concurrent issue or correction invalidates it.
internal data class OpeningGroup(val rows:List<OnHand>,val rollSites:List<String> = emptyList()) {
    val initial=rows.fold(BigDecimal.ZERO) {a,row->a+number(row.item.initial)}
    fun portions(total:Long):List<Long> {
        require(total>0)
        val line=PurchasePart(rows.first().item.variant,rows.map {it.item.initial},total)
        return splitPurchase(listOf(line),0L).single().price.also {values->
            require(values.all {it>0} && values.fold(0L,Math::addExact)==total)
        }
    }
}

internal fun Stock.openingGroup(id:String):OpeningGroup? {
    val item=items.firstOrNull {it.id==id} ?: return null
    if(item.source!=START_STOCK || item.cost!=null) return null
    val first=moves.firstOrNull {it.item==id} ?: return null
    if(first.reason!=START_STOCK) return null
    val number=first.notebookPosition()
    val events=if(number==null) moves.filter {it.action==first.action} else {
        val base=first.action.substringBefore("@")
        val receipts=moves.filter {it.action==base || it.action.startsWith(base+"@")}
        orderedReceipts(base,receipts,number.first)
    }
    if(events.size<2 || events.any {it.reason!=START_STOCK || it.day!=first.day || number==null && it.place!=first.place}) return null
    val byId=on("9999-12-31").associateBy {it.item.id}
    val originals=items.associateBy {it.id}
    val group=events.map {event->
        val row=byId[event.item] ?: return null
        val part=originals.getValue(event.item)
        if(part.variant!=item.variant || part.source!=START_STOCK || part.place!=event.place ||
            part.batch!=item.batch || part.cost!=null || row.events.first()!=event) return null
        row
    }
    val sites=if(number==null) emptyList() else {
        val names=places.associate {it.id to it.name}
        events.map {names.getValue(it.place)}
    }
    return OpeningGroup(group,sites)
}

internal suspend fun PilotDb.completeOpeningGroup(review:OpeningGroup,total:Long,reason:String)=withTransaction {
    require(reason.isNotBlank())
    val stock=stockDao()
    val id=review.rows.first().item.id
    val current=stock.snapshot(catalogDao().catalog()).openingGroup(id)
    if(current==null || current!=review) throw IllegalStateException("Партия изменилась")
    val costs=current.portions(total)
    val origin="За партию "+display(total)+" ₽ · по исходному количеству · "+reason.trim()
    for((i,row) in current.rows.withIndex()) stock.supplyCost(row.item.id,costs[i],origin)
    Workshop(this@completeOpeningGroup).reprice()
}
