package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.util.Base64

data class TableData(val name:String,val columns:List<String>,val rows:List<List<String?>>)
data class Snapshot(val sheets:List<TableData>,val day:String=LocalDate.now().toString()) {
    fun size()=sheets.sumOf {it.rows.size}
    fun table(name:String)=sheets.single {it.name==name}
}
class ImportIssue(val detail:String):IllegalArgumentException(detail)
private fun checkImport(ok:Boolean,message:String) {if(!ok) throw ImportIssue(message)}

object FullBackup {
    private val header="FinStock:full:1\n".toByteArray()
    private fun cipher(mode:Int,code:String,nonce:ByteArray?=null):Cipher {
        val key=Base64.getUrlDecoder().decode(code)
        require(key.size==32 && code.length==43 && Base64.getUrlEncoder().withoutPadding().encodeToString(key)==code)
        val secret=SecretKeySpec(key,"AES")
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            if(nonce==null) init(mode,secret) else init(mode,secret,GCMParameterSpec(128,nonce))
            require(iv.size==12)
            updateAAD(header)
        }
    }
    fun seal(s:Snapshot,code:String):ByteArray {
        val aes=cipher(Cipher.ENCRYPT_MODE,code)
        return header+aes.iv+aes.doFinal(Exchange.write(s))
    }
    fun open(bytes:ByteArray,code:String):Snapshot {
        require(bytes.size in (header.size+28)..MAX_FILE && header.contentEquals(bytes.copyOfRange(0,header.size)))
        val at=header.size+12
        val aes=cipher(Cipher.DECRYPT_MODE,code,bytes.copyOfRange(header.size,at))
        return Exchange.read(aes.doFinal(bytes,at,bytes.size-at))
    }
}

private data class Shape(val name:String,val columns:List<String>,val integers:Set<String>,val required:Set<String>,val keys:List<Int>)
private fun shapes(sql:SupportSQLiteDatabase):List<Shape> {
    // All identifiers originate in the installed, Room-validated schema. Never use workbook SQL.
    val tables=mutableListOf<String>()
    sql.query("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name").use {c->
        while(c.moveToNext()) {
            val name=c.getString(0)
            if(name !in listOf("room_master_table","android_metadata","sqlite_sequence") && !name.startsWith("sqlite_")) {
                require(name.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,30}")))
                tables.add(name)
            }
        }
    }
    return tables.map { table->
        val columns=mutableListOf<String>()
        val integers=mutableSetOf<String>()
        val required=mutableSetOf<String>()
        val keys=mutableListOf<Int>()
        sql.query("PRAGMA table_info(`$table`)").use { c->
            while(c.moveToNext()) {
                val name=c.getString(1)
                require(name.matches(Regex("[A-Za-z][A-Za-z0-9_]*")))
                if(c.getInt(5)>0) keys+=columns.size
                columns+=name
                if(c.getString(2)=="INTEGER") integers+=name else require(c.getString(2)=="TEXT")
                if(c.getInt(3)==1) required+=name
            }
        }
        check(keys.isNotEmpty())
        Shape(table,columns,integers,required,keys)
    }
}
private fun readState(sql:SupportSQLiteDatabase):Snapshot {
    var count=0
    return Snapshot(shapes(sql).map { table->
        val rows=mutableListOf<List<String?>>()
        sql.query("SELECT * FROM `${table.name}` ORDER BY rowid").use { c->
            while(c.moveToNext()) {
                count+=table.columns.size
                if(count>MAX_CELLS) throw ImportIssue("В полной книге больше "+MAX_CELLS+" ячеек данных. Операция прервана, исходные данные сохранены.")
                rows+=List(c.columnCount) {i->if(c.isNull(i)) null else c.getString(i)}
            }
        }
        TableData(table.name,table.columns,rows)
    })
}
suspend fun PilotDb.exportAll()=withTransaction {readState(openHelper.writableDatabase)}

private fun applyState(sql:SupportSQLiteDatabase,s:Snapshot) {
    val schema=shapes(sql)
    checkImport(schema.map {it.name}==s.sheets.map {it.name},"Не совпадают листы или версия схемы")
    sql.execSQL("PRAGMA defer_foreign_keys=ON")
    for(t in schema) sql.execSQL("DELETE FROM `${t.name}`")
    for((t,sheet) in schema.zip(s.sheets)) {
        checkImport(t.columns==sheet.columns,t.name+" · заголовок")
        val keys=mutableSetOf<List<String?>>()
        val names=t.columns.joinToString { "`$it`" }
        val values=t.columns.joinToString {"?"}
        sql.compileStatement("INSERT INTO `${t.name}` ($names) VALUES ($values)").use { st->
            sheet.rows.forEachIndexed {index,line->
                val location=t.name+" · строка "+(index+2)
                checkImport(line.size==t.columns.size,location)
                checkImport(keys.add(t.keys.map {line[it]}),location+" · "+t.keys.joinToString { t.columns[it] }+" · повторный ключ")
                st.clearBindings()
                for((j,col) in t.columns.withIndex()) {
                    val raw=line[j]
                    val at=location+" · "+col
                    if(raw==null) {
                        checkImport(col !in t.required,at+" · пустое поле")
                        st.bindNull(j+1)
                    } else if(col in t.integers) {
                        val n=raw.toLongOrNull() ?: throw ImportIssue(at+" · требуется целое число")
                        checkImport(n.toString()==raw,at+" · целое число без лишних знаков и начальных нулей")
                        if(col in booleanColumns[t.name].orEmpty()) checkImport(n in 0L..1L,at+" · ожидается 0 или 1")
                        if(t.name=="Movement" && col=="amount") checkImport(n in -99999999999999L..99999999999999L,at+" · сумма вне диапазона")
                        st.bindLong(j+1,n)
                    } else {
                        if(col=="day" && t.name!="Draft" && !(t.name in listOf("SourceRow","Contribution") && raw.isEmpty())) checkImport(runCatching {LocalDate.parse(raw).toString()==raw}.getOrDefault(false),at+" · дата")
                        st.bindString(j+1,raw)
                    }
                }
                try {st.executeInsert()} catch(_:android.database.SQLException) {throw ImportIssue(location+" · ограничение таблицы")}
            }
        }
    }
    sql.query("PRAGMA foreign_key_check").use { c->
        if(c.moveToFirst()) {
            val table = schema.single { it.name == c.getString(0) }
            val key = c.getInt(3)
            val columns = mutableListOf<String>()
            sql.query("PRAGMA foreign_key_list(`"+table.name+"`)").use { refs ->
                while(refs.moveToNext()) if(refs.getInt(0)==key) columns.add(refs.getString(3))
            }
            throw ImportIssue(table.name+" · строка "+(c.getLong(1)+1)+" · "+columns.joinToString()+
                " · нет связанной записи на листе "+c.getString(2))
        }
    }
}
// The import inserts rows in workbook order. Room reads movements by date, so
// keep row numbers separately to point to the source even in a sorted workbook.
private fun verifyImportedStock(s:SalesState,sql:SupportSQLiteDatabase) {
    val index=mutableMapOf<String,Int>()
    sql.query("SELECT id FROM StockMove ORDER BY rowid").use {cursor->
        while(cursor.moveToNext()) index[cursor.getString(0)]=cursor.position+2
    }
    val products=s.stock.catalog.variants.associateBy {it.id}
    val units=s.stock.catalog.units.associateBy {it.symbol}
    val previous=mutableMapOf<String,StockMove>()
    val purchases=s.trade.data.latest.associateBy {it.id}
    val positions=s.trade.data.lines.asSequence().filter {purchases[it.bill]?.version==it.version}
        .associateBy {it.bill+"/"+it.position}
    val issues=mutableMapOf<String,StockMove>()
    val relocations=mutableMapOf<String,StockMove>()
    val actionSizes=s.stock.moves.groupingBy {it.action}.eachCount()
    val undoSizes=s.stock.moves.asSequence().filter {it.reason=="Отмена выбытия"}.groupingBy {it.action}.eachCount()
    for(m in s.stock.moves) {
        val at="StockMove · строка "+index.getValue(m.id)
        val item=s.items.getValue(m.item)
        val type=s.stock.catalog.typeOf(products.getValue(item.variant))
        val unit=units.getValue(type.unit)
        val prior=previous.put(m.item,m)
        checkImport(m.action.isNotBlank() && (m.reason==RELOCATE || m.place==(prior?.place ?: item.place)),
            at+" · склад или документ")
        checkImport(m.before==(prior?.after ?: "0"),at+" · исходный остаток")
        val after=runCatching {unit.read(m.after)}.getOrElse {throw ImportIssue(at+" · количество или точность")}
        if(prior==null) {
            // A standalone receipt has its own ID. Linked receipts must still
            // have the original invoice line even when an entire bill was removed.
            if(m.reason==RECEIPT && '/' in m.action) {
                val position=positions[m.action]
                checkImport(position!=null && position.bill==m.reference && position.variant==item.variant,
                    at+" · reference · нет соответствующей строки закупки")
            }
            checkImport(item.source in listOf(START_STOCK,RECEIPT,"Выпуск") && type.role!="Услуга" &&
                m.after==item.initial && after.signum()>0 && m.amount==item.cost && (item.cost==null || item.cost>=0) &&
                m.reason==item.source,at+" · приход не совпадает с экземпляром")
            continue
        }
        val before=unit.read(m.before)
        when(m.reason) {
            RELOCATE->{
                val first=relocations.getOrPut(m.action) {m}
                checkImport(m.action.startsWith("move/") && m.action.substringAfter('/').isNotBlank() &&
                    '/' !in m.action.substringAfter('/') && m.reference=="from/"+prior.place &&
                    m.place!=prior.place && m.before==m.after && before.signum()>0 &&
                    m.day==first.day && m.place==first.place && m.reference==first.reference,
                    at+" · проверьте перемещение, исходный склад, назначение, дату и остаток")
            }
            SHIP,USE->{
                if(m.standaloneIssue) {
                    val original=issues.getOrPut(m.action) {m}
                    checkImport(m.sameIssueAs(original),at+" · action · разные даты, склады, основания или виды выбытия")
                }
                checkImport(m.standaloneIssue || m.stageDebit || m.handoverDebit,
                    at+" · action · проверьте назначение списания и номер документа")
                checkImport(after.signum()>=0 && after<before,at+" · выбытие должно уменьшать остаток")
                val divisible=if(m.reason==SHIP) type.partialSale else type.partialUse
                checkImport(divisible || after.signum()==0,at+" · требуется целый экземпляр")
            }
            "Отмена выбытия"->{
                checkImport(prior.standaloneIssue,at+" · reference · отменить можно только самостоятельное выбытие")
                // (action,item) is unique. Each returned item must immediately follow
                // its own debit, and every line of both documents must be paired.
                checkImport(prior.action==m.reference && m.action=="reverse/"+prior.action &&
                    m.day==prior.day && m.after==prior.before && m.amount==prior.amount?.let {Math.negateExact(it)} &&
                    undoSizes[m.action]==actionSizes[prior.action] && undoSizes[m.action]==actionSizes[m.action],
                    at+" · reference · нет соответствующего полного выбытия")
            }
            else->throw ImportIssue(at+" · неизвестная причина движения")
        }
        val expected=item.cost?.let {price->
            val opening=number(item.initial)
            fun balance(q:java.math.BigDecimal)=(q*price.toBigDecimal()).divide(opening,0,java.math.RoundingMode.HALF_UP).longValueExact()
            balance(before)-balance(after)
        }
        checkImport(m.amount==expected,at+" · стоимость движения не соответствует остатку")
    }
    checkImport(previous.keys==s.items.keys,"StockItem · отсутствует поступление")
    for(m in s.stock.moves) if(m.action in relocations && m.reason!=RELOCATE)
        throw ImportIssue("StockMove · перемещение объединено с другой операцией")
    for(m in s.stock.moves) if(m.action in issues && !m.standaloneIssue)
        throw ImportIssue("StockMove · строка "+index.getValue(m.id)+" · action · одно основание для прихода и выбытия")
}

private fun verifyImportedPurchases(s:SalesState,sql:SupportSQLiteDatabase) {
    val trade=s.trade.data
    if(trade.purchases.isEmpty()) return
    val positions=mutableMapOf<Triple<String,Int,Int>,Int>()
    sql.query("SELECT bill,version,position FROM PurchaseLine ORDER BY rowid").use {c->
        while(c.moveToNext()) positions[Triple(c.getString(0),c.getInt(1),c.getInt(2))]=c.position+2
    }
    val movements=s.stock.moves.groupBy {it.action}
    val units=s.stock.catalog.units.associateBy {it.symbol}
    for((id,history) in trade.purchases.groupBy {it.id}) {
        val latest=history.first()
        val initial=history.last()
        val firstLines=trade.invoice(initial).lines
        val at="Purchase · "+id.take(12)
        checkImport(firstLines.isNotEmpty() && latest.version==history.size,at+" · версии или строки")
        for((i,h) in history.withIndex()) {
            checkImport(h.version==history.size-i && h.place==initial.place && h.supplier==initial.supplier &&
                h.day.length==10 && h.orderRef==initial.orderRef && h.freight>=0 && (h.freight==0L || h.carrier!=null) &&
                (h.version==1 || h.reason.isNotBlank()),at+" · история закупки или доставка")
            val lines=trade.invoice(h).lines
            checkImport(lines.size==firstLines.size,at+" · изменилось число позиций")
            fun where(l:PurchaseLine)="PurchaseLine · строка "+positions.getValue(Triple(id,h.version,l.position))
            for((j,l) in lines.withIndex()) {
                val area=where(l)
                val first=firstLines[j]
                checkImport(l.position==j && l.variant==first.variant && l.batch==first.batch &&
                    l.quantities==first.quantities && l.total>=0,area+" · позиция, партия, количество или цена")
                val unit=units.getValue(s.stock.catalog.typeOf(s.trade.item(l.variant)).unit)
                val valid=runCatching {
                    val sum=l.part().quantities.fold(java.math.BigDecimal.ZERO) {a,q->
                        a+unit.read(q).also {require(it.signum()>0)}
                    }
                    if(unit.dimension=="Масса") number(l.kg).compareTo(sum*number(unit.factor,12))==0
                    else l.kg.isBlank() || number(l.kg).signum()>0
                }.getOrDefault(false)
                checkImport(valid,area+" · kg или quantities")
            }
            val portions=runCatching {splitPurchase(lines.map {it.part()},h.freight)}.getOrElse {
                throw ImportIssue(at+" · невозможно распределить стоимость")
            }
            for((j,l) in lines.withIndex()) {
                val area=where(l)
                checkImport(l.shipping==portions[j].freight,area+" · shipping, неверная доля доставки")
                if(i!=0) continue
                val events=movements[id+"/"+j].orEmpty()
                val quantities=l.part().quantities
                checkImport(events.size==quantities.size,area+" · число поступивших экземпляров")
                for((k,m) in events.withIndex()) {
                    val item=s.items.getValue(m.item)
                    checkImport(m.reference==id && m.reason==RECEIPT && m.day==h.day && m.place==h.place &&
                        item.variant==l.variant && item.batch==l.batch && number(item.initial).compareTo(number(quantities[k]))==0 &&
                        item.cost==portions[j].total(k),area+" · расходится с приходом № "+(k+1))
                }
            }
        }
    }
}

private suspend fun PilotDb.verifyState(rules:RuleBook) {
    openHelper.writableDatabase.checkFinancialSheets()
    val s=salesState()
    val book=s.trade.book
    book.valuation
    val current=book.rows.associateBy {it.revision.document}
    val sql=openHelper.writableDatabase
    sql.query("SELECT COUNT(*) FROM Document").use {it.moveToFirst();require(it.getInt(0)==current.size)}
    val wallets=book.wallets.associateBy {it.id}
    for(w in book.wallets) {
        checkImport(w.name.isNotBlank() && w.type in walletTypes && runCatching {
            java.util.Currency.getInstance(w.currency).defaultFractionDigits==2 && LocalDate.parse(w.since).toString()==w.since
        }.getOrDefault(false),"Wallet · проверьте название, тип, валюту и дату")
    }
    val sources=sourceDao().rows()
    val originals=sources.originalPayments(wallets,book.categories)
    sql.query("""SELECT r.rowid, r.kind, r.version, m.amount, m.wallet, n.amount, n.wallet, fee.amount, fee.wallet,
        EXISTS(SELECT 1 FROM Movement x WHERE x.action=r.action AND x.leg NOT IN (0,1,2)),
        r.day, r.document, r.voided, r.source, r.categoryId, r.business, r.title, r.note
        FROM Revision r
        LEFT JOIN Movement m ON m.action=r.action AND m.leg=0
        LEFT JOIN Movement n ON n.action=r.action AND n.leg=1
        LEFT JOIN Movement fee ON fee.action=r.action AND fee.leg=2 ORDER BY r.rowid""").use {c->
        val versions=mutableMapOf<String,MutableSet<Long>>()
        val cancelled=mutableMapOf<String,Long>()
        while(c.moveToNext()) {
            val at="Revision · строка "+(c.position+2)+" · Movement"
            val doc=c.getString(11)
            val version=c.getLong(2)
            versions.getOrPut(doc) {mutableSetOf()}.add(version)
            val voided=c.getInt(12)
            checkImport(voided==0 || (voided==1 && version>1L && cancelled.put(doc,version)==null),
                at+" · voided · неверная отмена")
            val day=c.getString(10)
            checkImport(day.length==10 && runCatching {LocalDate.parse(day).toString()==day}.getOrDefault(false),
                at+" · day · неверная календарная дата")
            val from=wallets[c.getString(4)]
            checkImport(from!=null && day>=from.since,at+" · day · проверьте дату открытия счёта списания или поступления")
            val kind=c.getInt(1)
            val amount=c.getLong(3)
            checkImport(kind in 0..2 && c.getLong(2)>0 && amount!=0L && (amount>0)==(kind==1) && c.getInt(9)==0,at+" · тип или сумма")
            checkImport((kind==2)==!c.isNull(5),at+" · вторая сторона перевода")
            if(kind==2) {
                val a=wallets.getValue(c.getString(4))
                val b=wallets.getValue(c.getString(6))
                checkImport(day>=b.since,at+" · day · перевод до открытия счёта получателя")
                checkImport(a.id!=b.id && c.getLong(5)>0 && (a.currency!=b.currency || -amount==c.getLong(5)),at+" · не сходятся суммы перевода")
            }
            if(version==1L && (c.getString(13)=="FinancePM" || doc in originals)) {
                val expected=originals.remove(doc)
                    ?: throw ImportIssue(at+" · SourceRow · нет исходной записи FinancePM")
                checkImport(c.getString(13)=="FinancePM",at+" · SourceRow · изменён источник")
                expected.check(day,kind,amount,c.getString(4),if(c.isNull(6)) null else c.getString(6),if(c.isNull(5)) null else c.getLong(5),!c.isNull(7),
                    if(c.isNull(14)) null else c.getString(14),c.getInt(15),c.getString(16),c.getString(17))
            }
            checkImport(c.isNull(7) || (kind==2 && c.getLong(7)<0 && c.getString(8)==c.getString(4)),at+" · комиссия")
        }
        for((doc,list) in versions) {
            val end=list.size.toLong()
            checkImport(list.maxOrNull()==end && (cancelled[doc] ?: end)==end,
                "Revision · version · пропуск версии или запись после отмены · "+doc.take(12))
        }
    }
    for(r in book.rows) {
        require(r.amount!=0L && r.revision.kind in 0..2 && (r.revision.kind==1)==(r.amount>0))
        require((r.revision.kind==2)==(r.target!=null) && r.fee>=0)
        if(r.target!=null) require(r.wallet!=r.target && requireNotNull(r.received)>0)
    }
    checkImport(runCatching {book.verifyLoans()}.isSuccess,"Wallet · проверьте валюту, направление и погашения займов и входящих долгов")
    checkImport(runCatching {sources.verifyTradeChanges(wallets)}.isSuccess,
        "SourceRow · проверьте версии, суммы и причины исправления начального долга")
    val contacts=s.trade.data.directory.mapTo(hashSetOf()) {it.id}
    for(w in book.wallets.filter {it.isTradeOpening}) {
        checkImport(w.checkPrincipal().party in contacts,"Wallet · не найден контрагент начального долга")
    }
    val category=Directory(book.categories)
    for(item in book.categories) checkImport(
        runCatching {category.validate(item)}.isSuccess,
        "Category · проверьте название, вид и родительскую категорию · "+item.id.take(16))
    if(originals.isNotEmpty()) throw ImportIssue("SourceRow · строка источника "+originals.values.first().line+" · нет операции FinancePM")
    verifyImportedStock(s,sql)
    sources.verifyNotebookReceipts(s)
    verifyImportedPurchases(s,sql)
    checkProduction(s)
    s.checkSales()
    s.stock.active()
    val customers=s.data.deals.associate {it.id to it.customer}
    for(a in s.data.credits) {
        val party=s.receipts[a.document]?.party
        checkImport(a.amount>0 && party!=null && customers[a.deal]==party,
            "Credit · проверьте сумму, продажу и клиента по поступлению")
    }
    for(id in s.receipts.keys) checkImport(runCatching {s.advance(id)>=0}.getOrDefault(false),
        "Credit · распределено больше поступления или нет документа")
    for(d in s.data.deals) checkImport(runCatching {s.result(d).due>=0}.getOrDefault(false),
        "Deal · "+d.id.take(12)+" · сумма или переплата по продаже")
    for(n in s.data.notices) checkImport(n.deal in customers && runCatching {n.epoch()}.isSuccess,
        "DueNotice · напоминание без продажи или срока")
    val tax=taxesFor(book)
    try {s.checkTradeLinks(tax.payments.map {it.document}.toSet())} catch (_:Exception) {
        throw ImportIssue("TradeLink · проверьте документ, счёт, назначение и сумму платежей")
    }
    verifyBankAndTax(tax,rules)
}

// Read the live profile once. Validation writes go only to a disposable database.
// replace() still rechecks the full original snapshot inside its write transaction.
suspend fun PilotDb.inspectFile(context:Context,next:Snapshot):TransferPreview = withContext(Dispatchers.IO) {
    val original=exportAll()
    val sandbox=Room.inMemoryDatabaseBuilder(context.applicationContext,PilotDb::class.java).build()
    try { sandbox.inspect(next,original) } finally { sandbox.close() }
}

private class Rollback(val preview:TransferPreview):RuntimeException()
suspend fun PilotDb.inspect(next:Snapshot,base:Snapshot?=null):TransferPreview =
    inspectWithRules(next,approvedRules,base)

internal suspend fun PilotDb.inspectWithRules(next:Snapshot,rules:RuleBook,base:Snapshot?=null):TransferPreview {
    try {
        withTransaction {
            val sql=openHelper.writableDatabase
            val original=base ?: readState(sql)
            applyState(sql,next)
            verifyState(rules)
            val tables=shapes(sql).mapIndexed { i,shape ->
                TableReview(original.sheets[i],next.sheets[i],shape.keys)
            }
            throw Rollback(TransferPreview(original,next,tables))
        }
    } catch(r:Rollback) {return r.preview}
}
suspend fun PilotDb.replace(preview:TransferPreview)=replaceWithRules(preview,approvedRules)

internal suspend fun PilotDb.replaceWithRules(preview:TransferPreview,rules:RuleBook)=withTransaction {
    val sql=openHelper.writableDatabase
    checkImport(readState(sql).sheets==preview.original.sheets,"После сверки есть изменения. Проверьте файл ещё раз")
    if(!preview.same) {
        applyState(sql,preview.next)
        verifyState(rules)
    }
}

private val booleanColumns=mapOf(
    "Wallet" to setOf("business","archived"),
    "Revision" to setOf("business","voided"),
    "Category" to setOf("hidden"),
    "SpendingLimit" to setOf("business")
)
