package io.finstock.pilot

// A declaration about missing links is valid only for the exact preview the owner saw.
data class PmGapCheck(val source:String,val day:String,val zone:String,val debt:Int,
                      val signed:Long,val missing:List<Int>,val lent:Boolean) {
    fun matches(text:String)=checkedAmount(text)==kotlin.math.abs(signed)
}

enum class PmReviewKind(val title:String) {
    COMPLETE("Полная цепочка"), GAP("Нужно подтвердить пропуски"), CONFLICT("Расхождение в займе"),
    UNLINKED("Нет однозначной связи"), OTHER("Уточнить назначение")
}

// Display the same sorted events used for validation. Cash and debt move
// in opposite directions for a loan issued from a wallet. Values are kopecks.
data class PmLoanStep(val line:Int,val day:String,val time:String,val event:String,
                      val cash:Long,val lent:Boolean,val before:Long,val after:Long) {
    fun heading()="№ "+line+" · "+dateLabel(day)+" · "+time+" · "+event
    fun change()=(if(cash>0L) "На счёт " else "Со счёта ")+rubles(kotlin.math.abs(cash))+
        (if(lent) " · вам должны " else " · вы должны ")+rubles(before)+" → "+rubles(after)
}

data class PmReviewGroup(
    val kind:PmReviewKind,val title:String,val lines:List<Int>,val detail:String,
    val debt:Int?=null,val missing:List<Int> = emptyList(),val check:PmGapCheck?=null,
    val included:Boolean=false,val problems:Map<Int,String> = emptyMap(),
    val steps:List<PmLoanStep> = emptyList()
)

internal fun loanProblems(debt:PmRow,entries:List<PmRow>,links:List<PmRow>,uses:Map<String,Int>,
                          wallets:Map<String,Wallet>,zone:java.time.ZoneId,day:String):Map<Int,String> {
    val issues=linkedMapOf<Int,MutableSet<String>>()
    fun warn(r:PmRow,text:String) {issues.getOrPut(r.line) {linkedSetOf()}.add(text)}
    if(!debt.active) warn(debt,"Заём неактивен или статус неизвестен")
    if(wallets[debt["accountId"]]?.currency!="RUB") warn(debt,"Проверьте счёт и валюту займа")
    for(link in links) if(uses[link["transactionId"]]!=1) warn(link,"Повторная связь")
    val sorted=entries.sortedWith(compareBy<PmRow> {it.time()}.thenBy {it.line})
    val start=entries.singleOrNull {it["source"]=="2"}
    if(start==null) warn(debt,"Нет единственного открытия")
    else if(sorted.first()!=start) warn(start,"Есть операция до открытия")
    var left=java.math.BigInteger.ZERO
    var reliable=true
    for(r in sorted) {
        if(!r.active) warn(r,"Статус операции не подтверждён")
        if(r["accountId"]!=debt["accountId"]) warn(r,"Другой счёт")
        if(r.time().atZone(zone).toLocalDate().toString()>day) warn(r,"Позже среза")
        val value=runCatching {r.minor("sum")}.getOrNull()
        if(value==null || value<=0) {warn(r,"Сумма или точность");reliable=false}
        if(!r.directionKnown) {warn(r,"Неизвестное направление операции");reliable=false;continue}
        if(start==null || !start.directionKnown) continue
        val increase=r.kind()==start.kind()
        when(r["source"]) {
            "2","4" -> if(!increase) warn(r,"Обратное направление выдачи или увеличения")
            "3" -> if(increase) warn(r,"Обратное направление возврата")
            else -> warn(r,"Неизвестный вид платежа")
        }
        if(!reliable || value==null) continue
        val next=if(increase) left+value.toBigInteger() else left-value.toBigInteger()
        if(next.signum()<0 && left.signum()>=0) warn(r,"Возврат превышает остаток на дату")
        left=next
    }
    if(issues.isEmpty()) warn(debt,"Невозможно проверить остаток по цепочке")
    return issues.mapValues {it.value.joinToString(", ")}
}

// A matching caption is only a way of viewing a group. Never manufacture a relationship,
// cancel cash movements or collapse two same-day entries because their amounts match.
internal fun otherPmGroups(moves:Collection<PmRow>,links:List<PmRow>,covered:Set<Int>,
                           archive:Map<Int,SourceRow>,wallets:Map<String,Wallet>):List<PmReviewGroup> {
    val tied=links.mapTo(mutableSetOf()) {it["transactionId"]}
    val pending=moves.filter {it.line !in covered && archive[it.line]?.type==REVIEW}
    return pending.groupBy {r->
        val kind=if(r.id in tied || r["source"] in listOf("2","3","4")) PmReviewKind.UNLINKED else PmReviewKind.OTHER
        Triple(kind,r["accountId"],r["name"].trim().ifBlank {"№ "+r.line})
    }.map { (key,rows)->
        val (kind,id,name)=key
        val w=wallets.getValue(id)
        val prefixes=rows.map {it["source"].take(12)}.distinct().joinToString()
        val amounts=rows.map {r->runCatching {r.minor("sum")}.getOrNull()}
        val directionsKnown=rows.all {it.directionKnown}
        val flow=if(directionsKnown && amounts.all {it!=null && it>0}) {
            rows.indices.fold(PmFlow()) {f,i->f.add(rows[i].kind(),requireNotNull(amounts[i]))}
        } else null
        val pair=kind==PmReviewKind.UNLINKED && rows.size==2 && flow!=null &&
            rows.none {it.id in tied} && rows.map {it["source"]}.toSet()==setOf("2","3") &&
            rows.single {it["source"]=="2"}.time()<=rows.single {it["source"]=="3"}.time() &&
            flow.incoming==flow.outgoing
        val detail=buildList {
            add("Счёт "+w.name+" · source "+prefixes)
            if(flow!=null) add("Приход "+flow.incoming.pmMoney()+" · расход "+flow.outgoing.pmMoney()+" "+w.currency)
            else if(!directionsKnown) add("Неизвестное направление операции. Итог группы не рассчитан")
            else add("Нужно проверить суммы")
            if(pair) add("Суммы открытия и возврата совпадают. Пара не подтверждена.")
            else if(rows.size>1) add("Совпадение названий не подтверждает связь")
            if(kind==PmReviewKind.OTHER && rows.all {it["source"]=="5"} && name==w.name)
                add("Название совпало со счётом. Уточните, была ли это корректировка остатка.")
            add("В остатки не включено")
        }
        PmReviewGroup(kind,name.take(80),rows.map {it.line},detail.joinToString(" · "))
    }
}
