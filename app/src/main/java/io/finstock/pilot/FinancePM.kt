package io.finstock.pilot

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.Currency

internal data class PmRow(val section:String,val line:Int,val fields:Map<String,String>) {
    operator fun get(field:String)=fields[field].orEmpty()
    val id get()=this["id"].also {require(it.isNotBlank() && it.length<=128)}
    val active get()=this["available"]=="1"
    val activityKnown get()=this["available"] in listOf("0","1")
    fun minor(field:String)=number(this[field],2).movePointRight(2).longValueExact()
    fun opening():Long {
        val raw=this["balance"].trim()
        require(!raw.startsWith("--"))
        return if(raw.startsWith("-")) Math.negateExact(number(raw.drop(1),2).movePointRight(2).longValueExact())
            else minor("balance")
    }
    fun time()=Instant.ofEpochMilli(this["date"].toLong())
    val directionKnown get()=this["type"]=="1" || this["type"]=="2"
    fun kind()=when(this["type"]) {"1"->1;"2"->0;else->throw ImportIssue("Неизвестный тип · "+line)}
}
internal fun readPm(raw:String):List<PmRow> {
    val result=mutableListOf<PmRow>()
    val sections=mutableSetOf<String>()
    JsonReader(raw.reader()).use {j->
        j.beginObject()
        while(j.hasNext()) {
            val name=j.nextName()
            require(sections.add(name))
            if(name=="version") {
                if(j.nextString()!="2") throw ImportIssue("Поддерживается только FinancePM JSON v2")
                continue
            }
            j.beginArray()
            val ids=mutableSetOf<String>()
            while(j.hasNext()) {
                require(result.size<30000)
                j.beginObject()
                val values=linkedMapOf<String,String>()
                while(j.hasNext()) {
                    val key=j.nextName()
                    require(key !in values && key.length<=128 && values.size<80)
                    values[key]=when(j.peek()) {
                        JsonToken.NULL->{j.nextNull();""}
                        JsonToken.BOOLEAN->if(j.nextBoolean()) "1" else "0"
                        else->j.nextString()
                    }
                }
                j.endObject()
                val row=PmRow(name,result.size+1,values)
                if("id" in values && !ids.add(row.id)) throw ImportIssue("Повтор идентификатора · "+name)
                result.add(row)
            }
            j.endArray()
        }
        j.endObject()
        require(j.peek()==JsonToken.END_DOCUMENT && sections.containsAll(listOf("version","accounts","currencies","transactions","categories","transfers")))
    }
    return result
}
internal fun PmRow.currency(overrides:Map<String,String>):String {
    val code=overrides[id]?.uppercase() ?: when(val short=this["shortName"].uppercase().trim()) {
        "₽","РУБ","РУБ.","RUR","RUB"->"RUB"
        else->short
    }
    if(!runCatching {Currency.getInstance(code).defaultFractionDigits==2}.getOrDefault(false))
        throw ImportIssue("Укажите код валюты для ID "+id+" · "+this["name"]+" "+this["shortName"]+". Например "+id+"=RUB")
    return code
}
internal const val LOAN_REVIEW="Сверка займа"
internal const val LOAN_IMPORTED="Расчёты по займу"
private data class LoanPreview(val account:Wallet,val entries:List<PmRow>,val principal:Long,val remaining:Long,val lent:Boolean,
                               val steps:List<PmLoanStep>) {
    val total=if(lent) remaining else Math.negateExact(remaining)
    val summary=(if(lent) "Выдано " else "Получено ")+display(principal)+" ₽ · возвращено "+
        display(principal-remaining)+" ₽ · "+(if(lent) "вам должны " else "вы должны ")+display(remaining)+" ₽"
}

// 3.5.27: opening (2) and repayments (3). 4.1.3 also records a separate
// principal increase (4). The link list need not have transaction order.
// An orphan, a shared line, fees, inactive records or overpayment make the whole group uncertain.
private fun reviewLoan(debt:PmRow,links:List<PmRow>,uses:Map<String,Int>,moves:Map<String,PmRow>,
    wallets:Map<String,Wallet>,zone:ZoneId,day:String):LoanPreview?=runCatching {
    val w=wallets.getValue(debt["accountId"])
    require(w.currency=="RUB" && debt.active && links.isNotEmpty())
    val linked=links.map {link->
        val id=link["transactionId"]
        require(uses[id]==1)
        moves.getValue(id)
    }
    val start=linked.single {it["source"]=="2"}
    val lent=start.kind()==0
    val entries=linked.sortedWith(compareBy<PmRow> {it.time()}.thenBy {it.line})
    require(entries.first()==start)
    var principal=0L
    var left=0L
    val steps=entries.map {r->
        val local=r.time().atZone(zone)
        val date=local.toLocalDate().toString()
        require(r.active && r["accountId"]==debt["accountId"] && date<=day)
        val value=r.minor("sum")
        require(value>0L)
        val before=left
        val event=when(r["source"]) {
            "2","4" -> {
                require(r.kind()==start.kind())
                principal=Math.addExact(principal,value)
                left=Math.addExact(left,value)
                if(r==start) "Открытие" else "Увеличение"
            }
            "3" -> {
                require(r.kind()!=start.kind() && value<=left)
                left-=value
                "Возврат"
            }
            else -> error("Unknown loan movement")
        }
        PmLoanStep(r.line,date,local.toLocalTime().toString(),event,
            if(r.kind()==0) -value else value,lent,before,left)
    }
    LoanPreview(w,entries,principal,left,lent,steps)
}.getOrNull()

data class PmBasis(val line:Int,val name:String,val currency:String,val amount:Long,val opening:Boolean,val rub:Long?) {
    fun note()=if(rub==null) "Рублёвая стоимость неизвестна"
        else "Рублёвая стоимость введена при сверке · "+display(rub)+" ₽"
}

suspend fun PilotDb.financePM(text:String,key:String,options:Cutover,
                             valuations:MutableList<PmBasis> = mutableListOf(),
                             statements:MutableList<PmStatement> = mutableListOf(),
                             review:MutableList<PmReviewGroup> = mutableListOf()):List<SourceRow> {
    val j=journal()
    if(j.wallets().isNotEmpty()) throw ImportIssue("Перенос FinancePM выполняется в пустой профиль до ввода остатков")
    val rows=readPm(text)
    val groups=rows.groupBy {it.section}
    fun items(s:String)=groups[s].orEmpty()
    val zone=ZoneId.of(options.zone)
    val result=mutableMapOf<Int,SourceRow>()
    val basis=mutableMapOf<Int,PmBasis>()
    fun supplement(r:PmRow,title:String,currency:String,quantity:Long,opening:Boolean):Long? {
        if(currency=="RUB" || quantity<=0) return null
        val rub=options.manualRub[r.line]
        if(rub!=null && rub<=0) throw ImportIssue("Проверьте рублёвую стоимость · строка "+r.line)
        basis[r.line]=PmBasis(r.line,title,currency,quantity,opening,rub)
        return rub
    }
    fun mark(r:PmRow,kind:String,note:String="",day:String="") {
        val details=buildList {
            add(r.section)
            if(note.isNotBlank()) add(note)
            if(kind==REVIEW) when(note) {
                "Позже даты среза" -> add("Сверьте дату, часовой пояс и срез перед повторной проверкой")
                "Долговое движение, нужна отдельная сверка" -> add("Проверьте связь с займом и сумму возврата. Не дублируйте их доходом или расходом")
                "Не разрешена категория" -> add("Сверьте ID и направление категории в исходном журнале")
                "Сумма или точность" -> add("Сверьте исходную сумму и число дробных знаков. Автоматического округления нет")
                "Только архив, без движений" -> add("Сравните строку с исходным разделом до ручного ввода недостающих данных")
                "Источник требует проверки" -> add("Уточните тип операции в исходном приложении до ручного ввода")
            }
            basis[r.line]?.let {add(it.note())}
            if(r.section=="transactions" && kind in listOf("Операция","Перевод",LOAN_IMPORTED) &&
                (r["name"].length>256 || r["description"].length>256))
                add("Длинный текст · полные значения сохранены в архиве")
        }
        result[r.line]=SourceRow(key,r.line,day,kind,JSONObject(r.fields).toString(),details.joinToString(" · "))
    }
    val currencies=items("currencies").associateBy {it.id}
    val accounts=items("accounts").associateBy {it.id}
    val moves=items("transactions").associateBy {it.id}
    val cats=items("categories").associateBy {it.id}
    val tied=items("arrear_transaction_relations").map {it["transactionId"]}.toSet()
    val wallets=mutableMapOf<String,Wallet>()
    val walletNames=PmNames(80)
    val categoryNames=mutableMapOf<Pair<String?,Int>,PmNames>()
    val since=moves.values.minOfOrNull {it.time().atZone(zone).toLocalDate().toString()}?.let {minOf(options.day,it)} ?: options.day
    for(a in accounts.values) if(a["active"] !in listOf("0","1"))
        throw ImportIssue("Не указано состояние кошелька · строка "+a.line+". Сверьте active с исходным приложением")
    if(accounts.values.none {it["active"]=="1"}) throw ImportIssue("Не найден активный кошелёк")
    for(a in accounts.values) {
        val currency=currencies.getValue(a["currencyId"])
        val code=currency.currency(options.currencies)
        mark(currency,GUIDE,code)
        val opening=a.opening()
        val name=walletNames.reserve(a["name"].trim().ifEmpty {"Счёт "+a.id},a.line)
        val wallet=Wallet("pm-"+a.id,name,code,opening,since,
            openingRub=supplement(a,name,code,opening,true))
        if(wallets.isEmpty()) j.setup(Profile(),wallet) else j.addWallet(wallet)
        wallets[a.id]=wallet
        mark(a,"Кошелёк",wallet.name+" · начальный остаток "+display(wallet.opening)+" "+code)
    }
    val pending=cats.values.toMutableList()
    val ready=mutableSetOf("0")
    while(pending.isNotEmpty()) {
        val level=pending.filter {it["parentId"] in ready}
        if(level.isEmpty()) throw ImportIssue("Разрыв или цикл в категориях FinancePM")
        for(c in level) {
            require(c.id!="0")
            val parent=c["parentId"].takeUnless {it=="0"}?.let {"pm-"+it}
            val names=categoryNames.getOrPut(parent to c.kind()) {PmNames(100)}
            val name=names.reserve(c["name"].trim().ifEmpty {"Категория "+c.id},c.line)
            val cat=Category("pm-"+c.id,c.kind(),name,parent)
            j.saveCategory(cat)
            mark(c,"Категория",cat.name)
            ready.add(c.id)
        }
        pending.removeAll(level.toSet())
    }
    val pairs=mutableMapOf<String,PmRow>()
    val to=mutableSetOf<String>()
    for(p in items("transfers")) {
        val a=moves[p["transactionIdFrom"]]
        val b=moves[p["transactionIdTo"]]
        p.linkProblem(a,b,tied)?.let {throw ImportIssue("Нарушена связь перевода · "+p.line+" · "+it)}
        requireNotNull(a)
        requireNotNull(b)
        if(a.id in pairs || b.id in pairs)
            throw ImportIssue("Нарушена связь перевода · "+p.line+" · операция использована повторно")
        pairs[a.id]=p
        pairs[b.id]=p
        to.add(b.id)
    }
    val relations=items("arrear_transaction_relations")
    val uses=relations.groupingBy {it["transactionId"]}.eachCount()
    val byLoan=relations.groupBy {it["arrearId"]}
    val posted=mutableMapOf<String,Wallet>()
    val selected=mutableMapOf<Int,Pair<Wallet,Long>>()
    val covered=mutableSetOf<Int>()
    for(debt in items("arrears")) {
        val links=byLoan[debt.id].orEmpty()
        val label="Заём №"+debt.line+" · "+debt["name"].ifBlank {wallets[debt["accountId"]]?.name.orEmpty()}.trim().take(52)
        val (known,missing)=links.partition {it["transactionId"] in moves}
        val entries=known.map {moves.getValue(it["transactionId"])}.distinctBy {it.id}
        val lines=entries.map {it.line}
        val absent=missing.map {it.line}
        covered.addAll(lines)
        val preview=reviewLoan(debt,known,uses,moves,wallets,zone,options.day)
        if(preview==null || missing.any {it["transactionId"].isBlank() || uses[it["transactionId"]]!=1}) {
            val problems=loanProblems(debt,entries,links,uses,wallets,zone,options.day)
            review.add(PmReviewGroup(PmReviewKind.CONFLICT,label,lines,
                "Заём оставлен в архиве. Проверьте отмеченные строки.",debt.line,absent,problems=problems))
            continue
        }
        val gap=if(absent.isEmpty()) null else PmGapCheck(key,options.day,options.zone,debt.line,
            preview.total,absent,preview.lent)
        val include=if(gap==null) debt.line in options.loans
            else options.confirmedGaps[debt.line]==gap && debt.line !in options.loans
        if((gap==null && debt.line in options.confirmedGaps) ||
            (gap!=null && debt.line in options.loans))
            throw ImportIssue("Изменились связи займа № "+debt.line+". Повторите проверку.")
        review.add(PmReviewGroup(if(gap==null) PmReviewKind.COMPLETE else PmReviewKind.GAP,
            label,lines,preview.summary,debt.line,absent,gap,include,steps=preview.steps))
        if(!include && gap!=null) {
            mark(debt,REVIEW,"Заём с отсутствующими операциями · только по имеющимся строкам · "+preview.summary)
            continue
        }
        if(!include) {
            mark(debt,LOAN_REVIEW,preview.account.name+" · "+preview.summary+" · в остатки не включено")
            continue
        }
        val account=Wallet("loan-"+debt.id,walletNames.reserve(label,debt.line),"RUB",0L,since,type=if(preview.lent) "Другое" else LOAN)
        j.addWallet(account)
        selected[debt.line]=account to preview.total
        mark(debt,LOAN_IMPORTED,account.name+" · "+preview.summary+
            if(gap==null) "" else " · Остаток подтверждён по имеющимся операциям. Пропущено связей "+absent.size)
        for(r in preview.entries) posted[r.id]=account
        for(link in known) mark(link,LOAN_IMPORTED,"Связь · "+account.name)
        for(link in missing) mark(link,REVIEW,"Нет операции · связь оставлена в архиве без проводки")
    }
    if(options.loans+options.confirmedGaps.keys!=selected.keys) throw ImportIssue("Проверьте выбранные займы и дату среза")
    val postings=ArrayList<Draft>(moves.size)
    val expected=wallets.mapValues {it.value.opening}.toMutableMap()
    for(a in moves.values.sortedBy {it.time()}) {
        if(a.id in to) continue
        val p=pairs[a.id]
        val b=p?.let {moves.getValue(it["transactionIdTo"])}
        val day=a.time().atZone(zone).toLocalDate().toString()
        val left=wallets.getValue(a["accountId"])
        val right=b?.let {wallets.getValue(it["accountId"])}
        if((a["source"]=="1")!=(p!=null)) throw ImportIssue("Нет пары перевода · "+a.line)
        val category=cats[a["categoryId"]]
        val amount=runCatching {a.minor("sum")}.getOrNull()
        val received=runCatching {b?.minor("sum")}.getOrNull()
        val loan=posted[a.id]
        if(loan!=null) {
            val value=requireNotNull(amount)
            val sent=a.kind()==0
            val draft=Draft(action=a.loanDocument(),day=day,kind=2,
                wallet=if(sent) left.id else loan.id,target=if(sent) loan.id else left.id,
                amount=display(value),title=when(a["source"]) {
                    "2" -> "Открытие займа"
                    "4" -> "Увеличение займа"
                    else -> "Возврат займа"
                },
                note=listOf(a["name"],a["description"]).filter {it.isNotBlank()}.joinToString(" · ").take(256))
            postings.add(draft)
            expected[a["accountId"]]=Math.addExact(expected.getValue(a["accountId"]),if(sent) -value else value)
            mark(a,LOAN_IMPORTED,draft.document+" · "+loan.name,day)
            continue
        }
        val known=a.activityKnown && b?.activityKnown!=false && p?.activityKnown!=false
        val reason=when {
            !known->"Не указано состояние. Сверьте проведение в FinancePM"
            !a.active->"Неактивно"
            day>options.day->"Позже даты среза"
            a.id in tied || a["source"] in listOf("2","3","4")->"Долговое движение, нужна отдельная сверка"
            a["source"] !in listOf("0","1")->"Источник требует проверки"
            !a.directionKnown->"Неизвестное направление операции"
            p==null && category?.kind()!=a.kind()->"Не разрешена категория"
            amount==null || amount<=0 || (b!=null && (received==null || received<=0))->"Сумма или точность"
            else->""
        }
        if(reason.isNotBlank()) {
            for(r in listOfNotNull(a,b,p)) mark(r,if(a.active || !known) REVIEW else GUIDE,reason,day)
            continue
        }
        requireNotNull(amount)
        if(right!=null && left.currency==right.currency && amount!=received) throw ImportIssue("Суммы перевода различаются · "+a.line)
        val kind=if(b!=null) 2 else a.kind()
        val doc=if(p==null) "pm-t-"+a.id else "pm-p-"+p.id
        val rub=if(kind==1) supplement(a,left.name+" · "+day+" · "+a["name"].take(48),left.currency,amount,false) else null
        val draft=Draft(action=doc,day=day,kind=kind,wallet=left.id,target=right?.id.orEmpty(),amount=display(amount),
            incomeRub=rub?.let(::display).orEmpty(),
            received=received?.let(::display).orEmpty(),categoryId=if(p==null) "pm-"+requireNotNull(category).id else null,
            title=a["name"].take(256),note=a["description"].take(256))
        postings.add(draft)
        expected[a["accountId"]]=Math.addExact(expected.getValue(a["accountId"]),if(kind==1) amount else -amount)
        if(b!=null) expected[b["accountId"]]=Math.addExact(expected.getValue(b["accountId"]),requireNotNull(received))
        for(r in listOfNotNull(a,b,p)) mark(r,if(p==null) "Операция" else "Перевод",doc,day)
    }
    j.importFinanceRows(postings)
    postings.clear()
    val ledger=j.ledger()
    for((w,total) in selected.values) {
        check(ledger.balances.getValue(w.id)==total)
        if(total==0L) j.changeWallet(w.id,w.name,true)
    }
    for((id,w) in wallets) {
        check(expected.getValue(id)==ledger.balances.getValue(w.id))
        if(accounts.getValue(id)["active"]!="1") j.changeWallet(w.id,w.name,true)
    }
    for(c in cats.values.filter {it["available"]=="0"}) j.saveCategory(ledger.categories.single {it.id=="pm-"+c.id}.copy(hidden=true))
    for(r in rows) if(r.line !in result) mark(r,REVIEW,"Только архив, без движений")
    review.addAll(otherPmGroups(moves.values,relations,covered,result,wallets))
    val extra=options.manualRub.keys.firstOrNull {it !in basis}
    if(extra!=null) throw ImportIssue("Стоимость не относится к валютному остатку или поступлению · строка "+extra)
    val byAccount=moves.values.groupBy {it["accountId"]}
    for((id,w) in wallets) {
        val source=accounts.getValue(id)
        val postedTotals=mutableMapOf<String,PmFlow>()
        val skipped=mutableListOf<PmSkipped>()
        for(move in byAccount[id].orEmpty()) {
            val item=result.getValue(move.line)
            when(item.type) {
                "Операция","Перевод",LOAN_IMPORTED -> {
                    val previous=postedTotals[item.type] ?: PmFlow()
                    postedTotals[item.type]=previous.add(move.kind(),move.minor("sum"))
                }
                else -> skipped.add(PmSkipped(move.line,item.day,item.note.substringAfter(" · ").substringBefore(" · ")))
            }
        }
        val statement=PmStatement(id,w.name,w.currency,source["active"]=="0",w.opening,
            postedTotals,skipped,source["name"].trim())
        if(statement.closing!=ledger.balances.getValue(w.id))
            throw ImportIssue("Не сошлись движения по счёту · строка "+source.line)
        statements.add(statement)
    }
    valuations.addAll(basis.values)
    return rows.map {result.getValue(it.line)}
}
