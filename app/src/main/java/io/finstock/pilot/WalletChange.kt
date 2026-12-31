package io.finstock.pilot

internal enum class WalletSide { SOURCE, TARGET }

internal data class WalletChange(val next:Draft,val description:String,val cleared:List<String>)

// Money entered for one currency must never silently become another currency.
// Switching to the current recipient swaps the two accounts, as in the short menu.
internal fun Draft.changeWallet(from:Wallet,to:Wallet?,side:WalletSide,selected:Wallet):WalletChange {
    val source=if(side==WalletSide.SOURCE) selected else from
    val destination=when {
        side==WalletSide.TARGET -> selected
        selected.id==to?.id -> from
        else -> to
    }
    val debitChanged=source.currency!=from.currency
    val pairChanged=kind==2 && (debitChanged || destination?.currency!=to?.currency)
    val clear=buildList {
        if(debitChanged) {
            if(amount.isNotBlank()) add("сумму")
            if(fee.isNotBlank()) add("комиссию")
            if(incomeRub.isNotBlank()) add("стоимость дохода в рублях")
        }
        if(pairChanged && from.currency!=to?.currency) {
            if(rate.isNotBlank()) add("курс")
            else if(received.isNotBlank()) add("сумму зачисления")
        }
    }
    val next=copy(wallet=source.id,target=destination?.id.orEmpty(),
        amount=if(debitChanged) "" else amount,fee=if(debitChanged) "" else fee,
        incomeRub=if(debitChanged) "" else incomeRub,
        rate=if(pairChanged) "" else rate,received=if(pairChanged) "" else received)
    val description=source.name+" ("+source.currency+")"+
        (destination?.let {" → "+it.name+" ("+it.currency+")"} ?: "")
    return WalletChange(next,description,clear)
}
