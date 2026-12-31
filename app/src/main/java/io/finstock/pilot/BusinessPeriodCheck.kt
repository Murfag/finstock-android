package io.finstock.pilot

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Keep the audit output safe to read aloud or copy into a test protocol.
// Source and restored models live only for the duration of the rehearsal.
internal data class BusinessPeriodCheck(
    val windows:Int,val recognized:Int,val pending:Int,val unvalued:Int,
    val reportUs:Long,val relatedUs:Long
) {
    fun summary()=listOf(
        "Сверка до и после восстановления · интервалов "+windows,
        "В выборке · признано сделок "+recognized+" · ожидают оплаты на конец своего интервала "+pending,
        "Интервалов без полной оценки чистой прибыли · "+unvalued,
        "Совпали прибыль, склад, время работы, долги, авансы и налоговые позиции.",
        "Исходный профиль, суммарно · отчёты "+reportUs+" мкс · рабочее время и расчёты с контрагентами и по налогам "+relatedUs+" мкс",
        "Замеры не включают чтение базы, формирование копии и показ экранов."
    ).joinToString("\n")
}

// Compare recognition with deal status, independent of the exported figures.
// A payment in February must not retroactively turn January delivery into profit.
internal fun Analytics.explainsPeriod(range:ClosedRange<String>,result:PeriodResult):Boolean {
    val recognized=mutableMapOf<String,String>()
    val pending=mutableMapOf<String,String>()
    for((id,deal) in results) {
        val delivered=deal.fulfilled ?: continue
        val paid=deal.recognized
        if(delivered>range.endInclusive) continue
        if(paid==null || paid>range.endInclusive) {
            if(delivered in range) pending[id]=delivered
        } else if(paid in range) recognized[id]=paid
    }
    fun matches(rows:List<Figure>,dates:Map<String,String>)=
        rows.size==dates.size && rows.associate {it.document to it.day}==dates
    if(!matches(result.earned,recognized) || !matches(result.revenue,recognized) ||
        !matches(result.expected,pending)) return false
    if(result.revenue.any {it.value!=results.getValue(it.document).total}) return false
    val taxRows=tax.latest.filter {it.business && it.end in range}
    if(result.taxes.size!=taxRows.size ||
        result.taxes.associate {it.document to (it.day to it.value)}!=taxRows.associate {it.id to (it.end to it.total)}) return false
    return result.breakdown(false).sumKnown()==result.before &&
        result.breakdown(true).sumKnown()==result.net &&
        result.breakdown(true,true).sumKnown()==result.personal
}

internal suspend fun Analytics.checkBusinessPeriods(restored:Analytics,first:String,last:String,method:String):BusinessPeriodCheck {
    val windows=checkWindows(first,last)
    var recognized=0
    var pending=0
    var unvalued=0
    var reports=0L
    var related=0L
    for(range in windows) {
        currentCoroutineContext().ensureActive()
        val start=range.start
        val end=range.endInclusive
        fun confirm(same:Boolean,section:String) {
            if(!same) throw ImportIssue("Проверьте раздел «"+section+"» с "+dateLabel(start)+" по "+
                dateLabel(end)+". Расхождение в пробной сверке. Журнал не изменён.")
        }
        val tick=System.nanoTime()
        val source=report(start,end,method)
        reports+=System.nanoTime()-tick
        confirm(explainsPeriod(range,source),"Состав прибыли")
        val begin=System.nanoTime()
        val work=periodWork(start,end,source)
        val customers=customerClosing(end)
        val suppliers=supplierClosing(end)
        val carriers=carrierClosing(end)
        val taxes=tax.positions(start,end)
        related+=System.nanoTime()-begin
        currentCoroutineContext().ensureActive()
        val copy=restored.report(start,end,method)
        confirm(source.inventory==copy.inventory,"Остатки на складе")
        confirm(source==copy,"Результат деятельности")
        confirm(work==restored.periodWork(start,end,copy),"Рабочее время")
        confirm(customers==restored.customerClosing(end),"Покупатели")
        confirm(suppliers==restored.supplierClosing(end),"Поставщики и доставка")
        confirm(carriers==restored.carrierClosing(end),"Перевозчики")
        confirm(taxes==restored.tax.positions(start,end),"Налоги")
        recognized+=source.earned.size
        pending+=source.expected.size
        if(source.net==null) unvalued++
    }
    return BusinessPeriodCheck(windows.size,recognized,pending,unvalued,reports/1000,related/1000)
}
