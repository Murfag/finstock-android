package io.finstock.pilot

import androidx.room.withTransaction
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
data class TransferPreview(val original:Snapshot,val next:Snapshot,val same:Boolean,val differences:List<String>)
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
                require(count<=MAX_CELLS)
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
                checkImport(keys.add(t.keys.map {line[it]}),location+" · повторный ключ")
                st.clearBindings()
                for((j,col) in t.columns.withIndex()) {
                    val raw=line[j]
                    val at=location+" · "+col
                    if(raw==null) {
                        checkImport(col !in t.required,at+" · пустое поле")
                        st.bindNull(j+1)
                    } else if(col in t.integers) {
                        val n=raw.toLongOrNull() ?: throw ImportIssue(at+" · требуется целое число")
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
        if(c.moveToFirst()) throw ImportIssue(c.getString(0)+" · строка "+(c.getLong(1)+1)+" · ссылка на "+c.getString(2))
    }
}
private suspend fun PilotDb.verifyState() {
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
    sql.query("""SELECT r.rowid, r.kind, r.version, m.amount, m.wallet, n.amount, n.wallet, fee.amount, fee.wallet,
        EXISTS(SELECT 1 FROM Movement x WHERE x.action=r.action AND x.leg NOT IN (0,1,2))
        FROM Revision r
        LEFT JOIN Movement m ON m.action=r.action AND m.leg=0
        LEFT JOIN Movement n ON n.action=r.action AND n.leg=1
        LEFT JOIN Movement fee ON fee.action=r.action AND fee.leg=2 ORDER BY r.rowid""").use {c->
        while(c.moveToNext()) {
            val at="Revision · строка "+(c.getLong(0)+1)+" · Movement"
            val kind=c.getInt(1)
            val amount=c.getLong(3)
            checkImport(kind in 0..2 && c.getLong(2)>0 && amount!=0L && (amount>0)==(kind==1) && c.getInt(9)==0,at+" · тип или сумма")
            checkImport((kind==2)==!c.isNull(5),at+" · вторая сторона перевода")
            if(kind==2) {
                val a=wallets.getValue(c.getString(4))
                val b=wallets.getValue(c.getString(6))
                checkImport(a.id!=b.id && c.getLong(5)>0 && (a.currency!=b.currency || -amount==c.getLong(5)),at+" · не сходятся суммы перевода")
            }
            checkImport(c.isNull(7) || (kind==2 && c.getLong(7)<0 && c.getString(8)==c.getString(4)),at+" · комиссия")
        }
    }
    for(r in book.rows) {
        require(r.amount!=0L && r.revision.kind in 0..2 && (r.revision.kind==1)==(r.amount>0))
        require((r.revision.kind==2)==(r.target!=null) && r.fee>=0)
        if(r.target!=null) require(r.wallet!=r.target && requireNotNull(r.received)>0)
    }
    val category=Directory(book.categories)
    book.categories.forEach {category.branch(it.id)}
    val last=mutableMapOf<String,String>()
    for(m in s.stock.moves) {
        require(m.before==(last[m.item] ?: "0") && number(m.after).signum()>=0 && m.place==s.items.getValue(m.item).place)
        last[m.item]=m.after
    }
    require(s.items.keys==last.keys)
    for(item in s.stock.items) {
        checkImport(number(item.initial).signum()>0 && (item.cost==null || item.cost>=0),"StockItem · количество или стоимость")
    }
    val start=s.stock.moves.groupBy {it.item}.mapValues {it.value.first()}
    for((id,m) in start) {
        val item=s.items.getValue(id)
        checkImport(m.after==item.initial && m.amount==item.cost && m.reason==item.source,"StockMove · приход не совпадает с экземпляром")
    }
    s.stock.active()
    for(d in s.data.deals) {
        require(s.sold(d.id).isNotEmpty() && s.trade.data.directory.any {it.id==d.customer})
        require(s.result(d).due>=0 && s.sold(d.id).all {s.pending(it).signum()>=0})
    }
    for(id in s.receipts.keys) require(s.advance(id)>=0)
    for(a in s.data.credits) require(a.amount>0 && s.data.deals.single {it.id==a.deal}.customer==s.receipts.getValue(a.document).party)
    for(n in s.data.notices) {n.epoch();require(s.data.deals.any {it.id==n.deal})}
    val tax=taxes()
    try {s.checkTradeLinks(tax.payments.map {it.document}.toSet())} catch (_:Exception) {
        throw ImportIssue("TradeLink · проверьте документ, счёт, назначение и сумму платежей")
    }
    for((doc,parts) in tax.payments.groupBy {it.document}) {
        require(parts.all {p->p.amount>0 && tax.latest.any {it.id==p.bill}})
        require(parts.fold(0L) {a,p->Math.addExact(a,p.amount)} == -tax.cash.getValue(doc).amount)
    }
}

private class Rollback(val preview:TransferPreview):RuntimeException()
suspend fun PilotDb.inspect(next:Snapshot):TransferPreview {
    try {
        withTransaction {
            val sql=openHelper.writableDatabase
            val original=readState(sql)
            val delta=mutableListOf<String>()
            for((shape,old) in shapes(sql).zip(original.sheets)) {
                val incoming=next.sheets.singleOrNull {it.name==old.name} ?: throw ImportIssue("Нет листа "+old.name)
                checkImport(shape.columns==incoming.columns,old.name+" · заголовок")
                fun key(r:List<String?>)=shape.keys.map {r.getOrNull(it)}
                val previous=old.rows.associateBy(::key)
                val conflicts=incoming.rows.count {r->key(r) in previous && previous[key(r)]!=r}
                if(old.rows!=incoming.rows) delta.add(old.name+" · "+old.rows.size+" → "+incoming.rows.size+" · конфликтов "+conflicts)
                if(conflicts>0) {
                    var shown=0
                    for((i,row) in incoming.rows.withIndex()) {
                        val before=previous[key(row)] ?: continue
                        if(row==before) continue
                        if(++shown>5) {delta.add("Ещё различий · "+(conflicts-5));break}
                        val changed=shape.columns.indices.filter {before[it]!=row.getOrNull(it)}
                        delta.add("Строка "+(i+2)+" · "+changed.joinToString {col->
                            shape.columns[col]+" "+(before[col]?.take(35) ?: "∅")+" → "+(row.getOrNull(col)?.take(35) ?: "∅")
                        })
                    }
                }
            }
            applyState(sql,next)
            verifyState()
            throw Rollback(TransferPreview(original,next,original.sheets==next.sheets,delta))
        }
    } catch(r:Rollback) {return r.preview}
}
suspend fun PilotDb.replace(preview:TransferPreview)=withTransaction {
    val sql=openHelper.writableDatabase
    checkImport(readState(sql).sheets==preview.original.sheets,"После сверки есть изменения. Проверьте файл ещё раз")
    if(!preview.same) {
        applyState(sql,preview.next)
        verifyState()
    }
}
