package io.finstock.pilot

import java.time.LocalDate

// The manual cutover record is a source document, distinct from the pm-
// and note- archives. Each correction adds a row under the same document.
internal const val TRADE_CHANGE_SOURCE="trade-opening/"
internal const val TRADE_CHANGE_TYPE="Исправление начального долга"

data class TradeOpeningChange(
    val original:Wallet,val amount:Long,val payments:List<Posted>,val previous:List<SourceRow>
) {
    val start get()=Math.abs(original.opening)
    val paid get()=payments.fold(0L) {sum,r->Math.subtractExact(sum,r.amount)}
    val before get()=Math.subtractExact(start,paid)
    val after get()=Math.subtractExact(amount,paid)
    val updated get()=original.copy(opening=if(original.checkPrincipal().customer) amount else -amount)
    internal fun record(reason:String):SourceRow {
        val clean=reason.trim()
        require(clean.length in 1..256 && clean.none {it.isISOControl()})
        return SourceRow(TRADE_CHANGE_SOURCE+original.id,previous.size+1,LocalDate.now().toString(),
            TRADE_CHANGE_TYPE,original.since+"|"+start+"|"+amount,clean)
    }
}

internal fun Ledger.reviewTradeOpening(id:String,amount:Long,previous:List<SourceRow>):TradeOpeningChange {
    val original=wallets.single {it.id==id}
    original.checkPrincipal()
    require(!original.archived && amount in 0L..99999999999999L && amount!=Math.abs(original.opening))
    val payments=live.filter {it.wallet==id || it.target==id}
    return TradeOpeningChange(original,amount,payments,previous).also {
        require(it.after>=0L && it.before==Math.abs(balances.getValue(id)))
    }
}

internal data class TradeAmountChange(val from:Long,val to:Long)
internal fun SourceRow.tradeAmounts(cutoff:String):TradeAmountChange {
    require(type==TRADE_CHANGE_TYPE && LocalDate.parse(day).toString()==day)
    require(note.length in 1..256 && note==note.trim() && note.none {it.isISOControl()})
    val parts=raw.split('|')
    require(parts.size==3 && parts.first()==cutoff)
    fun amount(text:String)=text.toLong().also {require(it.toString()==text && it in 0L..99999999999999L)}
    return TradeAmountChange(amount(parts[1]),amount(parts[2])).also {require(it.from!=it.to)}
}

internal fun List<SourceRow>.verifyTradeChanges(wallets:Map<String,Wallet>) {
    val groups=filter {it.source.startsWith(TRADE_CHANGE_SOURCE) || it.type==TRADE_CHANGE_TYPE}
        .groupBy {it.source}
    for((source,rows) in groups) {
        require(source.startsWith(TRADE_CHANGE_SOURCE))
        val wallet=wallets.getValue(source.removePrefix(TRADE_CHANGE_SOURCE))
        wallet.checkPrincipal()
        var amount:Long?=null
        for((i,row) in rows.withIndex()) {
            require(row.line==i+1)
            val edit=row.tradeAmounts(wallet.since)
            require(if(i==0) edit.from>0L else amount==edit.from)
            amount=edit.to
        }
        require(amount==Math.abs(wallet.opening))
    }
    for(w in wallets.values) if(w.isTradeOpening && w.opening==0L)
        require(TRADE_CHANGE_SOURCE+w.id in groups)
}
