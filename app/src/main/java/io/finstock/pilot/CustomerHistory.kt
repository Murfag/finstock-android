package io.finstock.pilot

internal fun historyRange(year:String,from:String,to:String):ClosedRange<String> {
    if(from.isBlank() && to.isBlank()) {
        if(year.isBlank()) return "0001-01-01".."9999-12-31"
        require(year.matches(Regex("[0-9]{4}")) && year!="0000")
        return "$year-01-01".."$year-12-31"
    }
    val start=if(from.isBlank()) "0001-01-01" else parseDate(from)
    val end=if(to.isBlank()) "9999-12-31" else parseDate(to)
    require(start<=end)
    return start..end
}

internal data class CustomerHistory(
    val figures:ClientFigures,val work:List<WorkLog>,val reminders:List<DueNotice>,
    val orders:List<CustomerOrder>,val deals:List<Deal>,val credits:Map<String,List<Credit>>
)

internal fun SalesState.historyFor(client:String,period:ClosedRange<String>):CustomerHistory {
    val agreements=data.deals.filter {it.customer==client}
    val ids=agreements.mapTo(mutableSetOf()) {it.id}
    val visible=agreements.filter {it.day<=period.endInclusive}.mapTo(mutableSetOf()) {it.id}
    val figures=customerActivity(period,client,emptyList()).single().figures
    return CustomerHistory(figures,
        shop.times.filter {it.reference in ids && it.day in period}.sortedByDescending {it.day},
        data.notices.filter {!it.closed && it.deal in ids}.sortedBy {it.due},
        data.orders.filter {it.customer==client && it.day in period},
        agreements.filter {it.day in period},
        data.credits.filter {it.deal in visible && cash.getValue(it.document).revision.day in period}
            .groupBy {it.document})
}
