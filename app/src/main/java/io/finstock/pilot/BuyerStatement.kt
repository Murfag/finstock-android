package io.finstock.pilot

import java.time.LocalDate

// Deliberately build this statement from amounts and dates. Internal report
// titles may include a contact, service notes, margins or a wallet name.
internal fun SalesState.buyerStatement(first:String,last:String,buyer:String,expectedName:String):Snapshot {
    if(buyer.isBlank() || expectedName.isBlank() || historyClients.none {it.id==buyer && it.name==expectedName})
        throw ImportIssue("Покупатель изменился или недоступен. Выберите его заново.")
    val start=LocalDate.parse(first)
    if(start>LocalDate.parse(last)) throw ImportIssue("Дата начала позже даты окончания.")
    val before=closingFor(start.minusDays(1).toString(),buyer)
    val closing=closingFor(last,buyer)
    val deals=data.deals.filter {it.customer==buyer && it.day<=last}.associateBy {it.id}
    val payments=receipts.values.filter {it.party==buyer}.map {cash.getValue(it.document)}
        .filter {it.revision.day<=last}.associateBy {it.revision.document}

    // Only links for which both sides exist at the cutoff count. This is
    // the scope of the allocation, not a claim about when the user linked it.
    val parts=data.credits.filter {
        it.deal in deals && it.document in payments &&
            (deals.getValue(it.deal).day>=first || payments.getValue(it.document).revision.day>=first)
    }
    val newDeals=deals.values.filter {it.day>=first}
    val paid=payments.values.filter {it.revision.day>=first}
    fun numbers(prefix:String,dates:Map<String,String>,ids:List<String>):Map<String,String> =
        ids.distinct().sortedWith(compareBy<String> {dates.getValue(it)}.thenBy {it})
            .mapIndexed {i,id->id to prefix+(i+1)}.toMap()
    val dealNo=numbers("С",deals.mapValues {it.value.day},newDeals.map {it.id}+
        before.due.map {it.document}+closing.due.map {it.document}+parts.map {it.deal})
    val payNo=numbers("П",payments.mapValues {it.value.revision.day},paid.map {it.revision.document}+
        before.advances.map {it.document}+closing.advances.map {it.document}+parts.map {it.document})

    val columns=listOf("Дата","Статья","Сумма, ₽","Документ")
    fun row(day:String,title:String,cents:Long,ref:String="")=
        listOf(day,title,display(cents).replace(',','.'),ref)
    val sheets=mutableListOf<TableData>()
    fun add(name:String,rows:List<List<String>>) {
        if(rows.isNotEmpty()) sheets.add(TableData(name,columns,
            rows.sortedWith(compareBy<List<String>> {it[0]}.thenBy {it[3].length}.thenBy {it[3]})))
    }
    fun amount(rows:List<Figure>)=requireNotNull(rows.sumKnown())
    val billed=newDeals.fold(0L) {sum,d->Math.addExact(sum,dealTotal(d))}
    val received=paid.fold(0L) {sum,p->Math.addExact(sum,p.amount)}
    val allocated=parts.fold(0L) {sum,c->Math.addExact(sum,c.amount)}
    val debt=amount(closing.due)
    val free=amount(closing.advances)
    val openingDebt=amount(before.due)
    val openingFree=amount(before.advances)
    if(Math.subtractExact(Math.addExact(openingDebt,billed),allocated)!=debt ||
        Math.subtractExact(Math.addExact(openingFree,received),allocated)!=free)
        throw ImportIssue("Не сходятся суммы расчётов. Проверьте распределение платежей.")
    val title=first+" — "+last+" · Расчёты с покупателем · ₽"
    sheets.add(TableData("Итоги",columns,listOf(
        listOf(last,title,"",""),
        row(first,"Остаток к оплате на начало",openingDebt),
        row(first,"Свободный аванс на начало",openingFree),
        row(last,"Оформлено сделок за период",billed),
        row(last,"Получено за период",received),
        row(last,"Зачтено по сделкам",allocated),
        row(last,"Остаток к оплате на конец",debt),
        row(last,"Свободный аванс на конец",free))))
    fun balances(name:String,c:CustomerClosing) {
        add(name,c.due.map {row(it.day,"Осталось по сделке",requireNotNull(it.value),dealNo.getValue(it.document))}+
            c.advances.map {row(it.day,"Свободно из платежа",requireNotNull(it.value),payNo.getValue(it.document))})
    }
    balances("На начало",before)
    add("Сделки периода",newDeals.map {d->
        val text=if(d.compensation>0) "Сделка · в том числе доставка "+rubles(d.compensation) else "Сделка"
        row(d.day,text,dealTotal(d),dealNo.getValue(d.id))
    })
    add("Платежи периода",paid.map {row(it.revision.day,"Платёж",it.amount,payNo.getValue(it.revision.document))})
    add("Распределение платежей",parts.map {part->
        val day=maxOf(deals.getValue(part.deal).day,payments.getValue(part.document).revision.day)
        row(day,"Обе записи существуют с этой даты",part.amount,
            payNo.getValue(part.document)+" · "+dealNo.getValue(part.deal))
    })
    balances("На конец",closing)
    // Keep legacy principal and repayments separate from current sales and advances.
    // No internal reference, counterparty or wallet name goes to the buyer.
    val prior=trade.book.wallets.filter {w->
        w.isTradeOpening && w.since<=last && w.checkPrincipal().let {it.customer && it.party==buyer}
    }.sortedWith(compareBy<Wallet> {it.since}.thenBy {it.id})
    if(prior.isNotEmpty()) {
        val transfers=trade.book.live.filter {it.revision.day<=last}.groupBy {it.wallet}
        val events=mutableListOf<List<String>>()
        var count=0
        for(w in prior) {
            val rows=transfers[w.id].orEmpty()
            val carried=rows.filter {it.revision.day<first}.fold(w.opening) {sum,r->Math.addExact(sum,r.amount)}
            if(carried==0L) continue
            val ref="Д"+(++count)
            events.add(if(w.since<first) row(first,"Долг на начало",carried,ref)
                else row(w.since,"Перенесён остаток",carried,ref))
            var left=carried
            for(r in rows.filter {it.revision.day>=first}.sortedBy {it.revision.day}) {
                left=Math.addExact(left,r.amount)
                events.add(row(r.revision.day,"Погашено",Math.negateExact(r.amount),ref))
            }
            require(left>=0)
            events.add(row(last,"Долг на конец",left,ref))
        }
        if(events.isNotEmpty()) {
            val summary=sheets.first()
            sheets[0]=summary.copy(rows=summary.rows.map {line->
                if(line[3]=="" && line[2]!="") line.toMutableList().apply {set(1,"Сделки · "+line[1])} else line
            })
            add("Отдельно · долги до переноса",events)
        }
    }
    return Snapshot(sheets)
}
