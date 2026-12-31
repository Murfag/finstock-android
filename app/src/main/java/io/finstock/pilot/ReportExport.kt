package io.finstock.pilot

// User selections survive a trip to the picker in this activity.
// No file access or consent is part of the selection.
internal sealed interface ReportExport {
    val first:String
    val last:String
    val method:String
    val order:String
    val returnClient:String
    val scope:String
    val section:String
    val filePrefix:String
    val sorting:String
    val contents:String
    fun snapshot(a:Analytics):Snapshot
}

internal val cashSections=listOf("Расходы","Поступления","Свои переводы · отправлено","Свои переводы · получено")

internal data class CashExport(
    override val first:String,override val last:String,override val method:String,
    val filter:CashSelection,val accountName:String,val group:String,
    override val order:String,override val returnClient:String=""
):ReportExport {
    init {require(filter.account.isEmpty()==accountName.isEmpty())}
    override val section="Деньги"
    override val filePrefix="Cash"
    override val scope get()=listOfNotNull(accountName.ifEmpty {"Все счета"},filter.purpose.label,
        filter.tag.label,filter.branch?.label,"Группировка · "+group).joinToString(" · ")
    override val sorting get()="Сортировка групп · "+order
    override val contents get()="Отбор действует на движения. В файл попадут полные остатки выбранных счетов, включая личные суммы и суммы ИП. В переводах видны названия обоих счетов."
    override fun snapshot(a:Analytics)=cashStatement(a.book,this)
    val heading get()=first+" — "+last+" · "+scope+" · "+order+" · Оценка запасов · "+method+
        " · Остатки по всем операциям счёта"+
        if(group=="Метка") " · Метки могут пересекаться. Итоги по операциям." else ""
}

internal fun cashStatement(book:Ledger,request:CashExport):Snapshot {
    request.filter.branch?.let {node->
        val category=book.categories.firstOrNull {it.id==node.id}
        if(category?.kind!=node.kind || Directory(book.categories).path(node.id)!=node.path)
            throw ImportIssue("Категория изменилась. Вернитесь в отчёт и выберите ветку заново.")
    }
    val view=request.filter.applyTo(book.walletPeriods(request.first..request.last),request.group)
    if(view.balances.isEmpty() || (request.filter.account.isNotEmpty() &&
        view.balances.single().name!=request.accountName))
        throw ImportIssue("Счёт изменился или недоступен. Откройте отчёт заново.")
    val tables=mutableListOf<TableData>()
    val day=request.last
    fun table(name:String,rows:List<Figure>,heading:Boolean=false) {
        if(rows.isEmpty()) return
        tables+=TableData(name,listOf("Дата","Статья","Сумма, ₽","Документ"),rows.mapIndexed {i,line->
            val amount=if(heading && i==0) "" else line.value?.let {display(it).replace(',','.')} ?: "Нет полной оценки"
            listOf(line.day,line.title,amount,line.document)
        })
    }
    // One posting may appear under several tags. Aggregate raw legs once,
    // keep debit/credit apart and show commissions under expenses.
    val totals=buildList {
        add(Figure(day,request.heading,null))
        for((kind,label) in cashSections.withIndex()) {
            add(Figure(day,label,view.sections[kind].orEmpty().sumKnown()))
        }
    }
    table("Итоги",totals,true)
    table("Остатки по счетам",view.balances.flatMap {w->
        val opening=Figure(maxOf(request.first,w.wallet.since),
            "До операций · "+w.name+" · "+display(w.start.quantity)+" "+w.wallet.currency,w.start.rub)
        val closing=w.balance()
        listOf(opening,closing.copy(title="На конец · "+closing.title))
    })
    table("Движения по счетам",view.balances.flatMap {w->
        view.movements.getValue(w.wallet.id).map {it.signed()}
    })
    table("По группам",cashSections.flatMapIndexed {kind,label->
        chartTotals(view.groups[kind].orEmpty(),request.order).map {
            Figure(day,label+" · "+it.name,it.value)
        }
    })
    return Snapshot(tables)
}
