package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun AllocationEditor(state:Taxes,document:String,busy:Boolean,save:(AllocationReview)->Unit) {
    val tx=state.cash.getValue(document)
    val account=state.book.wallets.single {it.id==tx.wallet}
    val total=Math.negateExact(tx.amount)
    val before=remember(state,document) {state.payments.filter {it.document==document}.associate {it.bill to it.amount}}
    var values by remember {mutableStateOf(before.mapValues {display(it.value)})}
    var reason by remember {mutableStateOf("")}
    Text("Распределение платежа",style=MaterialTheme.typography.titleLarge)
    Text(dateLabel(tx.revision.day)+" · "+account.name+" · "+rubles(total)+" · № "+document.takeLast(8))
    Text("Расход в журнале останется прежним. Чтобы убрать долю, очистите поле или введите 0.")
    val bills=remember(state,tx) {state.latest.filter {it.business==tx.revision.business}}
    for(h in bills) {
        Field(values[h.id].orEmpty(),h.name+" · к "+dateLabel(h.due)) {values=values+(h.id to it)}
        Text(h.regime+" · № "+h.id.takeLast(8)+" · было "+rubles(before[h.id] ?: 0L))
    }
    val split=remember(values) {
        runCatching {
            val parts=values.filterValues {it.isNotBlank()}.mapValues {if(it.value.trim()=="0") 0L else minor(it.value)}
            require(parts.values.all {it>=0L})
            parts.filterValues {it>0L} to parts.values.fold(0L,Math::addExact)
        }.getOrNull()
    }
    val difference=split?.let {total-it.second}
    when {
        difference==null->Text("Проверьте суммы долей",color=MaterialTheme.colorScheme.error)
        difference>0->Text("Осталось распределить "+rubles(difference))
        difference<0->Text("Превышение суммы расхода "+rubles(-difference),color=MaterialTheme.colorScheme.error)
        split?.first==before->Text("Распределение не изменилось")
        else->Text("Распределено полностью · "+rubles(total))
    }
    Field(reason,"Причина исправления") {reason=it}
    if(reason.length>256) Text("Укажите причину в пределах 256 символов",color=MaterialTheme.colorScheme.error)
    val review=remember(split,reason,state) {
        if(split==null || difference!=0L || split.first==before || reason.isBlank() || reason.length>256) null
        else runCatching {state.allocationReview(document,split.first,reason)}.getOrNull()
    }
    if(review!=null) {
        Text("Проверьте изменения",style=MaterialTheme.typography.titleMedium)
        for(line in review.lines) {
            Text(line.bill.name+" · № "+line.bill.id.takeLast(8)+" · "+rubles(line.before)+" → "+rubles(line.after))
            Text(taxBalanceLabel(line.dueBefore)+" → "+taxBalanceLabel(line.dueAfter))
        }
    } else if(difference==0L && split?.first!=before && reason.isNotBlank() && reason.length<=256)
        Text("Не удалось пересчитать остатки. Проверьте суммы.",color=MaterialTheme.colorScheme.error)
    Button({review?.let(save)},enabled=!busy && review!=null) {Text("Сохранить распределение")}
    val revisions=remember(state,document) {
        state.allocationChanges.filter {it.document==document}.groupBy {it.version}
            .values.sortedByDescending {it.first().version}
    }
    if(revisions.isNotEmpty()) {
        HorizontalDivider()
        Text("Предыдущие распределения",style=MaterialTheme.typography.titleMedium)
        val history=remember(state) {state.history.associateBy {it.id to it.version}}
        ReportPage(revisions) {rows->
            val head=rows.first()
            Text("Правка "+head.version+" · "+dateLabel(head.changed)+" · "+head.reason)
            for(row in rows) {
                val bill=history.getValue(row.bill to row.billVersion)
                Text(bill.name+" · № "+bill.id.takeLast(8)+" · версия "+bill.version+
                    " · "+rubles(row.priorAmount)+" → "+rubles(row.nextAmount))
            }
        }
    }
}
