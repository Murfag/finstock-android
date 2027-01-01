package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun PmReconciliationPanel(form:MigrationForm,trial:MigrationTrial,
                                   recheck:()->Unit,show:(PmReviewGroup)->Unit) {
    val groups=trial.reconciliation
    var open by remember {mutableStateOf(false)}
    val count=remember(groups) {groups.flatMap {it.lines}.distinct().size}
    OutlinedButton({open=!open}) {Text("Сверка движений · "+count)}
    if(!open) return
    Text("Группы по займам и остальным спорным операциям. Выбор меняет пробную ведомость. Рабочий журнал сохраняется до подтверждения переноса.")
    val ready=groups.filter {it.kind==PmReviewKind.COMPLETE && !it.included}
    if(ready.isNotEmpty()) OutlinedButton({
        form.loans=form.loans+ready.mapNotNull {it.debt}
        recheck()
    },enabled=!form.pendingRub) {Text("Проверить все полные цепочки · "+ready.size)}
    val choices=groups.map {it.kind}.distinct().sortedBy {it.ordinal}
    var chosen by remember(choices) {mutableStateOf(choices.first())}
    for(kind in choices) {
        val n=groups.filter {it.kind==kind}.flatMap {it.lines}.distinct().size
        TextButton({chosen=kind}) {Text(kind.title+" · "+n)}
    }
    Text(chosen.title,style=MaterialTheme.typography.titleMedium)
    key(chosen,trial.cutoff) {
        ReportPage(groups.filter {it.kind==chosen}) {group->
            HorizontalDivider()
            Text(group.title+" · операций "+group.lines.size)
            Text(group.detail)
            if(group.missing.isNotEmpty()) Text("Нет исходной операции для связей · "+group.missing.joinToString())
            for((line,problem) in group.problems.entries.take(5)) Text("№ "+line+" · "+problem)
            if(group.problems.size>5) Text("Всего замечаний по строкам · "+group.problems.size)
            if(group.steps.isNotEmpty()) key(group.debt) {
                var expanded by remember(group) {mutableStateOf(false)}
                TextButton({expanded=!expanded}) {
                    Text(if(expanded) "Скрыть остатки по шагам" else "Остаток после каждой операции")
                }
                if(expanded) {
                    Text("Время по настройкам переноса. При совпадении времени сначала идёт меньший номер строки.")
                    if(group.missing.isNotEmpty()) Text("Расчёт только по имеющимся операциям. Сравните остаток с независимой записью.",
                        color=MaterialTheme.colorScheme.error)
                    ReportPage(group.steps) {step->
                        Text(step.heading(),style=MaterialTheme.typography.titleSmall)
                        Text(step.change())
                    }
                }
            }
            val line=group.debt
            if(line!=null && group.kind==PmReviewKind.COMPLETE) {
                TextButton({
                    form.loans=if(group.included) form.loans-line else form.loans+line
                    recheck()
                },enabled=!form.pendingRub) {Text(if(group.included) "Убрать из пробы" else "Добавить в пробу")}
            }
            val gap=group.check
            if(gap!=null) key(gap) {
                if(gap.debt in form.confirmedGaps) {
                    Text("Выбраны только имеющиеся операции. Пропущенные связи останутся в архиве.")
                    TextButton({form.clearGap(gap.debt);recheck()},enabled=!form.pendingRub) {Text("Отменить выбор по займу")}
                } else {
                    var amount by remember {mutableStateOf("")}
                    var confirmed by remember {mutableStateOf(false)}
                    Text("Показан итог имеющихся операций. Проверьте его на "+dateLabel(gap.day)+" по независимому источнику.")
                    Field(amount,if(gap.lent) "Вам должны, ₽" else "Вы должны, ₽") {amount=it;confirmed=false}
                    if(amount.isNotBlank() && !gap.matches(amount)) Text("Остаток не совпал. Не включайте заём в расчёт.")
                    ToggleLabel("Подтверждаю, что по пропущенным связям не нужно добавлять движения",confirmed) {confirmed=it}
                    OutlinedButton({
                        form.confirmGap(gap,amount,confirmed)
                        recheck()
                    },enabled=confirmed && gap.matches(amount) && !form.pendingRub) {Text("Включить проверенные движения в пробу")}
                }
            }
            TextButton({open=false;show(group)}) {Text("Показать строки группы")}
        }
    }
}
