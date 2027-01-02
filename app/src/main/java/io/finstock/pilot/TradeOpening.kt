package io.finstock.pilot

import androidx.room.withTransaction
import java.time.LocalDate
import java.util.Locale

// Noncash ledger. Older readers reject a nonzero opening instead of
// treating this receivable as spendable money.
private const val TRADE_PREFIX="loan-@trade/"
internal val Wallet.isTradeOpening get()=id.startsWith(TRADE_PREFIX)

internal data class TradeKey(val party:String,val customer:Boolean,val reference:String) {
    val id get()=TRADE_PREFIX+(if(customer) "C" else "S")+party.length+":"+party+reference
    init {
        require(party.isNotBlank() && reference.length in 1..32 && reference==normalize(reference))
        require(reference.none {it.isISOControl()})
    }
    companion object {
        fun normalize(text:String)=text.trim().replace(Regex("\\s+")," ").uppercase(Locale.ROOT)
        fun parse(id:String):TradeKey {
            require(id.startsWith(TRADE_PREFIX))
            val tail=id.removePrefix(TRADE_PREFIX)
            val size=tail.substringBefore(':').drop(1).toInt()
            val value=tail.substringAfter(':')
            val key=TradeKey(value.take(size),tail.first()=='C',value.drop(size))
            require(key.id==id)
            return key
        }
    }
}

internal fun tradeOpening(party:Party,customer:Boolean,reference:String,day:String,amount:Long,
                          existing:List<Wallet> = emptyList()):Wallet {
    require(if(customer) party.customer else party.supplier)
    require(amount in 1..99999999999999L && LocalDate.parse(day).toString()==day)
    val key=TradeKey(party.id,customer,TradeKey.normalize(reference))
    // The ledger requires unique labels across every wallet. The business key
    // stays the same even when another contact has the same name and invoice.
    val prefix=if(customer) "Мне · " else "Я · "
    val names=java.util.TreeSet(String.CASE_INSENSITIVE_ORDER)
    for(w in existing) names.add(w.name)
    var index=1
    var label:String
    do {
        val tail=" · "+key.reference+if(index==1) "" else " · №"+index
        label=prefix+party.name.take(minOf(32,80-prefix.length-tail.length))+tail
        index++
    } while(label in names)
    return Wallet(key.id,label,"RUB",if(customer) amount else -amount,day,business=true,type="Другое")
}

internal fun Wallet.checkPrincipal():TradeKey {
    val key=TradeKey.parse(id)
    require(type=="Другое" && business && currency=="RUB" && openingRub==null)
    require(if(key.customer) opening in 0L..99999999999999L else opening in -99999999999999L..0L)
    return key
}

internal suspend fun PilotDb.addTradeOpening(party:Party,customer:Boolean,reference:String,day:String,amount:Long,expected:Wallet?=null)=withTransaction {
    check(tradeDao().parties().single {it.id==party.id}==party)
    val journal=journal()
    val wallets=journal.wallets()
    val entry=tradeOpening(party,customer,reference,day,amount,wallets)
    check(wallets.none {it.id==entry.id} && (expected==null || entry==expected))
    journal.addWallet(entry)
    entry
}

internal fun Wallet.tradePayment(money:String,day:String,amount:Long):Draft {
    val key=checkPrincipal()
    require(!archived && opening!=0L && day>since && LocalDate.parse(day).toString()==day && amount>0)
    return Draft(kind=2,day=day,wallet=if(key.customer) id else money,target=if(key.customer) money else id,
        amount=display(amount),business=true,title="Погашение · "+key.reference)
}

internal fun List<WalletPeriod>.tradeDues(customer:Boolean,party:String=""):List<Figure> = mapNotNull {p->
    val w=p.wallet
    if(!w.isTradeOpening || p.end.quantity==0L) return@mapNotNull null
    val key=w.checkPrincipal()
    if(key.customer!=customer || (party.isNotEmpty() && key.party!=party)) return@mapNotNull null
    Figure(p.day,w.name,if(customer) p.end.quantity else Math.negateExact(p.end.quantity),settlement=w.id)
}
