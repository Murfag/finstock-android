package io.finstock.pilot

// Recompute from the current immutable snapshot. An export request contains
// only the selection, never the figures or permission to write a file.
internal data class RevenueExport(
    override val first:String,override val last:String,override val method:String,
    override val returnClient:String,val clientName:String
):ReportExport {
    init {
        require(first<=last && method in methods)
        require(returnClient.isEmpty()==clientName.isEmpty())
    }
    override val section="Бизнес"
    override val filePrefix="Revenue"
    override val scope get()=clientName.ifEmpty {"Все покупатели"}
    override val order="По дате"
    override val sorting="В каждом разделе сначала ранние даты"
    override val contents="В файл попадут имена покупателей, суммы, даты и номера платежей и сделок. В прежних оплатах показана только доля выручки этого периода."
    override fun snapshot(a:Analytics):Snapshot {
        if(returnClient.isNotEmpty() && a.sales.historyClients.none {it.id==returnClient && it.name==clientName})
            throw ImportIssue("Покупатель изменился или недоступен. Выберите его заново.")
        val revenue=a.report(first,last,method,returnClient).revenue
        val check=a.sales.revenueCheck(first..last,returnClient,revenue)
        val amount=check.result
        if(!check.reconciled || amount==null || amount!=revenue.sumKnown())
            throw ImportIssue("Проверьте суммы и распределение платежей. Файл не создан.")
        val recognized=revenue.associateBy {it.document}
        val shares=a.sales.data.credits.mapNotNull {part->
            val sale=recognized[part.deal] ?: return@mapNotNull null
            val payment=a.sales.cash.getValue(part.document)
            Figure(payment.revision.day,"Сделка "+sale.document+" · признано "+dateLabel(sale.day),part.amount,part.document)
        }
        val tables=mutableListOf<TableData>()
        fun table(name:String,rows:List<Figure>) {
            if(rows.isEmpty()) return
            tables+=TableData(name,listOf("Дата","Статья","Сумма, ₽","Документ"),
                rows.sortedWith(compareBy<Figure> {it.day}.thenBy {it.document}.thenBy {it.title}).map {
                    listOf(it.day,it.title,display(requireNotNull(it.value)).replace(',','.'),it.document)
                })
        }
        val heading=first+" — "+last+" · "+scope+" · Сверка выручки · "+method
        val totals=listOf(
            "Получено за период" to check.received.sumKnown(),
            "Вычесть · пока вне выручки" to check.deferred.sumKnown(),
            "Добавить · из прежних оплат" to check.earlier.sumKnown(),
            "Выручка по оплатам" to amount,
            "Выручка по сделкам" to revenue.sumKnown()
        )
        tables+=TableData("Итоги",listOf("Дата","Статья","Сумма, ₽","Документ"),
            listOf(listOf(last,heading,"",""))+totals.map {(title,value)->
                listOf(last,title,display(requireNotNull(value)).replace(',','.'),"")
            })
        table("Платежи периода",check.received)
        table("Вне выручки",check.deferred)
        // The screen can show the original amount of an old payment. In an
        // exported period omit its other portions, even from descriptive text.
        val names=a.sales.historyClients.associate {it.id to it.name}
        table("Из прежних оплат",check.earlier.map {row->
            val party=a.sales.receipts.getValue(row.document).party
            row.copy(title=names.getValue(party)+" · учтённая часть")
        })
        val buyers=a.sales.data.deals.associate {it.id to it.customer}
        table("Признанные сделки",revenue.map {row->
            val party=buyers.getValue(row.document)
            row.copy(title=names.getValue(party))
        })
        table("Доли по сделкам",shares)
        return Snapshot(tables)
    }
}
