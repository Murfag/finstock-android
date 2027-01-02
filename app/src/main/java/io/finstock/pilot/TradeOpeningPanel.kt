package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.time.LocalDate

@Composable
internal fun OpeningEditor(db:PilotDb,state:TradeState,contact:Party,busy:Boolean,save:(suspend ()->Unit)->Unit) {
    key(state.book.wallets,state.book.balances,state.openingChanges) {
        TradeOpeningPanel(state,contact,busy,
            {entry->save {
                val key=entry.checkPrincipal()
                db.addTradeOpening(contact,key.customer,key.reference,entry.since,Math.abs(entry.opening),entry)
            }},
            {row->save {db.journal().commit(row)}},
            {review,reason->save {db.journal().correctTradeOpening(review,reason)}})
    }
}

@Composable
private fun TradeOpeningPanel(state:TradeState,party:Party,busy:Boolean,
    open:(Wallet)->Unit,pay:(Draft)->Unit,
    correct:(TradeOpeningChange,String)->Unit) {
    Text(party.name,style=MaterialTheme.typography.titleLarge)
    Text("Долги до переноса",style=MaterialTheme.typography.titleMedium)
    Text("Только для документов, которых нет в сделках, закупках и займах. Укажите остаток на конец дня. Погашение меняет деньги и долг. Прибыль, налоги и склад по прежней сделке здесь не рассчитываются.")
    val book=state.book
    val entries=book.wallets.filter {it.isTradeOpening && it.checkPrincipal().party==party.id}
    var selected by remember {mutableStateOf("")}
    var editing by remember {mutableStateOf("")}
    val chosen=entries.firstOrNull {it.id==editing}
    if(chosen!=null) {
        TradeCorrection(state,chosen,busy,{editing=""},correct)
        return
    }
    for(entry in entries) {
        val details=entry.checkPrincipal()
        val left=Math.abs(book.balances.getValue(entry.id))
        HorizontalDivider()
        Text((if(details.customer) "Мне должны" else "Я должен")+" · "+details.reference,style=MaterialTheme.typography.titleMedium)
        Text(dateLabel(entry.since)+" · "+display(Math.abs(entry.opening))+" ₽ · осталось "+display(left)+" ₽")
        for(r in book.live.filter {it.wallet==entry.id || it.target==entry.id}) {
            Text(dateLabel(r.revision.day)+" · погашено "+display(-r.amount)+" ₽")
        }
        val changes=state.openingChanges[entry.id].orEmpty()
        if(changes.isNotEmpty()) key(entry.id) {
            var history by remember {mutableStateOf(false)}
            TextButton({history=!history}) {Text(if(history) "Скрыть исправления" else "Исправления · "+changes.size)}
            if(history) for(row in changes.asReversed()) {
                val change=row.tradeAmounts(entry.since)
                Text(dateLabel(row.day)+" · "+display(change.from)+" → "+display(change.to)+" ₽")
                Text(row.note)
            }
        }
        if(entry.opening==0L) Text("Ошибочный остаток отменён")
        if(!entry.archived) TextButton({editing=entry.id;selected=""},enabled=!busy) {Text("Исправить сумму")}
        if(entry.archived) Text("Счёт в архиве")
        else if(left>0L) {
            TextButton({selected=if(selected==entry.id) "" else entry.id}) {
                Text(if(selected==entry.id) "Скрыть" else "Внести погашение")
            }
            if(selected==entry.id) key(entry.id) {
                val options=state.accounts
                val first=options.firstOrNull()
                if(first==null) Text("Нужен открытый рублёвый счёт.")
                else {
                    var account by remember {mutableStateOf<Wallet>(first)}
                    var date by remember {mutableStateOf(dateLabel(LocalDate.now().toString()))}
                    var amount by remember {mutableStateOf(display(left))}
                    Choice(if(details.customer) "Куда получено" else "Откуда оплачено",account,options,{it.name}) {account=it}
                    Field(date,"Дата после "+dateLabel(entry.since)) {date=it}
                    Field(amount,"Погашение, ₽") {amount=it}
                    val draft=runCatching {
                        val day=parseDate(date)
                        require(day>=account.since)
                        entry.tradePayment(account.id,day,minor(amount).also {require(it<=left)})
                    }.getOrNull()
                    if(draft==null) Text("Проверьте дату и сумму в пределах остатка.")
                    Button({pay(requireNotNull(draft))},enabled=!busy && draft!=null) {
                        Text(if(details.customer) "Записать получение" else "Записать оплату")
                    }
                }
            }
        }
    }
    HorizontalDivider()
    Text("Добавить остаток",style=MaterialTheme.typography.titleMedium)
    val roles=listOf(true,false).filter {if(it) party.customer else party.supplier}
    if(roles.isEmpty()) return
    var customer by remember {mutableStateOf(roles.first())}
    var ref by remember {mutableStateOf("")}
    var cutoff by remember {mutableStateOf(dateLabel(LocalDate.now().toString()))}
    var value by remember {mutableStateOf("")}
    Choice("Направление",customer,roles,{if(it) "Мне должен покупатель" else "Я должен поставщику или перевозчику"}) {customer=it}
    Field(ref,"Номер документа с годом · до 32 знаков") {ref=it}
    Field(cutoff,"На конец дня · ДД.ММ.ГГГГ") {cutoff=it}
    Field(value,"Остаток, ₽") {value=it}
    val proposed=runCatching {tradeOpening(party,customer,ref,parseDate(cutoff),minor(value),book.wallets)}.getOrNull()
    if(proposed==null) return
    if(book.wallets.any {it.id==proposed.id}) {
        Text("Такой долг в этой карточке уже есть. Сверьте номер документа.",color=MaterialTheme.colorScheme.error)
        return
    }
    var checked by remember(proposed) {mutableStateOf(false)}
    ToggleLabel("Сверено с документом. Этот долг ещё не учтён. "+proposed.name+" · "+display(Math.abs(proposed.opening))+" ₽",checked) {checked=it}
    Button({open(proposed)},enabled=checked && !busy) {Text("Записать остаток")}
}

@Composable
private fun TradeCorrection(state:TradeState,entry:Wallet,busy:Boolean,close:()->Unit,
    correct:(TradeOpeningChange,String)->Unit) {
    val key=entry.checkPrincipal()
    val old=Math.abs(entry.opening)
    val left=Math.abs(state.book.balances.getValue(entry.id))
    val paid=old-left
    val history=state.openingChanges[entry.id].orEmpty()
    Text((if(key.customer) "Мне должны" else "Я должен")+" · "+key.reference,style=MaterialTheme.typography.titleMedium)
    Text("На конец "+dateLabel(entry.since)+" · "+display(old)+" ₽")
    Text("Уже погашено · "+display(paid)+" ₽")
    var value by remember {mutableStateOf(display(old))}
    var reason by remember {mutableStateOf("")}
    Field(value,"Верная сумма на дату среза, ₽") {value=it}
    Field(reason,"Причина исправления") {reason=it}
    val amount=runCatching {if(value.isBlank()) null else moneyOrZero(value)}.getOrNull()
    val review=remember(state,amount) {
        amount?.let {runCatching {state.book.reviewTradeOpening(entry.id,it,history)}.getOrNull()}
    }
    when {
        amount==null -> Text("Укажите сумму в рублях.")
        amount<paid -> Text("Сумма меньше погашений. Сначала сверьте платежи в журнале.",color=MaterialTheme.colorScheme.error)
        amount==old -> Text(if(paid==0L) "Чтобы отменить ошибочный остаток, введите 0." else "Укажите новую сумму с учётом погашений.")
        review==null -> Text("Проверьте сумму и актуальность данных.",color=MaterialTheme.colorScheme.error)
        else -> {
            Text("Остаток долга · "+display(review.before)+" → "+display(review.after)+" ₽")
            Text("Отчёты изменятся с "+dateLabel(entry.since)+". Деньги, склад и записи платежей сохранятся.")
            if(amount==0L) Text("Первоначальная запись и основание отмены останутся в истории.")
            val valid=reason.trim().length in 1..256 && reason.trim().none {it.isISOControl()}
            var agreed by remember(review,reason) {mutableStateOf(false)}
            if(!valid) Text("Укажите причину в одной строке до 256 знаков.")
            ToggleLabel("Проверил исходный документ и погашения",agreed) {agreed=it}
            Button({correct(review,reason)},enabled=!busy && valid && agreed) {
                Text(if(amount==0L) "Отменить остаток" else "Сохранить исправление")
            }
        }
    }
    TextButton(close,enabled=!busy) {Text("Без изменений")}
}
