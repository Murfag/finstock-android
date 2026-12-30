package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
fun PlanScreen(book:Ledger,dao:Journal,close:()->Unit,show:(MoneyFilter)->Unit) {
    val scope=journalScope()
    val tree=Directory(book.categories)
    val today=LocalDate.now()
    val currencies=book.wallets.map { it.currency }.distinct()
    var edit by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf(currencies.first()) }
    var category by remember { mutableStateOf<String?>(null) }
    var purpose by remember { mutableStateOf<Boolean?>(null) }
    var start by remember { mutableStateOf("") }
    var end by remember { mutableStateOf("") }
    var id by remember { mutableStateOf("") }
    var active by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun run(action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try { action();error="";edit="" }
            catch (_:Exception) { error="Проверьте даты, сумму и отсутствие повторной привязки." }
            finally { busy=false }
        }
    }
    fun reset(mode:String) {
        id=UUID.randomUUID().toString()
        edit=mode
        name="";value="";category=null;purpose=null;error=""
        start=dateLabel(today.withDayOfMonth(1).toString())
        end=dateLabel(today.withDayOfMonth(today.lengthOfMonth()).toString())
    }
    fun back() {
        if(busy) return
        error=""
        if(edit.isNotEmpty()) edit="" else if(active.isNotEmpty()) active="" else close()
    }
    BackHandler { back() }
    Sheet {
        TextButton({back()}) { Text("Назад") }
        Text("Лимиты и цели",style=MaterialTheme.typography.headlineSmall)
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        val goal=book.plans.goals.find { it.id==active }
        if(edit.isNotEmpty()) {
            Field(name,"Название") { name=it }
            Field(value,"Сумма") { value=it }
            val editingGoal=book.plans.goals.any { it.id==id }
            if(!editingGoal) Choice("Валюта",unit,currencies,{it}) {unit=it}
            if(edit=="limit") {
                Field(start,"С · ДД.ММ.ГГГГ") {start=it}
                Field(end,"По · ДД.ММ.ГГГГ") {end=it}
                Choice("Категория",category,listOf(null)+book.categories.filter { it.kind==0 && tree.active(it.id) }.map { it.id },
                    {it?.let(tree::path) ?: "Все расходы"}) {category=it}
                Choice("Назначение",purpose,listOf(null,false,true),{when(it){true->"ИП";false->"Личное";else->"Все"}}) { purpose=it }
            } else if(!editingGoal) Field(start,"Любая дата месяца · ДД.ММ.ГГГГ") {start=it}
            else Text(start.takeLast(7)+" · "+unit)
            Button({run {
                if(edit=="limit") dao.saveLimit(SpendingLimit(id,name.trim(),parseDate(start),parseDate(end),unit,minor(value),category,purpose))
                else dao.saveGoal(Goal(id,name.trim(),YearMonth.from(LocalDate.parse(parseDate(start))).toString(),unit,minor(value)))
            }},enabled=!busy) { Text("Сохранить") }
        } else if(goal!=null) {
            val contributions=book.plans.progress(goal,book)
            Text(goal.name+" · "+goal.month,style=MaterialTheme.typography.titleLarge)
            GoalAmount(goal,contributions.sumOf { it.second })
            TextButton({
                reset("goal");id=goal.id;name=goal.name;value=display(goal.amount)
                unit=goal.currency;start=dateLabel(goal.month+"-01")
            }) {Text("Изменить план")}
            var day by remember(goal.id) { mutableStateOf(dateLabel(if(today.toString().startsWith(goal.month)) today.toString() else goal.month+"-01")) }
            var sum by remember(goal.id) { mutableStateOf("") }
            Field(day,"Дата взноса") {day=it}
            Field(sum,"Взнос, "+goal.currency) {sum=it}
            Button({run { dao.contribute(UUID.randomUUID().toString(),goal.id,parseDate(day),minor(sum),null);sum="" }},
                enabled=!busy && sum.isNotBlank()) {Text("Отметить без списания")}
            Text("Или выбрать перевод в этом месяце",style=MaterialTheme.typography.titleMedium)
            val linked=book.plans.contributions.mapNotNull { it.document }.toSet()
            val candidates=book.live.filter { row -> row.revision.kind==2 && row.revision.day.startsWith(goal.month) &&
                row.revision.document !in linked && book.wallets.any { it.id==row.target && it.currency==goal.currency } }
            if(candidates.isEmpty()) Text("Нет доступных переводов в "+goal.currency)
            candidates.forEach { row->
                TextButton({run { dao.contribute(UUID.randomUUID().toString(),goal.id,"",0,row.revision.document) }}) {
                    Text(dateLabel(row.revision.day)+" · "+row.revision.label+" · "+display(row.received!!))
                }
            }
            Text("Учтённые взносы",style=MaterialTheme.typography.titleMedium)
            contributions.forEach { (entry,amount) ->
                val row=book.rows.find { it.revision.document==entry.document }
                Text(dateLabel(row?.revision?.day ?: entry.day)+" · "+(row?.revision?.label ?: "Вручную")+" · "+
                    (if(amount==0L) "Вне плана" else display(amount)))
                TextButton({run { dao.removeContribution(entry.id) }}) { Text("Снять отметку") }
            }
        } else {
            Row {
                Button({reset("limit")}) { Text("+ Лимит") }
                Spacer(Modifier.width(10.dp))
                Button({reset("goal")}) { Text("+ Цель") }
            }
            if(book.plans.limits.isEmpty()) Text("Лимитов пока нет")
            for(limit in book.plans.limits) {
                val spent=limit.spent(book)
                HorizontalDivider()
                Text(limit.name+" · "+display(limit.amount)+" "+limit.currency,style=MaterialTheme.typography.titleMedium)
                Text(dateLabel(limit.start)+" – "+dateLabel(limit.end))
                Text((limit.categoryId?.let(tree::path) ?: "Все расходы")+" · "+when(limit.business){null->"Все";true->"ИП";false->"Личное"})
                Text("Потрачено "+display(spent)+" "+limit.currency)
                if(spent>limit.amount) Text("Превышение "+display(spent-limit.amount)+" "+limit.currency,color=MaterialTheme.colorScheme.error)
                else Text("Доступно "+display(limit.amount-spent)+" "+limit.currency)
                Row {
                    TextButton({ show(limit.filter().copy(limitId=limit.id)) }) { Text("Операции") }
                    TextButton({
                        reset("limit");id=limit.id;unit=limit.currency;name=limit.name;value=display(limit.amount)
                        start=dateLabel(limit.start);end=dateLabel(limit.end);category=limit.categoryId;purpose=limit.business
                    }) { Text("Изменить") }
                }
            }
            Text("Цели на месяц",style=MaterialTheme.typography.titleLarge)
            if(book.plans.goals.isEmpty()) Text("Задайте сумму, которую хотите отложить.")
            for(g in book.plans.goals) {
                HorizontalDivider()
                TextButton({active=g.id}) {Text(g.name+" · "+g.month)}
                GoalAmount(g,book.plans.progress(g,book).sumOf { it.second })
            }
        }
    }
}

@Composable
private fun GoalAmount(goal:Goal,actual:Long) {
    Text(display(actual)+" из "+display(goal.amount)+" "+goal.currency)
    Text(when {
        actual<goal.amount -> "Осталось "+display(goal.amount-actual)+" "+goal.currency
        actual==goal.amount -> "План выполнен"
        else -> "Сверх плана "+display(actual-goal.amount)+" "+goal.currency
    })
}
