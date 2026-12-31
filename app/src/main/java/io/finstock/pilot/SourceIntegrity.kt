package io.finstock.pilot

import android.util.JsonReader
import android.util.JsonToken

private fun mismatch(line:Int,reason:String):Nothing =
    throw ImportIssue("SourceRow · строка источника "+line+" · "+reason+". Сверьте архив с исходным файлом.")

private fun SourceRow.fields():Map<String,String> = try {
    JsonReader(raw.reader()).use { reader ->
        val values=mutableMapOf<String,String>()
        reader.beginObject()
        while(reader.hasNext()) {
            val key=reader.nextName()
            require(reader.peek()==JsonToken.STRING && key !in values && values.size<80)
            values[key]=reader.nextString()
        }
        reader.endObject()
        require(reader.peek()==JsonToken.END_DOCUMENT)
        values
    }
} catch(_:Exception) {mismatch(line,"не читаются поля FinancePM")}

// The digest identifies the input file. It says nothing about what survived
// a subsequent workbook edit. Compare the original values, never current balances.
internal fun verifyReplaySource(text:String,finance:Boolean,archive:List<SourceRow>) {
    val saved=archive.associateBy {it.line}
    if(finance) {
        val expected=readPm(text)
        for(row in expected) {
            val old=saved[row.line] ?: mismatch(row.line,"нет записи FinancePM")
            if(old.note.substringBefore(" · ")!=row.section || old.fields()!=row.fields)
                mismatch(row.line,"изменились исходные поля FinancePM")
        }
        if(saved.size!=expected.size) mismatch(expected.size+1,"лишняя запись FinancePM")
    } else {
        val lines=text.lines()
        for(row in archive) if(lines.getOrNull(row.line-1)!=row.raw)
            mismatch(row.line,"изменился исходный текст блокнота")
        for((i,line) in lines.withIndex()) if(i+1 !in saved && cleanNote(line).isNotBlank())
            mismatch(i+1,"нет строки блокнота")
    }
}

private data class Origin(val archive:SourceRow,val pm:PmRow)

internal data class ImportedPayment(val line:Int,val day:String,val kind:Int,val amount:Long,
    val wallet:String,val target:String?=null,val received:Long?=null) {
    fun check(day:String,kind:Int,amount:Long,wallet:String,target:String?,received:Long?,fee:Boolean) {
        if(this.day!=day || this.kind!=kind || this.amount!=amount || this.received!=received || fee ||
            this.wallet!=wallet || this.target!=target)
            mismatch(line,"первая версия движения не совпадает с FinancePM")
    }
}

// Only the first revision comes from FinancePM. Subsequent edits and voids
// made in FinStock must not be confused with a damaged import.
internal fun List<SourceRow>.originalPayments(wallets:Map<String,Wallet>):MutableMap<String,ImportedPayment> {
    val pm=filter {it.source.startsWith("pm-")}
    val payments=mutableMapOf<String,ImportedPayment>()
    val accounts=mutableSetOf<String>()
    val legs=mutableMapOf<String,Origin>()
    val transfers=mutableListOf<Origin>()
    val loans=mutableSetOf<String>()
    val loanAccounts=mutableMapOf<String,String>()
    val repayments=mutableListOf<Origin>()
    fun add(id:String,payment:ImportedPayment) {
        if(payments.put(id,payment)!=null) mismatch(payment.line,"повтор документа")
    }
    for((i,row) in pm.withIndex()) {
        if(row.line!=i+1 || row.source!=pm.first().source) mismatch(i+1,"нарушена нумерация FinancePM")
        val section=row.note.substringBefore(" · ")
        val r=PmRow(section,row.line,row.fields())
        try {
            when(section) {
                "accounts" -> {
                    val id="pm-"+r.id
                    if(!accounts.add(id) || wallets[id]?.opening!=r.opening())
                        mismatch(row.line,"проверьте начальный остаток и идентификатор счёта")
                }
                "arrears" -> if(row.type==LOAN_IMPORTED && !loans.add(r.id))
                    mismatch(row.line,"повтор займа")
                "arrear_transaction_relations" -> if(row.type==LOAN_IMPORTED &&
                    loanAccounts.put(r["transactionId"],r["arrearId"])!=null)
                    mismatch(row.line,"двойная привязка к займу")
                "transactions" -> when(row.type) {
                    LOAN_IMPORTED -> repayments.add(Origin(row,r))
                    "Операция" -> {
                        val money="pm-"+r["accountId"]
                        val sent=r.kind()==0
                        val sum=r.minor("sum")
                        add("pm-t-"+r.id,ImportedPayment(row.line,row.day,r.kind(),if(sent) -sum else sum,money))
                    }
                    "Перевод" -> if(legs.put(r.id,Origin(row,r))!=null) mismatch(row.line,"повтор стороны перевода")
                }
                "transfers" -> if(row.type=="Перевод") transfers.add(Origin(row,r))
            }
        } catch(e:ImportIssue) {throw e}
        catch(_:Exception) {mismatch(row.line,"некорректные данные FinancePM")}
    }
    for((row,r) in repayments) {
        try {
            val loanId=loanAccounts.remove(r.id)
            if(loanId==null || loanId !in loans) mismatch(row.line,"не найден исходный заём")
            val loan="loan-"+loanId
            val wallet="pm-"+r["accountId"]
            val sent=r.kind()==0
            val sum=r.minor("sum")
            add("pm-d-"+r.id,ImportedPayment(row.line,row.day,2,-sum,
                if(sent) wallet else loan,if(sent) loan else wallet,sum))
        } catch(e:ImportIssue) {throw e}
        catch(_:Exception) {mismatch(row.line,"некорректные данные платежа по займу")}
    }
    if(loanAccounts.isNotEmpty()) throw ImportIssue("SourceRow · отсутствует платёж по займу")
    for((row,transfer) in transfers) {
        val from=legs.remove(transfer["transactionIdFrom"]) ?: mismatch(row.line,"нет списания по переводу")
        val to=legs.remove(transfer["transactionIdTo"]) ?: mismatch(row.line,"нет зачисления по переводу")
        try {
            if(from.pm.kind()!=0 || to.pm.kind()!=1 || from.archive.day!=row.day || to.archive.day!=row.day)
                mismatch(row.line,"проверьте даты и стороны перевода")
            add("pm-p-"+transfer.id,ImportedPayment(row.line,row.day,2,-from.pm.minor("sum"),
                "pm-"+from.pm["accountId"],"pm-"+to.pm["accountId"],to.pm.minor("sum")))
        } catch(e:ImportIssue) {throw e}
        catch(_:Exception) {mismatch(row.line,"некорректная сумма или номер перевода")}
    }
    if(legs.isNotEmpty()) mismatch(legs.values.first().archive.line,"нет связанной пары перевода")
    if(wallets.keys.any {it.startsWith("pm-") && it !in accounts})
        throw ImportIssue("SourceRow · нет исходной строки кошелька FinancePM")
    return payments
}

// Link an opening receipt in both directions. Later consumption, corrections
// to cost and warehouse balances are deliberately outside this comparison.
internal fun List<SourceRow>.verifyNotebookReceipts(s:SalesState) {
    val rows=filter {it.source.startsWith("note-")}
    val moves=s.stock.moves.filter {it.action.startsWith("note-note-")}.groupBy {it.action}.toMutableMap()
    if(rows.isNotEmpty()) {
        val key=rows.first().source
        if(rows.any {it.source!=key || it.line !in 1..10001}) mismatch(rows.first().line,"проверьте номера строк блокнота")
        val text=MutableList(rows.last().line) {""}
        for(r in rows) text[r.line-1]=r.note.substringAfter(" · Исправлено на ",r.raw)
        // Old archives may predate support for a spelling. Validate quantities
        // when recognized and always require the original receipt and date.
        val parsed=runCatching {notebook(text.joinToString("\n"),null).associateBy {it.line}}.getOrNull()
        for(row in rows) {
            if(row.type!=PRESENT) continue
            val receipt=moves.remove("note-"+key+"-"+row.line) ?: mismatch(row.line,"отсутствует начальное поступление")
            val first=s.items.getValue(receipt.first().item)
            val actual=receipt.map {m->
                val item=s.items.getValue(m.item)
                if(m.reason!=START_STOCK || m.day!=row.day || item.variant!=first.variant || item.place!=first.place)
                    mismatch(row.line,"дата, вид поступления, склад или товар не совпадают")
                item.initial to item.measured
            }
            val source=parsed?.get(row.line)?.takeIf {it.type==PRESENT} ?: continue
            val expected=source.bag?.let {listOf(number(it.pieces).label() to "")} ?:
                source.rolls.map {number(it.kg).label() to if(it.metres.isBlank()) "" else number(it.metres).label()}
            if(expected.groupingBy {it}.eachCount()!=actual.groupingBy {it}.eachCount())
                mismatch(row.line,"не совпадают количество пакетов, веса или метраж рулонов")
        }
    }
    if(moves.isNotEmpty()) throw ImportIssue("SourceRow · для начального поступления нет строки остатков блокнота")
}
