package io.finstock.pilot

// Bind confirmation to the edited wallet and the revisions whose values
// would change. No nominal movements or historical revisions are rewritten.
data class OpeningReview(
    val original:Wallet,val proposed:Wallet,
    val actions:List<String>,val lines:List<String>
)

class OpeningReviewChanged:IllegalStateException()

internal fun reviewOpening(wallets:List<Wallet>,rows:List<Posted>,original:Wallet,proposed:Wallet):OpeningReview {
    require(original.id==proposed.id && original.currency!="RUB" && original.opening>0)
    require(proposed.openingRub!=null && proposed.openingRub>0 && proposed.openingRub!=original.openingRub)
    val accounts=wallets.associateBy {it.id}
    require(accounts[original.id]==original)
    val before=Valuation(wallets,rows)
    val after=Valuation(wallets.map {if(it.id==original.id) proposed else it},rows)
    fun money(amount:Long?)=amount?.let {display(it)+" ₽"} ?: "неизвестно"
    fun delta(old:Long?,next:Long?)=money(old)+" → "+money(next)
    val actions=mutableListOf<String>()
    val lines=buildList {
        add(original.name+" · начальный остаток "+display(original.opening)+" "+original.currency)
        add("Стоимость остатка на начало · "+delta(original.openingRub,proposed.openingRub))
        if(original.name!=proposed.name) add("Новое название · "+proposed.name)
        if(original.archived!=proposed.archived) add(if(proposed.archived) "Счёт будет в архиве" else "Счёт вернётся из архива")
        add("Средняя стоимость по кошельку. Суммы в исходных валютах сохранятся. В расходах по переводу учитывается только комиссия.")
        for(account in wallets) {
            val from=before.state.getValue(account.id)
            val to=after.state.getValue(account.id)
            check(from.quantity==to.quantity)
            if(from.rub!=to.rub) add("На конец журнала · "+account.name+" · "+
                display(from.quantity)+" "+account.currency+" · "+delta(from.rub,to.rub))
        }
        for(row in rows) {
            val r=row.revision
            if(r.voided || row.amount>=0) continue
            val old=before.costs.getValue(r.document)
            val next=after.costs.getValue(r.document)
            if(old.rub==next.rub && old.fee==next.fee) continue
            actions.add(r.action)
            val wallet=accounts.getValue(row.wallet)
            val whenWhere=dateLabel(r.day)+" · "+(if(r.business) "ИП" else "Личное")+" · "+wallet.name
            val target=row.target?.let {accounts.getValue(it)}
            if(old.rub!=next.rub) {
                val label=if(target!=null) "Перевод на "+target.name
                    else "Расход · "+r.title.ifBlank {r.label}
                add(whenWhere+" · "+label+" · "+display(Math.negateExact(row.amount))+" "+wallet.currency+
                    " · "+delta(old.rub,next.rub))
            }
            if(old.fee!=next.fee) add(whenWhere+" · Комиссия · "+display(row.fee)+" "+wallet.currency+
                " · "+delta(old.fee,next.fee))
        }
        if(actions.isEmpty()) add("Стоимость проведённых операций не изменится.")
    }
    return OpeningReview(original,proposed,actions,lines)
}
