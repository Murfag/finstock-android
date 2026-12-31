package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun IssueResume(saved:IssueDraft?,damaged:Boolean,book:Stock,busy:Boolean,
                         resume:(IssueDraft)->Unit,discard:()->Unit) {
    if(saved==null && !damaged) return
    var confirm by remember(saved) {mutableStateOf(false)}
    if(saved!=null) {
        val done=remember(book,saved.action) {book.moves.any {it.action==saved.action}}
        val place=book.places.find {it.id==saved.place}?.name ?: "Нет склада"
        val product=book.catalog.variants.find {it.id==saved.variant}?.name ?: "Нет позиции"
        Text("Черновик выбытия",style=MaterialTheme.typography.titleMedium)
        Text(place+" · "+product+" · "+saved.reason+" · строк "+saved.lines.size)
        if(done) Text("Это выбытие уже записано. Повторное проведение недоступно.")
        else TextButton({resume(saved)},enabled=!busy) {Text("Продолжить выбытие")}
    } else Text("Черновик выбытия не читается. Склад доступен.",color=MaterialTheme.colorScheme.error)
    TextButton({confirm=true},enabled=!busy) {Text("Удалить черновик выбытия")}
    if(confirm) AlertDialog(onDismissRequest={confirm=false},
        title={Text("Удалить черновик выбытия?")},
        text={Text("Поля черновика будут удалены с этого телефона. Движения и остатки сохранятся.")},
        confirmButton={TextButton({confirm=false;discard()},enabled=!busy) {Text("Удалить черновик")}},
        dismissButton={TextButton({confirm=false}) {Text("Отмена")}})
    HorizontalDivider()
}

@Composable
internal fun IssueEditor(book:Stock,draft:IssueDraft,busy:Boolean,canSave:Boolean,
                         edit:(IssueDraft)->Unit,save:()->Unit,post:(Boolean)->Unit) {
    val site=book.places.find {it.id==draft.place && !it.archived}
    val product=book.catalog.variants.find {it.id==draft.variant}
    if(site==null || product==null) {
        Text("Нет исходного склада или позиции. Вернитесь к списку и проверьте справочники.")
        Text(draft.day+" · "+draft.reason+" · "+draft.reference)
        for(line in draft.lines) Text(line.item.take(8)+" · "+line.amount)
        return
    }
    val type=book.catalog.typeOf(product)
    val unit=book.catalog.units.first {it.symbol==type.unit}
    val latest=remember(book,draft.action) {draft.latest(book)}
    val items=remember(book) {book.items.associateBy {it.id}}
    val date=runCatching {parseDate(draft.day)}.getOrNull()
    val partial=if(draft.reason==SHIP) type.partialSale else type.partialUse
    var approved by remember(draft,book) {mutableStateOf(false)}
    var valid=date!=null
    var remainder=false
    Text(site.name+" · "+product.name,style=MaterialTheme.typography.titleMedium)
    Text(book.label(product))
    Choice("Действие",draft.reason,listOf(SHIP,USE),{it}) {reason->
        if(reason!=draft.reason) edit(draft.copy(reason=reason,lines=draft.lines.map {it.copy(amount=it.available)}))
    }
    Text("Только складское движение. Деньги и прибыль не меняются.")
    Field(draft.day,"Дата движения") {edit(draft.copy(day=it))}
    if(date==null) Text("Введите дату в формате ДД.ММ.ГГГГ",color=MaterialTheme.colorScheme.error)
    Field(draft.reference,"Основание или номер документа") {edit(draft.copy(reference=it))}
    for((index,line) in draft.lines.withIndex()) key(line.item) {
        fun replace(next:IssueLine) {
            edit(draft.copy(lines=draft.lines.toMutableList().also {it[index]=next}))
        }
        val current=latest[line.item]
        val fresh=line.matches(current)
        val name="№ "+line.item.take(8)
        HorizontalDivider()
        if(!fresh) {
            valid=false
            Text(name+" · выбрано "+line.amount+" "+unit.symbol)
            if(current==null || number(current.after).signum()<=0)
                Text("Позиция недоступна или уже выбыла",color=MaterialTheme.colorScheme.error)
            else {
                val now=number(current.after).label()
                Text("Было "+line.available+" · сейчас "+now+" "+unit.symbol+" · "+dateLabel(current.day),
                    color=MaterialTheme.colorScheme.error)
                TextButton({replace(IssueLine(line.item,current.id,now,if(partial) line.amount else now))},
                    enabled=!busy) {Text("Принять остаток · "+name)}
            }
        } else {
            val quantity=number(line.available)
            val label=name+" · доступно "+line.available+" "+type.unit
            if(partial) Field(line.amount,label) {replace(line.copy(amount=it))}
            else Text(label+" · целиком")
            val amount=runCatching {unit.read(line.amount)}.getOrNull()
            if(amount==null || amount.signum()<=0 || amount>quantity ||
                (!partial && amount.compareTo(quantity)!=0)) {
                valid=false
                Text("Проверьте количество и точность в "+unit.symbol,color=MaterialTheme.colorScheme.error)
            }
            if(date!=null && current!=null && current.day>date) {
                valid=false
                Text("Последнее движение "+dateLabel(current.day)+". Укажите эту дату или более позднюю.",
                    color=MaterialTheme.colorScheme.error)
            }
            if(draft.reason==SHIP && !partial && quantity<number(items.getValue(line.item).initial))
                remainder=true
        }
        if(draft.lines.size>1) TextButton({
            edit(draft.copy(lines=draft.lines.filterNot {it.item==line.item}))
        },enabled=!busy) {Text("Убрать из выбытия · "+name)}
    }
    if(remainder) ToggleLabel("Разрешаю отгрузить выбранный остаток целиком",approved) {approved=it}
    Button({post(approved)},enabled=!busy && valid && (!remainder || approved)) {Text("Провести со склада")}
    if(canSave) {
        OutlinedButton(save,enabled=!busy) {Text("Сохранить черновик и выйти")}
        Text("Черновик останется на этом телефоне без списания. Кнопка «Назад» не сохраняет изменения.")
    } else Text("Есть другой черновик. Чтобы сохранить новый, завершите или удалите прежний.")
}
