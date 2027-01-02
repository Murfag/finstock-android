package io.finstock.pilot

import androidx.room.*
import java.time.LocalDate

@Entity
data class Entry(
    @PrimaryKey val id: String,
    val day: String, val category: String,
    val rub: Long, val usd: Long, val kind: Int
) {
    init {
        require(category.isNotBlank())
        require(when(kind) {
            0 -> rub < 0 && usd == 0L
            1 -> rub > 0 && usd == 0L
            2 -> rub < 0 && usd > 0
            else -> false
        })
    }
}

@Entity
data class Profile(@PrimaryKey val id: Int = 1, val location: String = "")

@Entity(foreignKeys = [ForeignKey(Profile::class, ["id"], ["profile"])], indices = [Index("profile")])
data class Wallet(
    @PrimaryKey val id: String, val name: String, val currency: String,
    val opening: Long, val since: String, val business: Boolean = false,
    val archived: Boolean = false, val profile: Int = 1,
    @ColumnInfo(defaultValue="'Карта'") val type: String = "Карта", val openingRub: Long? = null
)

@Entity(foreignKeys = [ForeignKey(Profile::class, ["id"], ["profile"])], indices = [Index("profile")])
data class Document(@PrimaryKey val id: String, val profile: Int = 1)

@Entity(foreignKeys = [ForeignKey(Document::class, ["id"], ["document"])],
    indices = [Index("document", "version", unique = true), Index("day")])
data class Revision(
    @PrimaryKey val action: String, val document: String, val version: Int,
    val day: String, val kind: Int, val label: String, val business: Boolean,
    val voided: Boolean, val source: String, val recorded: Long, val categoryId: String? = null,
    @ColumnInfo(defaultValue="''") val title: String = "",
    @ColumnInfo(defaultValue="''") val note: String = "",
    @ColumnInfo(defaultValue="''") val tags: String = "",
    @ColumnInfo(defaultValue="''") val rate: String = "", val incomeRub: Long? = null
)

@Entity(primaryKeys = ["action", "leg"], indices = [Index("wallet")],
    foreignKeys = [ForeignKey(Revision::class, ["action"], ["action"]),
        ForeignKey(Wallet::class, ["id"], ["wallet"])])
data class Movement(val action: String, val leg: Int, val wallet: String, val amount: Long)

@Entity(primaryKeys = ["parent", "child"], indices = [Index("child")],
    foreignKeys = [ForeignKey(Document::class, ["id"], ["parent"]),
        ForeignKey(Document::class, ["id"], ["child"])])
data class Dependency(val parent: String, val child: String)

@Entity(indices = [Index("due")])
data class Outbound(@PrimaryKey val id: String, val task: String, val due: Long, val attempts: Int)

@Entity
data class Draft(
    @PrimaryKey val slot: Int = 1, val action: String = java.util.UUID.randomUUID().toString(),
    val document: String = action, val base: Int = 0, val day: String = java.time.LocalDate.now().toString(),
    val kind: Int, val wallet: String, val target: String = "", val amount: String = "",
    val received: String = "", val label: String = "", val business: Boolean = false, val categoryId: String? = null,
    @ColumnInfo(defaultValue="''") val title: String = "",
    @ColumnInfo(defaultValue="''") val note: String = "",
    @ColumnInfo(defaultValue="''") val tags: String = "",
    @ColumnInfo(defaultValue="''") val rate: String = "",
    @ColumnInfo(defaultValue="''") val fee: String = "",
    @ColumnInfo(defaultValue="''") val incomeRub: String = ""
)

data class Posted(@Embedded val revision: Revision, val wallet: String, val amount: Long,
                  val target: String?, val received: Long?, val fee: Long=0, val creation:Long=0) {
    fun edit() = Draft(document = revision.document, base = revision.version, day = revision.day,
        kind = revision.kind, wallet = wallet, target = target.orEmpty(),
        amount = display(kotlin.math.abs(amount)), received = received?.let(::display).orEmpty(),
        label = revision.label, business = revision.business, categoryId = revision.categoryId,
        title=revision.title, note=revision.note, tags=revision.tags, rate=revision.rate,
        fee=if(fee==0L) "" else display(fee), incomeRub=revision.incomeRub?.let(::display).orEmpty())

    fun legacy(): Entry {
        check(wallet == "card" && (target == null || target == "cash"))
        check(!revision.business && fee==0L && revision.categoryId==null && revision.title.isEmpty() &&
            revision.note.isEmpty() && revision.tags.isEmpty() && revision.rate.isEmpty() && revision.incomeRub==null)
        return Entry(revision.document, revision.day, revision.label, amount, received ?: 0L, revision.kind)
    }
}

data class Ledger(val wallets: List<Wallet>, val rows: List<Posted>, val draft: Draft?, val categories: List<Category> = emptyList(), val plans:Plans=Plans(),
                  val contracts:List<Contract> = emptyList(),val settlements:List<Settlement> = emptyList()) {
    val live = rows.filterNot { it.revision.voided }
    // Room orders current revisions by day DESC and creation DESC. Imported
    // or manually constructed lists may have a different order: never sort
    // them here because this changes currency valuation for same-day rows.
    internal val orderedDays by lazy {
        (1 until live.size).all {live[it-1].revision.day>=live[it].revision.day}
    }
    val valuation by lazy {Valuation(wallets,rows,indexDays=orderedDays)}

    internal fun inPeriod(range:ClosedRange<String>):List<Posted> {
        if(range.start>range.endInclusive) return emptyList()
        if(!orderedDays) return live.filter {it.revision.day in range}
        fun boundary(day:String,skipEqual:Boolean):Int {
            var low=0
            var high=live.size
            while(low<high) {
                val mid=(low+high) ushr 1
                val current=live[mid].revision.day
                if(current>day || (skipEqual && current==day)) low=mid+1 else high=mid
            }
            return low
        }
        return live.subList(boundary(range.endInclusive,false),boundary(range.start,true))
    }
    val balances = wallets.associate { it.id to it.opening }.toMutableMap().apply {
        live.forEach { row ->
            this[row.wallet] = Math.subtractExact(Math.addExact(getValue(row.wallet), row.amount),row.fee)
            row.target?.let { this[it] = Math.addExact(getValue(it), requireNotNull(row.received)) }
        }
    }
}

private const val POSTED = """
SELECT r.*, d.rowid AS creation, a.wallet, a.amount, b.wallet AS target, b.amount AS received, COALESCE(-f.amount,0) AS fee
FROM Revision r JOIN Document d ON d.id=r.document JOIN Movement a ON a.action=r.action AND a.leg=0
LEFT JOIN Movement b ON b.action=r.action AND b.leg=1
LEFT JOIN Movement f ON f.action=r.action AND f.leg=2 """
private const val LATEST = """
WHERE r.version=(SELECT max(p.version) FROM Revision p WHERE p.document=r.document) """

@Dao
abstract class Journal {
    // Room observes changes to journal tables. SELECT EXISTS keeps the signal independent of ledger size.
    @Query("""SELECT EXISTS(SELECT 1 FROM Wallet) + EXISTS(SELECT 1 FROM Revision)
                 + EXISTS(SELECT 1 FROM Movement) + EXISTS(SELECT 1 FROM Profile) + EXISTS(SELECT 1 FROM Category)
                 + EXISTS(SELECT 1 FROM SpendingLimit) + EXISTS(SELECT 1 FROM Goal) + EXISTS(SELECT 1 FROM Contribution)
                 + EXISTS(SELECT 1 FROM Contract) + EXISTS(SELECT 1 FROM Settlement)""")
    abstract fun changes(): kotlinx.coroutines.flow.Flow<Int>

    @Query("SELECT * FROM SpendingLimit ORDER BY start DESC") protected abstract suspend fun limits():List<SpendingLimit>
    @Query("SELECT * FROM Goal ORDER BY month DESC") protected abstract suspend fun goals():List<Goal>
    @Query("SELECT * FROM Contribution ORDER BY day DESC") protected abstract suspend fun contributions():List<Contribution>
    @Upsert protected abstract suspend fun writeLimit(row:SpendingLimit)
    @Upsert protected abstract suspend fun writeGoal(row:Goal)
    @Insert protected abstract suspend fun putContribution(row:Contribution)
    @Query("DELETE FROM Contribution WHERE id=:id") abstract suspend fun removeContribution(id:String)
    @Query("DELETE FROM SpendingLimit WHERE id=:id") abstract suspend fun removeLimit(id:String)
    @Transaction
    open suspend fun saveLimit(row:SpendingLimit) {
        require(row.name.isNotBlank() && row.amount>0 && wallets().any { it.currency==row.currency })
        require(java.time.LocalDate.parse(row.start)<=java.time.LocalDate.parse(row.end))
        if(row.categoryId!=null) require(categories().any { it.id==row.categoryId && it.kind==0 })
        writeLimit(row)
    }
    @Transaction
    open suspend fun saveGoal(row:Goal) {
        require(row.name.isNotBlank() && row.amount>0 && wallets().any { it.currency==row.currency })
        java.time.YearMonth.parse(row.month)
        goals().firstOrNull { it.id==row.id }?.let {
            require(it.month==row.month && it.currency==row.currency)
        }
        writeGoal(row)
    }
    @Transaction
    open suspend fun contribute(id:String,goalId:String,day:String,amount:Long,document:String?) {
        val goal=goals().first { it.id==goalId }
        if(document==null) {
            require(amount>0 && java.time.YearMonth.from(java.time.LocalDate.parse(day)).toString()==goal.month)
            putContribution(Contribution(id,goalId,day,amount,null))
        } else {
            val row=history(document).first()
            require(!row.revision.voided && row.revision.kind==2 && row.revision.day.startsWith(goal.month))
            require(wallets().any { it.id==row.target && it.currency==goal.currency })
            putContribution(Contribution(id,goalId,row.revision.day,0,document))
        }
    }

    @Query("SELECT * FROM Contract ORDER BY version DESC") protected abstract suspend fun contracts():List<Contract>
    @Query("SELECT * FROM Settlement") protected abstract suspend fun settlements():List<Settlement>
    @Insert protected abstract suspend fun insertContract(row:Contract)
    @Upsert protected abstract suspend fun writeSettlement(row:Settlement)

    @Transaction
    open suspend fun applyRate(quote:RateQuote) {
        val book=ledger()
        val current=book.contracts.first {it.wallet==quote.prior.wallet}
        require(current.quoteRate(book,quote.edit)==quote)
        saveContract(quote.next)
    }

    @Transaction
    open suspend fun reviseStatement(review:StatementRevision) {
        val current=ledger()
        val active=current.cardStatements(review.after.wallet).singleOrNull {it.end==review.after.end}
        val last=current.contracts.filter {it.wallet==review.after.wallet}.maxOfOrNull {it.version}
        if(active!=review.before || last==null || review.after.version!=last+1 ||
            current.statementRevision(review.after)!=review) throw StaleStatement()
        saveContract(review.after)
    }

    @Transaction
    open suspend fun saveContract(row:Contract) {
        val book=ledger()
        row.validate(book)
        require(row.payoutConflict(book)==null)
        val old=book.contracts.firstOrNull { it.wallet==row.wallet }
        require(row.version==(old?.version ?: 0)+1 && (old==null || old.type==row.type))
        if(row.type==CREDIT && book.cardStatements(row.wallet).any {it.end==row.end}) {
            require(book.statementRevision(row).tooEarly==null)
        }
        if(old!=null && row.type!=CREDIT) {
            require(old.start==row.start)
            val documents=book.live.mapTo(hashSetOf()) {it.revision.document}
            val dates=book.settlements.filter {it.wallet==row.wallet && it.document in documents}
                .map {if(row.type==LOAN) it.statementEnd else it.period}
            if(dates.isNotEmpty()) {
                val keys=if(row.type==LOAN) row.schedule().map { it.date } else row.projection(book).map { it.date }
                require(dates.all { it in keys })
            }
        }
        insertContract(row)
    }

    @Query(POSTED + """WHERE r.version=1 AND r.kind=2 AND b.wallet=:wallet
        AND r.source IN ('Вручную','FinancePM')
        AND NOT EXISTS (SELECT 1 FROM TaxPayment WHERE document=r.document)
        AND NOT EXISTS (SELECT 1 FROM TradeLink WHERE document=r.document)
        AND (EXISTS (SELECT 1 FROM Settlement WHERE document=r.document)
            OR (NOT EXISTS (SELECT 1 FROM Dependency WHERE parent=r.document OR child=r.document)
                AND NOT EXISTS (SELECT 1 FROM Contribution WHERE document=r.document)))""")
    protected abstract suspend fun transferOrigins(wallet:String):List<Posted>

    @Query("DELETE FROM Settlement WHERE wallet=:wallet AND period=:period AND document=:document")
    protected abstract suspend fun deleteSettlementLink(wallet:String,period:String,document:String):Int

    @Transaction
    open suspend fun cardTransfers(terms:Contract):List<CardTransfer> =
        ledger().cardTransfers(terms,transferOrigins(terms.wallet))

    // Never create, edit or cancel a money movement while matching a statement.
    @Transaction
    open suspend fun matchCardTransfer(choice:CardTransfer,reason:String="") {
        val terms=choice.terms
        val book=ledger()
        val fresh=book.cardTransfers(terms,transferOrigins(terms.wallet))
            .single {it.entry.revision.document==choice.entry.revision.document}
        check(fresh==choice)
        val existing=fresh.linked
        if(existing==null) {
            check(book.wallets.any {it.id==terms.wallet && !it.archived})
            check(book.wallets.any {it.id==terms.other && !it.archived})
            writeSettlement(fresh.settlement(reason))
        } else {
            check(deleteSettlementLink(existing.wallet,existing.period,existing.document)==1)
        }
    }

    @Transaction
    open suspend fun loanTransfers(terms:Contract,date:String):List<LoanTransfer> =
        ledger().loanTransfers(terms,date,transferOrigins(terms.wallet))

    @Transaction
    open suspend fun matchLoanTransfer(choice:LoanTransfer,reason:String="") {
        val terms=choice.terms
        val date=choice.review.plan.date
        val book=ledger()
        val fresh=book.loanTransfers(terms,date,transferOrigins(terms.wallet))
            .single {it.entry.revision.document==choice.entry.revision.document}
        check(fresh==choice)
        val link=fresh.linked
        if(link==null) {
            check(book.wallets.any {it.id==terms.wallet && !it.archived})
            check(book.wallets.any {it.id==terms.other && !it.archived})
            writeSettlement(fresh.settlement(reason))
            return
        }
        check(deleteSettlementLink(link.wallet,link.period,link.document)==1)
        // Keep the contiguous numbering required by portable backups.
        // Only metadata moves. Cancelled payments still occupy their slots.
        val later=book.settlements.filter {it.wallet==terms.wallet && it.statementEnd==date &&
            it.loanSlot()>link.loanSlot()}.sortedBy {it.loanSlot()}
        for(part in later) {
            val next=part.loanSlot()-1
            val key=if(next==1) {
                val original=history(part.document).single {it.revision.version==1}
                val recorded=book.contracts.single {it.wallet==part.wallet && it.version==part.version}
                val principal=recorded.schedule().single {it.date==date}.principal
                if(original.received==principal) date else date+"/1"
            } else date+"/"+next
            check(deleteSettlementLink(part.wallet,part.period,part.document)==1)
            writeSettlement(part.copy(period=key))
        }
    }

    @Transaction
    open suspend fun settle(wallet:String,version:Int,period:String,day:String,amount:Long,interest:Long,reason:String,
                            reviewed:CardProgress?=null,reviewedCredits:List<SimilarCardCredit> = emptyList(),
                            reviewedLoan:InstallmentReview?=null) {
        val book=ledger()
        val terms=book.settlementTerms(wallet,period)
        check(terms.version==version && book.payment(wallet,period)==null)
        terms.checkPostingDay(day)
        require(terms.payoutConflict(book)==null)
        val credit=terms.type==CREDIT || terms.type==LOAN
        val expected=when(terms.type) {
            LOAN -> {
                val state=terms.loanSchedule(book).single {it.plan.date==period.substringBefore("/")}
                check(reviewedLoan==state || (reviewedLoan==null && period==state.plan.date))
                require(period==state.key(amount) && state.accepts(amount,interest,reason))
                if(book.similarCardCredits(terms,day,amount)!=reviewedCredits) throw CardCreditsChanged()
                state.plan.interest
            }
            CREDIT -> {
                val state=terms.cardProgress(book)
                require(period==state.next)
                // A correction can change a previous credit without changing the next slot.
                check(reviewed==null || reviewed==state)
                if(book.similarCardCredits(terms,day,amount)!=reviewedCredits) throw CardCreditsChanged()
                state.expectedCredit(terms,amount)
            }
            else -> terms.projection(book).first { it.date==period }.expected
        }
        val value=if(terms.type==LOAN) interest else amount
        require(value==expected || reason.isNotBlank())
        require(amount>0 && interest>=0 && reason.length<=256)
        val from=if(credit) terms.other else if(terms.capitalise) wallet else terms.other
        val target=if(credit) wallet else ""
        val payment=Draft(kind=if(credit) 2 else 1,wallet=from,target=target,day=day,
            amount=display(amount),fee=if(credit && interest>0) display(interest) else "",
            label=if(credit) "" else "Проценты",title=if(credit) "Погашение" else "Проценты",
            note=reason,business=book.wallets.first { it.id==wallet }.business)
        check(commit(payment,source="Выписка"))
        writeSettlement(Settlement(wallet,period,expected,payment.document,value,day,reason,version))
    }
    @Transaction
    open suspend fun terminateDeposit(revised:Contract,actual:Long) {
        val book=ledger()
        val wallet=revised.wallet
        val old=book.contracts.first {it.wallet==wallet}
        val day=revised.end
        require(actual>=0 && revised==old.termination(day,revised.terms,revised.comment))
        require(book.payment(wallet,day)==null && book.payment(wallet,"CLOSE")==null && book.draft==null)
        require(book.settlements.filter {it.wallet==wallet}.none {book.payment(wallet,it.period)?.revision?.day?.let {d->d>day}==true})
        saveContract(revised)
        val final=revised.projection(book).last()
        require(final.date==day && (actual>0 || final.expected==0L))
        if(actual>0) settle(wallet,revised.version,day,day,actual,0,revised.comment)
        closeDeposit(wallet,revised.version,day)
    }

    @Transaction
    open suspend fun closeDeposit(wallet:String,version:Int,day:String,reviewed:DepositClosure?=null) {
        val book=ledger()
        val agreement=book.contracts.first { it.wallet==wallet }
        require(agreement.version==version)
        val quote=agreement.closure(book,day)
        require(quote.ready && (reviewed==null || reviewed==quote))
        val balance=quote.amount
        val current=quote.source
        val row=Draft(kind=2,wallet=wallet,target=agreement.other,day=day,amount=display(balance),
            title="Возврат вклада",business=current.business)
        check(commit(row,source="Закрытие вклада"))
        writeSettlement(Settlement(wallet,"CLOSE",balance,row.document,balance,day,"",version))
        updateWallet(current.copy(archived=true))
    }

    @Query("SELECT * FROM Profile WHERE id=1") abstract suspend fun profile(): Profile?
    @Insert protected abstract suspend fun addProfile(profile: Profile)
    @Query("SELECT * FROM Wallet ORDER BY rowid") abstract suspend fun wallets(): List<Wallet>
    @Insert protected abstract suspend fun insertWallet(wallet: Wallet)
    @Query("SELECT * FROM Category ORDER BY name") abstract suspend fun categories(): List<Category>
    @Upsert protected abstract suspend fun writeCategory(category: Category)
    @Update protected abstract suspend fun updateWallet(wallet: Wallet)

    @Query("SELECT * FROM SourceRow WHERE source GLOB 'trade-opening/*' ORDER BY source,line")
    abstract suspend fun tradeOpeningChanges():List<SourceRow>

    @Insert protected abstract suspend fun appendTradeChange(row:SourceRow)

    @Transaction
    open suspend fun correctTradeOpening(seen:TradeOpeningChange,reason:String) {
        val id=seen.original.id
        val book=ledger()
        val previous=tradeOpeningChanges().filter {it.source==TRADE_CHANGE_SOURCE+id}
        val current=book.reviewTradeOpening(id,seen.amount,previous)
        check(current==seen)
        val row=current.record(reason)
        updateWallet(current.updated)
        appendTradeChange(row)
        val after=ledger()
        after.verifyLoans()
        check(Math.abs(after.balances.getValue(id))==current.after)
        tradeOpeningChanges().verifyTradeChanges(after.wallets.associateBy {it.id})
    }
    @Transaction
    open suspend fun saveCategory(category: Category) {
        val value=category.copy(name=category.name.trim())
        Directory(categories()).validate(value)
        writeCategory(value)
    }

    suspend fun changeWallet(id:String,name:String,archived:Boolean) {
        check(reviewWalletChange(id,name,archived,null)==null)
    }

    // A non-null result is a preview only. The next call must still match it.
    @Transaction
    open suspend fun reviewWalletChange(id:String,name:String,archived:Boolean,openingRub:Long?,
                                        reviewed:OpeningReview?=null,expected:Wallet?=null):OpeningReview? {
        val all=wallets()
        val wallet=all.first { it.id==id }
        if(expected!=null && wallet!=expected) throw OpeningReviewChanged()
        val clean=name.trim()
        require(clean.length in 1..80 && all.none { it.id!=id && it.name.equals(clean,true) })
        if(wallet.archived && !archived) require(ledger().payment(id,"CLOSE")==null)
        if(archived) {
            require(all.any { it.id!=id && !it.archived && !it.isLoanSettlement })
            require(draft()?.let { it.wallet==id || it.target==id } != true)
        }
        if(openingRub!=null) require(wallet.currency!="RUB" && wallet.opening>0 && openingRub>0)
        val proposed=wallet.copy(name=clean,archived=archived,openingRub=openingRub ?: wallet.openingRub)
        // Recreate the preview under the same Room transaction as the update.
        val review=if(proposed.openingRub!=wallet.openingRub)
            reviewOpening(all,current(),wallet,proposed) else null
        if(reviewed==null && review!=null) return review
        if(reviewed!=review) throw OpeningReviewChanged()
        updateWallet(proposed)
        return null
    }

    @Insert protected abstract suspend fun addDocument(document: Document)
    @Insert protected abstract suspend fun addRevision(revision: Revision)
    @Insert protected abstract suspend fun addMovement(movement: Movement)
    @Insert protected abstract suspend fun addDependency(link: Dependency)
    @Query("SELECT * FROM TradeLink WHERE document=:id") abstract suspend fun tradeLink(id:String):TradeLink?
    @Query("SELECT EXISTS(SELECT 1 FROM TaxPayment WHERE document=:id)") abstract suspend fun isTax(id:String):Boolean
    // Resolve the latest version before checking whether it still contains
    // the source. An older decision must not reappear after removal.
    @Query("""SELECT h.*, b.revision AS evidenceRevision, b.amount AS selectedAmount,
              b.included AS selectedIncluded, p.amount AS allocated,
              COALESCE((SELECT SUM(a.amount) FROM TaxPayment a WHERE a.bill=h.id),0) AS paidTotal
              FROM TaxBill h
              LEFT JOIN TaxBasis b ON b.bill=h.id AND b.version=h.version AND b.document=:document
              LEFT JOIN TaxPayment p ON p.bill=h.id AND p.document=:document
              WHERE h.id IN (SELECT bill FROM TaxBasis WHERE document=:document
                             UNION SELECT bill FROM TaxPayment WHERE document=:document)
                AND h.version=(SELECT MAX(t.version) FROM TaxBill t WHERE t.id=h.id)
                AND (b.document IS NOT NULL OR p.document IS NOT NULL)
              ORDER BY h.due,h.id""")
    protected abstract suspend fun journalTaxLinks(document:String):List<JournalTaxLink>

    open suspend fun journalTaxes(document:String)=JournalTaxReview(document,journalTaxLinks(document))

    // Test confirmation only on the latest version. A superseded confirmed
    // bill must not reappear when its newest version is still a draft.
    @Query("""SELECT h.* FROM TaxBill h
              WHERE h.confirmed=1
              AND (:priorDay BETWEEN h.start AND h.end OR :nextDay BETWEEN h.start AND h.end)
              AND h.version=(SELECT MAX(t.version) FROM TaxBill t WHERE t.id=h.id)
              ORDER BY h.end,h.id""")
    protected abstract suspend fun confirmedPeriods(priorDay:String,nextDay:String):List<TaxBill>

    @Transaction
    open suspend fun reviewSourceChange(row:Draft,cancel:Boolean):JournalTaxReview {
        require(row.kind in 0..1 && (!cancel || row.base>0))
        val review=if(row.base>0) journalTaxes(row.document) else JournalTaxReview(row.document,emptyList())
        if(review.locked) return review
        val old=if(row.base==0) null else history(row.document).firstOrNull()
        if(row.base>0 && (old==null || old.revision.voided || old.revision.version!=row.base))
            throw TaxJournalChanged()
        return withPeriods(review,old,if(cancel) null else row)
    }

    // The history sheet only reads the stored document. Do not create a
    // draft, acquire a writer or run a cancellation from a composition.
    // commitSourceChange rechecks this snapshot inside the write transaction.
    open suspend fun postedTaxes(document:String):JournalTaxReview {
        val review=journalTaxes(document)
        if(review.locked) return review
        val row=history(document).firstOrNull() ?: throw TaxJournalChanged()
        if(row.revision.voided || row.revision.kind !in 0..1) return review
        return withPeriods(review,row,null)
    }

    private suspend fun withPeriods(review:JournalTaxReview,old:Posted?,next:Draft?):JournalTaxReview {
        val bills=confirmedPeriods(old?.revision?.day.orEmpty(),next?.day.orEmpty())
        if(bills.isEmpty()) return review
        val currencies=wallets().associate {it.id to it.currency}
        val from=old?.takeIf {it.revision.kind in 0..1}?.let {
            PeriodSource(it.revision.day,it.revision.business,it.revision.kind,kotlin.math.abs(it.amount),
                it.wallet,it.revision.version,currencies.getValue(it.wallet))
        }
        val to=next?.let {
            PeriodSource(it.day,it.business,it.kind,MoneyExpression.evaluate(it.amount),it.wallet,it.base+1,
                currencies.getValue(it.wallet))
        }
        val linked=review.links.mapTo(mutableSetOf()) {it.bill.id}
        fun affected(foreign:Boolean)=bills.mapNotNull {bill->
            if(bill.id in linked) return@mapNotNull null
            fun relevant(source:PeriodSource?)=source?.takeIf {
                (it.currency!="RUB")==foreign && it.day in bill.start..bill.end && it.business==bill.business
            }
            val before=relevant(from)
            val after=relevant(to)
            if(before==null && after==null) null else JournalPeriod(bill,before,after)
        }
        return review.copy(periods=affected(false),foreignPeriods=affected(true))
    }

    @Transaction
    open suspend fun commitSourceChange(row:Draft,cancel:Boolean,seen:JournalTaxReview):Boolean {
        require(row.kind in 0..1 && (!cancel || row.base>0))
        if(seen.locked || reviewSourceChange(row,cancel)!=seen) throw TaxJournalChanged()
        return commit(row,cancel)
    }

    @Query("SELECT * FROM Dependency WHERE parent=:id OR child=:id")
    abstract suspend fun links(id: String): List<Dependency>
    @Query(POSTED + LATEST + "ORDER BY r.day DESC, d.rowid DESC")
    protected abstract suspend fun current(): List<Posted>
    @Query(POSTED + "WHERE r.document=:id ORDER BY r.version DESC")
    abstract suspend fun history(id: String): List<Posted>
    @Query(POSTED + "WHERE r.action=:id") protected abstract suspend fun action(id: String): Posted?
    @Query("SELECT * FROM Draft WHERE slot=1") abstract suspend fun draft(): Draft?
    @Insert(onConflict=OnConflictStrategy.REPLACE) protected abstract suspend fun putDraft(row: Draft)
    @Query("DELETE FROM Draft WHERE action=:id") abstract suspend fun discard(id: String)

    @Transaction
    open suspend fun saveDraft(row: Draft) {
        require(row.slot == 1)
        if (action(row.action) == null) putDraft(row)
    }

    @Transaction
    open suspend fun ledger() = Ledger(wallets(), current(), draft(), categories(),Plans(limits(),goals(),contributions()),contracts(),settlements())

    @Transaction
    open suspend fun setup(profile: Profile, first: Wallet, extra: Wallet? = null) {
        require(profile.id == 1)
        addProfile(profile)
        addWallet(first)
        if (extra != null) addWallet(extra)
    }

    @Transaction
    open suspend fun addWallet(row: Wallet) {
        require(row.name.isNotBlank() && row.name.length <= 80 && row.id.isNotBlank())
        require(row.type in walletTypes)
        if(row.isTradeOpening) require(row.opening!=0L)
        require(row.openingRub==null || (row.openingRub>0 && row.currency!="RUB" && row.opening>0))
        require(row.opening in -99999999999999L..99999999999999L)
        require(java.util.Currency.getInstance(row.currency).defaultFractionDigits == 2)
        java.time.LocalDate.parse(row.since)
        require(wallets().none { it.name.equals(row.name,true) })
        insertWallet(row)
    }

    @Transaction
    open suspend fun link(parent: String, child: String) {
        require(parent != child)
        check(listOf(parent,child).all { history(it).firstOrNull()?.revision?.voided == false })
        check(tradeLink(child)==null && !isTax(child))
        check(links(child).none { it.child==child })
        var ancestor: String?=parent
        val seen=mutableSetOf(child)
        while(ancestor!=null) {
            check(seen.add(ancestor))
            ancestor=links(ancestor).firstOrNull { it.child==ancestor }?.parent
        }
        addDependency(Dependency(parent, child))
    }

    private suspend fun preparePosting(
        row:Draft,cancel:Boolean,source:String,available:Map<String,Wallet>,prior:Posted?,directory:Directory?
    ):Posted {
        require(row.kind in 0..2 && row.base >= 0 && row.document.isNotBlank() && row.action.isNotBlank())
        require(row.day.length == 10 && java.time.LocalDate.parse(row.day).toString() == row.day)
        val from = available.getValue(row.wallet)
        val to = if (row.kind == 2) available.getValue(row.target) else null
        require(to == null || from.id != to.id)
        if (!cancel) require(listOfNotNull(from,to).all { !it.archived && it.since <= row.day })
        val label = when {
            cancel -> requireNotNull(prior).revision.label
            to!=null -> from.name + " → " + to.name
            row.categoryId!=null -> {
                val path=directory!!.branch(row.categoryId)
                require(path.last().kind==row.kind)
                require(prior?.revision?.categoryId==row.categoryId || path.none { it.hidden })
                directory.path(row.categoryId)
            }
            else -> row.label.trim()
        }
        require(row.title.length<=256 && row.note.length<=256 && row.tags.length<=256)
        require(to==null || row.categoryId==null)
        val fee=if (to==null || row.fee.isBlank()) 0L else MoneyExpression.evaluate(row.fee)
        val basis=if (row.kind==1 && from.currency!="RUB" && row.incomeRub.isNotBlank())
            MoneyExpression.evaluate(row.incomeRub) else null
        require(label.length in 1..1024)
        val debit = MoneyExpression.evaluate(row.amount) * (if (row.kind == 1) 1 else -1)
        val credit = if (to == null) null else transferCredit(row,from.currency==to.currency,-debit)
        val categoryId=when {
            row.categoryId!=null || to!=null || cancel || source!="Вручную" || available.values.toList()==legacyWallets -> row.categoryId
            else -> {
                val existing=categories().firstOrNull { it.kind==row.kind && it.parent==null && it.name.equals(label,true) }
                require(existing?.hidden!=true)
                existing?.id ?: Category(java.util.UUID.randomUUID().toString(),row.kind,label).also { saveCategory(it) }.id
            }
        }
        val rev = Revision(row.action, row.document, Math.incrementExact(row.base), row.day, row.kind,
            label, row.business, cancel, source, System.currentTimeMillis(), categoryId, row.title.trim(),
            row.note.trim(), splitTags(row.tags).joinToString(","), if(to!=null && from.currency!=to.currency) row.rate.trim() else "",basis)
        return Posted(rev,from.id,debit,to?.id,credit,fee)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM Document)")
    protected abstract suspend fun hasDocuments():Boolean
    @Insert protected abstract suspend fun addDocuments(rows:List<Document>)
    @Insert protected abstract suspend fun addRevisions(rows:List<Revision>)
    @Insert protected abstract suspend fun addMovements(rows:List<Movement>)

    // One initial snapshot only. PRIMARY KEY conflicts abort the entire batch.
    // Keep insertion order so that same-day inventory of foreign cash is stable.
    @Transaction
    open suspend fun importFinanceRows(rows:List<Draft>) {
        check(!hasDocuments() && draft()==null)
        val available=wallets().associateBy {it.id}
        val directory=Directory(categories())
        for(start in rows.indices step 256) {
            val chunk=rows.subList(start,minOf(start+256,rows.size))
            val documents=ArrayList<Document>(chunk.size)
            val revisions=ArrayList<Revision>(chunk.size)
            val movements=ArrayList<Movement>(chunk.size*2)
            for(row in chunk) {
                require(row.base==0 && row.action==row.document && row.action.startsWith("pm-"))
                require(row.fee.isEmpty() && (row.kind==2 || row.categoryId!=null))
                val entry=preparePosting(row,false,"FinancePM",available,null,directory)
                documents.add(Document(row.document))
                revisions.add(entry.revision)
                movements.add(Movement(row.action,0,entry.wallet,entry.amount))
                entry.target?.let {movements.add(Movement(row.action,1,it,requireNotNull(entry.received)))}
            }
            addDocuments(documents)
            addRevisions(revisions)
            addMovements(movements)
        }
        if(available.values.any {it.isLoanSettlement}) ledger().verifyLoans()
    }

    @Transaction
    open suspend fun commitTransferChange(row:Draft,cancel:Boolean,review:PaymentReview?):Boolean {
        require(row.base>0 && row.kind==2)
        check(ledger().paymentReview(row.document)==review)
        return commit(row,cancel)
    }

    @Transaction
    open suspend fun commit(row: Draft, cancel: Boolean = false, source: String = "Вручную"): Boolean {
        val available=wallets().associateBy {it.id}
        val prior=history(row.document).firstOrNull()
        val directory=if(row.categoryId!=null) Directory(categories()) else null
        val proposed=preparePosting(row,cancel,source,available,prior,directory)
        val rev=proposed.revision
        val from=available.getValue(proposed.wallet)
        val to=proposed.target?.let {available.getValue(it)}
        val debit=proposed.amount
        val credit=proposed.received
        val fee=proposed.fee
        action(row.action)?.let {
            check(it.copy(creation=0,revision = it.revision.copy(recorded = rev.recorded)) == proposed)
            return false
        }
        check((prior?.revision?.version ?: 0) == row.base && prior?.revision?.voided != true)
        if (prior == null) {
            require(!cancel)
            addDocument(Document(row.document))
        } else {
            if(!cancel) settlements().firstOrNull {it.document==row.document}?.let {payment->
                // A new statement may have arrived since this payment was recorded.
                val versions=contracts().filter {it.wallet==payment.wallet}
                val recorded=versions.first {it.version==payment.version}
                recorded.checkPostingDay(row.day)
                if(recorded.type==CREDIT) {
                    versions.first {it.end==payment.statementEnd}.checkPostingDay(row.day)
                }
                check(prior.wallet==proposed.wallet && prior.target==proposed.target && prior.revision.kind==row.kind)
                check((prior.amount==debit && prior.fee==fee) || row.note.isNotBlank())
            }
            check(!isTax(row.document) && tradeLink(row.document)==null && links(row.document).isEmpty()) { "Есть связанные документы" }
            if (cancel) check(prior.copy(creation=0,revision = rev) == proposed &&
                prior.revision.copy(action=rev.action,version=rev.version,recorded=rev.recorded,
                    source=rev.source,voided=true)==rev)
        }
        if(cancel && settlements().any { it.period=="CLOSE" && it.document==row.document }) {
            updateWallet(from.copy(archived=false))
        } else if(cancel && (from.archived || to?.archived==true)) {
            val closed=settlements().filter { it.period=="CLOSE" && (it.wallet==from.id || it.wallet==to?.id) }
            for(item in closed) check(history(item.document).first().revision.voided)
        }
        addRevision(rev)
        addMovement(Movement(row.action, 0, from.id, debit))
        if (to != null) addMovement(Movement(row.action, 1, to.id, requireNotNull(credit)))
        if(fee>0) addMovement(Movement(row.action,2,from.id,-fee))
        if(from.isLoanSettlement || to?.isLoanSettlement==true ||
            (prior!=null && (available[prior.wallet]?.isLoanSettlement==true || available[prior.target]?.isLoanSettlement==true))) {
            ledger().verifyLoans()
        }
        discard(row.action)
        return true
    }

    // Only the two-wallet M00 file format. Reject incompatible profiles instead of losing fields.
    @Transaction
    open suspend fun snapshot(): List<Entry> {
        check(wallets() == legacyWallets)
        return activeByCreation().map { it.legacy() }
    }

    @Query(POSTED + LATEST + "AND r.voided=0 ORDER BY d.rowid LIMIT 25001")
    protected abstract suspend fun activeByCreation(): List<Posted>

    @Transaction
    open suspend fun restoreEmpty(rows: List<Entry>): Boolean {
        val existing = snapshot()
        if (existing == rows) return false
        check(existing.isEmpty() && draft() == null)
        check(rows.distinctBy { it.id }.size == rows.size)
        rows.forEach { post(it) }
        check(snapshot() == rows)
        return true
    }

    @Transaction
    open suspend fun post(entry: Entry) {
        check(commit(Draft(action = java.util.UUID.randomUUID().toString(), document = entry.id,
            day = entry.day, kind = entry.kind, wallet = "card", target = "cash",
            amount = display(kotlin.math.abs(entry.rub)), received = display(entry.usd),
            label = entry.category), source = "Перенос M00"))
    }
}

val legacyWallets = listOf(Wallet("card","Карта","RUB",1000000,"0001-01-01"),
    Wallet("cash","Наличные","USD",0,"0001-01-01"))

@Database(entities = [Entry::class, Profile::class, Wallet::class, Document::class, Revision::class,
    Movement::class, Dependency::class, Outbound::class, Draft::class, Category::class, SpendingLimit::class, Goal::class, Contribution::class, Contract::class, Settlement::class,
    Measure::class,ItemType::class,Property::class,Variant::class,Attribute::class,
    Place::class,StockItem::class,StockMove::class,
    Party::class,Purchase::class,PurchaseLine::class,TradeLink::class,Recipe::class,Rule::class,
    Production::class,Target::class,Completion::class,Usage::class,YieldRow::class,WorkLog::class,HourGoal::class,
    CustomerOrder::class,Ordered::class,Deal::class,Sold::class,Handover::class,Delivered::class,Credit::class,DueNotice::class,TaxBill::class,TaxBasis::class,TaxPayment::class,SourceRow::class,SupplierShare::class,TaxScope::class,TaxBinding::class,TaxAllocationChange::class], version = 17,
    autoMigrations = [AutoMigration(from=1, to=2, spec=UpgradeJournal::class),AutoMigration(from=2,to=3),AutoMigration(from=3,to=4),AutoMigration(from=4,to=5),AutoMigration(from=5,to=6),AutoMigration(from=6,to=7),AutoMigration(from=7,to=8),AutoMigration(from=8,to=9),AutoMigration(from=9,to=10),AutoMigration(from=10,to=11),AutoMigration(from=11,to=12),AutoMigration(from=12,to=13),AutoMigration(from=13,to=14),AutoMigration(from=14,to=15),AutoMigration(from=15,to=16),AutoMigration(from=16,to=17)])
abstract class PilotDb : RoomDatabase() {
    abstract fun journal(): Journal
    abstract fun catalogDao(): CatalogDao
    abstract fun stockDao(): StockDao
    abstract fun tradeDao(): TradeDao
    abstract fun recipeDao(): RecipeDao
    abstract fun workshopDao(): WorkshopDao
    abstract fun salesDao(): SalesDao
    abstract fun taxDao(): TaxDao
    abstract fun sourceDao(): SourceDao
}

class UpgradeJournal : androidx.room.migration.AutoMigrationSpec {
    override fun onPostMigrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO Profile VALUES (1,'')")
        legacyWallets.forEach {
            db.execSQL("INSERT INTO Wallet(id,name,currency,opening,since,business,archived,profile) VALUES(?,?,?,?,?,0,0,1)",
                arrayOf(it.id,it.name,it.currency,it.opening,it.since))
        }
        db.execSQL("INSERT INTO Document SELECT id,1 FROM Entry ORDER BY rowid")
        db.execSQL("""INSERT INTO Revision(action,document,version,day,kind,label,business,voided,source,recorded)
            SELECT 'v1:'||id,id,1,day,kind,category,0,0,'Обновление M00',0 FROM Entry ORDER BY rowid""")
        db.execSQL("INSERT INTO Movement(action,leg,wallet,amount) SELECT 'v1:'||id,0,'card',rub FROM Entry")
        db.execSQL("INSERT INTO Movement(action,leg,wallet,amount) SELECT 'v1:'||id,1,'cash',usd FROM Entry WHERE kind=2")
        db.execSQL("DELETE FROM Entry")
    }
}
