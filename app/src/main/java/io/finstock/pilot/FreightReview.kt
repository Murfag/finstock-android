package io.finstock.pilot

import java.math.BigDecimal
import java.math.RoundingMode

// Only accepted invoices at the cutoff. An advance for a future receipt stays
// in supplier advances. A split payment contributes only its freight share.
internal data class InboundFreight(
    val charges:List<Figure> = emptyList(),
    val applied:List<Figure> = emptyList(),
    val due:List<Figure> = emptyList(),
    val pendingWeight:List<Figure> = emptyList()
)

internal data class InvoiceCredit(val row:Posted,val link:TradeLink,val amount:Long,val shared:Boolean)

internal fun Analytics.invoiceCredits(bill:String,role:String,through:String):List<InvoiceCredit> {
    val trade=sales.trade.data
    val links=trade.links.associateBy {it.document}
    val entries=mutableListOf<InvoiceCredit>()
    fun include(document:String,share:Long?) {
        val payment=sales.cash.getValue(document)
        if(through.isNotEmpty() && payment.revision.day>through) return
        val link=links.getValue(document)
        entries.add(InvoiceCredit(payment,link,share ?: link.creditRub(payment),share!=null))
    }
    for(link in trade.links) if(link.bill==bill && link.role==role) include(link.document,null)
    for(part in trade.shares) if(part.bill==bill && part.role==role) include(part.document,part.amount)
    return entries.sortedBy {it.row.revision.day}
}

// Rates are display-only. Stock value always comes from the allocated cents.
internal fun Invoice.freightBasis():String {
    if(lines.isEmpty() || lines.any {it.kg.isBlank() || it.shipping==null})
        return "Для распределения доставки укажите массу каждой строки закупки."
    val weight=lines.fold(BigDecimal.ZERO) {kg,line->kg+number(line.kg)}
    if(weight.signum()<=0) return "Масса не указана"
    val perKg=BigDecimal.valueOf(header.freight,2).divide(weight,2,RoundingMode.HALF_UP)
    return "Масса · "+weight.label()+" кг · доставка "+perKg.toPlainString().replace('.',',')+" ₽/кг"
}

internal fun PurchaseLine.landedRate():String? {
    val extra=shipping ?: return null
    if(kg.isBlank()) return null
    val weight=number(kg)
    if(weight.signum()<=0) return null
    val amount=BigDecimal.valueOf(total,2)+BigDecimal.valueOf(extra,2)
    return amount.divide(weight,2,RoundingMode.HALF_UP).toPlainString().replace('.',',')+" ₽/кг"
}
