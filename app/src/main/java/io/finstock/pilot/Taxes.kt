package io.finstock.pilot

import androidx.room.*
import java.time.LocalDate

val regimes=listOf("УСН · доходы минус расходы","Патент","Взносы ИП","Проценты по вкладам","Своё обязательство")
@Entity(primaryKeys=["id","version"],indices=[Index("due"),Index("end")])
data class TaxBill(val id:String,val version:Int,val business:Boolean,val regime:String,val name:String,
    val start:String,val end:String,val due:String,val direction:String,val amount:Long,
    val adjustment:Long?=null,val reason:String="",val source:String="",val changed:String=LocalDate.now().toString(),
    val rule:String="Ручной ввод",val confirmed:Boolean=false) {
    val total get()=adjustment ?: amount
}
@Entity(primaryKeys=["bill","version","document"],indices=[Index("document")])
data class TaxBasis(val bill:String,val version:Int,val document:String,val revision:Int,val amount:Long,
    val included:Boolean,val reason:String)
@Entity(primaryKeys=["document","bill"],indices=[Index("bill")])
data class TaxPayment(val document:String,val bill:String,val amount:Long)

@Entity(primaryKeys=["document","version","bill"])
data class TaxAllocationChange(val document:String,val version:Int,val bill:String,val billVersion:Int,
    val priorAmount:Long,val nextAmount:Long,val changed:String,val reason:String)

internal fun TaxBasis.revise(nextVersion:Int,nextRevision:Int,full:Long,keepShare:Boolean):TaxBasis {
    require(full>0 && nextRevision>revision && (!keepShare || amount in 1 until full))
    return copy(version=nextVersion,revision=nextRevision,amount=if(keepShare) amount else full,
        reason="",included=false)
}

internal fun TaxBill.previewChange(original:Long,overrideText:String,paid:Long):String {
    val next=if(overrideText.isBlank()) original else moneyOrZero(overrideText)
    require(next>=0 && total>=0 && paid>=0)
    return "Начисление · было "+rubles(total)+" · станет "+rubles(next)+
        " · изменение "+rubles(next-total)+"\nУже уплачено "+rubles(paid)+" · "+taxBalanceLabel(next-paid)
}

data class Taxes(val history:List<TaxBill>,val basis:List<TaxBasis>,val payments:List<TaxPayment>,val book:Ledger,
                 val scopes:List<TaxScope> = emptyList(),val bindings:List<TaxBinding> = emptyList(),
                 val allocationChanges:List<TaxAllocationChange> = emptyList()) {
    val currentScopes=scopes.distinctBy {it.id}
    private val byVersion=scopes.associateBy {it.id to it.version}
    private val bound=bindings.associateBy {it.bill to it.version}
    fun scope(h:TaxBill)=bound[h.id to h.version]?.let {byVersion.getValue(it.scope to it.revision)}
    fun changedScope(h:TaxBill)=scope(h)?.let {x->currentScopes.firstOrNull {it.id==x.id}!=x} ?: false

    val latest=history.distinctBy {it.id}.sortedBy {it.due}
    val cash=book.live.associateBy {it.revision.document}
    private val byBill by lazy {basis.groupBy {it.bill to it.version}}
    private val paidByBill by lazy {payments.groupBy {it.bill}}
    fun sources(h:TaxBill)=byBill[h.id to h.version].orEmpty()
    fun stale(h:TaxBill)=changedScope(h) || sources(h).any {cash[it.document]?.revision?.version!=it.revision}
    fun paid(id:String)=paidByBill[id].orEmpty().fold(0L) {a,p->Math.addExact(a,p.amount)}
    fun due(h:TaxBill)=h.total-paid(h.id)
}

@Dao
abstract class TaxDao {
    @Query("SELECT * FROM TaxBill ORDER BY version DESC,rowid DESC") abstract suspend fun bills():List<TaxBill>
    @Query("SELECT * FROM TaxBasis") abstract suspend fun basis():List<TaxBasis>
    @Query("SELECT * FROM TaxPayment") abstract suspend fun payments():List<TaxPayment>
    @Query("SELECT * FROM TaxScope ORDER BY version DESC,rowid DESC") abstract suspend fun scopes():List<TaxScope>
    @Query("SELECT * FROM TaxBinding") abstract suspend fun bindings():List<TaxBinding>
    // Read the exact journal revision that justified the decision. Later edits
    // and cancellations must never change either side of a historical comparison.
    @Query("""SELECT b.*, r.day, r.label, r.title, r.kind, r.business, m.wallet,
              m.amount AS posting FROM TaxBasis b
              JOIN Revision r ON r.document=b.document AND r.version=b.revision
              JOIN Movement m ON m.action=r.action AND m.leg=0
              WHERE b.bill=:bill AND b.version IN (:versions) AND r.voided=0
              ORDER BY r.day DESC,b.document""")
    abstract suspend fun recordedEvidence(bill:String,versions:List<Int>):List<RecordedEvidence>
    @Insert abstract suspend fun addScope(row:TaxScope)
    @Insert abstract suspend fun assign(t:TaxBinding)
    @Insert abstract suspend fun add(h:TaxBill)
    @Insert abstract suspend fun evidence(rows:List<TaxBasis>)
    @Query("""SELECT document FROM TradeLink
              UNION SELECT parent FROM Dependency
              UNION SELECT child FROM Dependency""")
    abstract suspend fun linkedExpenses():List<String>
    @Query("SELECT * FROM TaxAllocationChange ORDER BY document,version,bill")
    abstract suspend fun allocationChanges():List<TaxAllocationChange>
    @Insert abstract suspend fun recordAllocation(rows:List<TaxAllocationChange>)
    @Query("DELETE FROM TaxPayment WHERE document=:document")
    abstract suspend fun clearAllocation(document:String):Int
    @Insert abstract suspend fun bind(rows:List<TaxPayment>)
}
suspend fun PilotDb.taxes()=withTransaction {taxesFor(journal().ledger())}
internal suspend fun PilotDb.taxesFor(book:Ledger)=taxDao().run {
    Taxes(bills(),basis(),payments(),book,scopes(),bindings(),allocationChanges())
}
internal fun validateTaxBill(row:TaxBill,previous:TaxBill?,rules:RuleBook=approvedRules) {
    require(row.version==(previous?.version ?: 0)+1 && row.name.isNotBlank() && row.regime in regimes)
    require((row.rule==MANUAL_RULE || rules.byId(row.rule)!=null) && row.amount>=0 && row.total>=0)
    require(row.regime==regimes.last() || row.business==(row.regime!=regimes[3]))
    require(row.source.isNotBlank() && (previous==null || previous.business==row.business))
    if(row.adjustment!=null || previous!=null) require(row.reason.isNotBlank())
    require(LocalDate.parse(row.start)<=LocalDate.parse(row.end))
    LocalDate.parse(row.due)
    LocalDate.parse(row.changed)
}

internal fun validateTaxBasis(row:TaxBill,item:TaxBasis,tx:Posted,book:Ledger) {
    require(!tx.revision.voided && tx.revision.document==item.document)
    require(item.bill==row.id && row.version==item.version && item.reason.isNotBlank())
    require(tx.revision.version==item.revision && tx.revision.kind!=2 && tx.revision.day in row.start..row.end)
    require(item.amount in 0..kotlin.math.abs(tx.amount) && (!item.included || item.amount>0))
    require(book.wallets.any {it.id==tx.wallet && it.currency=="RUB"})
}

class TaxBook internal constructor(private val db:PilotDb,private val rules:RuleBook,private val date:()->LocalDate) {
    constructor(db:PilotDb):this(db,approvedRules,{LocalDate.now()})

    suspend fun saveScope(scope:TaxScope)=db.withTransaction {
        val scopes=db.taxDao().scopes()
        scope.checkVersion(scopes.firstOrNull {it.id==scope.id})
        scope.checkOverlap(scopes.distinctBy {it.id})
        db.taxDao().addScope(scope)
    }

    suspend fun record(row:TaxBill,items:List<TaxBasis>,scope:TaxScope?=null)=
        recordReviewed(row,items,scope,null)

    internal suspend fun recordReviewed(row:TaxBill,items:List<TaxBasis>,scope:TaxScope?,
                                        accepted:AdjustmentReview?,
                                        revision:TaxRevisionReview?=null)=db.withTransaction {
        val state=db.taxes()
        val previous=state.latest.find {it.id==row.id}
        if(revision!=null && state.revisionReview(row,items)!=revision) throw AdjustmentChanged()
        validateTaxBill(row,previous,rules)
        if(state.retainedAdjustment(row,items,scope)!=accepted) throw AdjustmentChanged()
        for(item in items) {
            validateTaxBasis(row,item,state.cash.getValue(item.document),state.book)
        }
        if(row.rule!=MANUAL_RULE) {
            require(scope!=null && items.isNotEmpty())
            val totals=state.preview(row,items)
            val today=date()
            require(row.changed==today.toString()) {"Дата расчёта изменилась. Проверьте версию правила заново."}
            val (rule,trace)=requireNotNull(rules.available(scope,row,totals,today))
            require(row.rule==rule.version && row.amount==trace.total)
            rule.verifyStored(scope,row,items.map {it to state.cash.getValue(it.document)})
        }
        if(scope!=null) {
            require(scope in state.currentScopes && scope.covers(row))
            db.taxDao().assign(TaxBinding(row.id,row.version,scope.id,scope.version))
        }
        db.taxDao().add(row)
        db.taxDao().evidence(items)
    }

    suspend fun pay(p:SettlementInput,parts:Map<String,Long>)=savePayment(p,parts.toMap(),null,false)

    internal suspend fun payReviewed(review:TaxPaymentReview,separate:Boolean)=
        savePayment(review.input,review.parts,review,separate)

    private suspend fun savePayment(p:SettlementInput,parts:Map<String,Long>,seen:TaxPaymentReview?,
                                    separate:Boolean)=db.withTransaction {
        val s=db.taxes()
        val fresh=TaxPaymentIndex(s,db.taxDao().linkedExpenses()).review(p,parts)
        if((seen!=null && seen!=fresh) || (fresh.needsConfirmation && !separate)) throw TaxPaymentChanged()
        val bills=fresh.bills.values
        val business=bills.first().business
        val journal=db.journal()
        val doc=if(p.existing==null) {
            val row=Draft(kind=0,wallet=p.wallet,amount=display(p.amount),day=p.day,business=business,label="Налоги и взносы",
                title=bills.joinToString {it.name}.take(200))
            check(journal.commit(row,source="Налоговый платёж"))
            row.document
        } else {
            val tx=s.cash.getValue(p.existing)
            require(tx.revision.kind==0 && tx.revision.business==business && tx.wallet==p.wallet && tx.revision.day==p.day &&
                -tx.amount==p.amount && journal.links(p.existing).isEmpty() && journal.tradeLink(p.existing)==null &&
                s.payments.none {it.document==p.existing} && s.book.settlements.none {it.document==p.existing})
            p.existing
        }
        db.taxDao().bind(parts.map {(id,amount)->TaxPayment(doc,id,amount)})
    }
}

// A reconciliation of manually selected transactions, not a statutory formula.
data class BasisSummary(val income:Long,val expenses:Long,val excluded:Long,val unresolved:Set<String>,val overlaps:Set<String>)

fun Taxes.summary(h:TaxBill):BasisSummary = preview(h,sources(h))

// Re-evaluate only explicitly chosen evidence. The owner still enters the
// amount from a verified document. An unknown rule never silently becomes zero.
internal fun Taxes.preview(h:TaxBill,items:Collection<TaxBasis>):BasisSummary {
    val rub=book.wallets.filter {it.currency=="RUB"}.map {it.id}.toSet()
    val unresolved=mutableSetOf<String>()
    val overlaps=mutableSetOf<String>()
    val otherBills=latest.filter {it.id!=h.id && it.business==h.business}.associate {it.id to it.version}
    val elsewhere=basis.filter {it.included && otherBills[it.bill]==it.version}.map {it.document}.toSet()
    var income=0L
    var expense=0L
    var excluded=0L
    for(item in items) {
        val row=cash[item.document]
        if(row==null || row.revision.version!=item.revision || row.revision.kind==2 ||
            row.wallet !in rub || row.revision.day !in h.start..h.end ||
            item.amount<0 || item.amount>kotlin.math.abs(row.amount) || (item.included && item.amount==0L)) {
            unresolved+=item.document
            continue
        }
        if(!item.included) {
            excluded=Math.addExact(excluded,item.amount)
            continue
        }
        if(item.document in elsewhere) overlaps+=item.document
        if(row.revision.kind==1) income=Math.addExact(income,item.amount)
        else expense=Math.addExact(expense,item.amount)
    }
    return BasisSummary(income,expense,excluded,unresolved,overlaps)
}

fun Taxes.deadlines(today:String):List<Pair<String,List<TaxBill>>> {
    LocalDate.parse(today)
    return latest.groupBy {bill->
        val left=due(bill)
        when {
            left<0->"Переплата"
            left==0L->"Оплачено"
            bill.due<today->"Срок прошёл"
            bill.due==today->"Сегодня"
            else->bill.due.take(7)
        }
    }.toList().sortedBy { (label,rows)->when(label) {
        "Срок прошёл"->"0"
        "Сегодня"->"1"
        "Оплачено"->"3"
        "Переплата"->"4"
        else->"2"+rows.first().due
    }}
}

// The candidate list is wider than the purpose-specific review. An owner
// can still select a personal item for a business bill and vice versa.
internal fun Taxes.sourceRows(start:String,end:String):List<Posted> {
    val rub=book.wallets.filter {it.currency=="RUB"}.map {it.id}.toSet()
    return book.live.filter {it.wallet in rub && it.revision.kind in 0..1 && it.revision.day in start..end}
}

internal data class UnselectedSources(
    val documents:Set<String>,val income:java.math.BigInteger,val expenses:java.math.BigInteger
)

internal fun unselectedSources(rows:List<Posted>,business:Boolean,selected:Set<String>):UnselectedSources {
    val ids=linkedSetOf<String>()
    var income=java.math.BigInteger.ZERO
    var expenses=java.math.BigInteger.ZERO
    for(tx in rows) {
        val rev=tx.revision
        if(rev.business!=business || rev.document in selected) continue
        check(ids.add(rev.document))
        if(rev.kind==1) income+=tx.amount.toBigInteger()
        else expenses+=tx.amount.toBigInteger().abs()
    }
    return UnselectedSources(ids,income,expenses)
}
