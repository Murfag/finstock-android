package io.finstock.pilot

// The invoice is in RUB. Its credit is agreed with the supplier and does
// not revalue the original currency balance or rewrite historic FX costs.
internal fun SettlementInput.debit(w:Wallet):Long {
    require(w.id==wallet && amount>0)
    if(w.currency=="RUB") {
        require(foreign==null)
        return amount
    }
    require(role in listOf("Товар","Доставка",SUPPLIER_CASH))
    return requireNotNull(foreign).also {require(it>0L)}
}
internal fun SettlementInput.settledRub()=if(foreign==null) null else amount
internal fun TradeLink.creditRub(p:Posted):Long {
    require(p.revision.document==document && p.amount<0L)
    return settledRub ?: Math.negateExact(p.amount)
}

internal fun TradeLink.describePayment(p:Posted,book:Ledger):String {
    val w=book.wallets.single {it.id==p.wallet}
    return w.name+" · "+display(Math.negateExact(p.amount))+" "+w.currency+
        (if(settledRub==null) "" else " · зачтено "+rubles(settledRub))
}

internal fun supplierRate(rub:String,paid:String,unit:String):String?=runCatching {
    val ratio=minor(rub).toBigDecimal().divide(minor(paid).toBigDecimal(),8,java.math.RoundingMode.HALF_UP)
    "1 "+unit+" ≈ "+ratio.label()+" ₽"
}.getOrNull()
