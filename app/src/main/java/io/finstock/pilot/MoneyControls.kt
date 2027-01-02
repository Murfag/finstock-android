package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
fun <T> Choice(title:String, value:T, options:List<T>, label:(T)->String, select:(T)->Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open=true }) { Text("$title · "+label(value)) }
        DropdownMenu(open,{open=false}) {
            options.forEach { option ->
                DropdownMenuItem({ Text(label(option)) },{ open=false;select(option) })
            }
        }
    }
}

@Composable
fun WalletSettings(wallet: Wallet, dao:Journal) {
    val scope=journalScope()
    var name by remember(wallet) { mutableStateOf(wallet.name) }
    var rub by remember(wallet) { mutableStateOf(wallet.openingRub?.let(::display).orEmpty()) }
    var feedback by remember(wallet) { mutableStateOf("") }
    var review by remember(wallet) {mutableStateOf<OpeningReview?>(null)}
    var busy by remember(wallet) {mutableStateOf(false)}
    val foreign=wallet.currency!="RUB" && wallet.opening>0
    fun save(archive:Boolean,confirmed:OpeningReview?=null) {
        if(busy) return
        val proposedName=name
        val entered=rub
        busy=true
        feedback=""
        scope.launch {
            try {
                val amount=entered.takeIf {it.isNotBlank()}?.let(::minor)
                review=dao.reviewWalletChange(wallet.id,proposedName,archive,amount,confirmed,wallet)
                if(review==null) feedback="Сохранено"
            } catch(e:kotlinx.coroutines.CancellationException) {throw e}
              catch(_:OpeningReviewChanged) {
                  review=null
                  feedback="Счёт или операции изменились. Проверьте пересчёт заново."
              } catch(_:ArithmeticException) {
                  review=null
                  feedback="Сумма после пересчёта слишком велика. Проверьте начальную стоимость."
              } catch(_:Exception) {
                  review=null
                  feedback="Проверьте название и сумму. Должен остаться хотя бы один активный счёт."
              } finally {busy=false}
        }
    }
    HorizontalDivider()
    Text(wallet.type+" · "+wallet.currency+if(wallet.archived) " · В архиве" else "")
    Field(name,"Название счёта") {if(!busy) {name=it;feedback=""}}
    if(foreign) {
        Field(rub,"Стоимость начального остатка, ₽") {if(!busy) {rub=it;feedback=""}}
        Text("Укажите стоимость всех "+display(wallet.opening)+" "+wallet.currency+
            " при открытии счёта. Пустое поле сохраняет прежнюю оценку.")
    }
    Row {
        TextButton({save(wallet.archived)},enabled=!busy) { Text("Сохранить") }
        TextButton({save(!wallet.archived)},enabled=!busy) { Text(if(wallet.archived) "Вернуть" else "В архив") }
    }
    if(busy) LinearProgressIndicator()
    review?.let {seen->
        AlertDialog(onDismissRequest={if(!busy) review=null},
            title={Text("Пересчёт в рублях")},
            text={
                Column {
                    Text("Изменится оценка операций · "+seen.actions.size)
                    ImpactList(seen.lines)
                }
            },
            confirmButton={TextButton({save(seen.proposed.archived,seen)},enabled=!busy) {Text("Подтвердить пересчёт")}},
            dismissButton={TextButton({review=null},enabled=!busy) {Text("Назад")}})
    }
    if(feedback.isNotEmpty()) Text(feedback)
}

@Composable
fun CategoryPage(dao:Journal, rows:List<Category>, kind:Int,
                 choose:(Category)->Unit, close:()->Unit) {
    val scope=journalScope()
    val tree=remember(rows) { Directory(rows) }
    val all=rows.filter { it.kind==kind }.sortedBy { tree.path(it.id) }
    var editing by remember { mutableStateOf<Category?>(null) }
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    fun back() { if(editing!=null) editing=null else close() }
    BackHandler { back() }
    Sheet {
        TextButton({ back() }) { Text("Назад") }
        Text(if(kind==0) "Категории расходов" else "Категории доходов",style=MaterialTheme.typography.headlineSmall)
        val current=editing
        if(current!=null) {
            Field(current.name,"Название") { editing=current.copy(name=it) }
            val parents=all.filter { item -> tree.branch(item.id).none { it.id==current.id } && tree.active(item.id) }
            Choice("Родитель",current.parent,listOf(null)+parents.map { it.id },
                { it?.let(tree::path) ?: "Корень" }) { editing=current.copy(parent=it) }
            Row { Checkbox(current.hidden,{ editing=current.copy(hidden=it) }); Text("Скрыть ветвь") }
            Button({
                scope.launch {
                    try {
                        dao.saveCategory(current)
                        error=""
                        editing=null
                    } catch (_:Exception) { error="Укажите уникальное имя в этой ветви и проверьте родителя." }
                }
            }) { Text("Сохранить категорию") }
            if(error.isNotBlank()) Text(error)
        } else {
            Field(query,"Поиск по дереву") { query=it }
            Button({ editing=Category(UUID.randomUUID().toString(),kind,query.trim()) }) { Text("Создать категорию") }
            for(item in all.filter { tree.path(it.id).contains(query,true) }) {
                val active=tree.active(item.id)
                HorizontalDivider()
                TextButton({choose(item)},enabled=active) { Text(tree.path(item.id)+if(active) "" else " · Скрыта") }
                Row {
                    TextButton({ editing=item }) { Text("Изменить") }
                    if(active) TextButton({ editing=Category(UUID.randomUUID().toString(),kind,"",item.id) }) {
                        Text("Добавить внутри")
                    }
                }
            }
        }
    }
}

@Composable
fun FilterPage(initial: MoneyFilter, ledger: Ledger, close:()->Unit, apply:(MoneyFilter)->Unit) {
    var f by remember { mutableStateOf(initial) }
    var start by remember { mutableStateOf(initial.since.takeIf(String::isNotBlank)?.let(::dateLabel).orEmpty()) }
    var end by remember { mutableStateOf(initial.until.takeIf(String::isNotBlank)?.let(::dateLabel).orEmpty()) }
    var low by remember { mutableStateOf(initial.min?.let(::display).orEmpty()) }
    var high by remember { mutableStateOf(initial.max?.let(::display).orEmpty()) }
    var error by remember { mutableStateOf("") }
    val tree=Directory(ledger.categories)
    BackHandler { close() }
    Sheet {
        Row { TextButton(close) {Text("Назад")}; TextButton({apply(MoneyFilter())}) {Text("Сбросить всё")} }
        Text("Отбор операций",style=MaterialTheme.typography.headlineSmall)
        Field(f.text,"Название, основание, комментарий") { f=f.copy(text=it) }
        Choice("Счёт",f.wallet,listOf("")+ledger.wallets.map { it.id },
            { id-> ledger.wallets.find { it.id==id }?.name ?: "Все" }) { f=f.copy(wallet=it) }
        Choice("Тип",f.kind,listOf(null,0,1,2),{ when(it) { 0->"Расход";1->"Доход";2->"Перевод";else->"Все" } }) {
            f=f.copy(kind=it,category="")
        }
        Choice("Назначение",f.business,listOf(null,true,false),{ when(it) { true->"ИП";false->"Личное";else->"Все" } }) {
            f=f.copy(business=it)
        }
        Choice("Ветвь",f.category,listOf("")+ledger.categories.filter { f.kind==null || it.kind==f.kind }.map { it.id },
            { id-> if(id.isBlank()) "Все" else (if(tree.branch(id).last().kind==1) "+ " else "− ")+tree.path(id) }) {
            f=f.copy(category=it)
        }
        Field(f.tags,"Любой из тегов через запятую") { f=f.copy(tags=it) }
        TextButton({ start=dateLabel(java.time.LocalDate.now().toString());end=start }) { Text("За сегодня") }
        Field(start,"С · ДД.ММ.ГГГГ") { start=it }
        Field(end,"По · ДД.ММ.ГГГГ") { end=it }
        Field(low,"Сумма от") { low=it }
        Field(high,"Сумма до") { high=it }
        Text("Суммы сравниваются в исходной валюте. Для входящего перевода по счёту берётся сумма зачисления.")
        Choice("Порядок",f.byAmount,listOf(false,true),{ if(it) "По сумме" else "По дате" }) { f=f.copy(byAmount=it) }
        Choice("Направление",f.ascending,listOf(false,true),{ if(it) "По возрастанию" else "По убыванию" }) { f=f.copy(ascending=it) }
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        Button({
            try {
                val next=f.copy(since=start.takeIf(String::isNotBlank)?.let(::parseDate).orEmpty(),
                    until=end.takeIf(String::isNotBlank)?.let(::parseDate).orEmpty(),
                    min=low.takeIf(String::isNotBlank)?.let(::minor),max=high.takeIf(String::isNotBlank)?.let(::minor))
                require(next.until.isBlank() || next.since<=next.until)
                require((next.min ?: 0L)<=(next.max ?: Long.MAX_VALUE))
                apply(next)
            } catch (_:Exception) { error="Проверьте границы периода и суммы." }
        }) { Text("Применить") }
    }
}

@Composable
fun Calculator(input:String,update:(String)->Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton({open=!open}) { Text(if(open) "Скрыть калькулятор" else "Калькулятор") }
    if(open) {
        listOf("789÷(","456×)","123−⌫","0,+C=").forEach { line ->
            Row(Modifier.fillMaxWidth()) {
                for(key in line) {
                    FilledTonalButton({
                        update(when(key) {
                            'C'->""
                            '⌫'->input.dropLast(1)
                            '='->runCatching { display(MoneyExpression.evaluate(input)) }.getOrDefault(input)
                            else->(input+key).take(128)
                        })
                    },Modifier.weight(1f),contentPadding=PaddingValues(3.dp)) { Text(key.toString()) }
                }
            }
        }
    }
}

@Composable
fun ImpactList(changes:List<String>) {
    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=260.dp)) {
        items(changes.size) { i-> Text(changes[i],Modifier.padding(vertical=4.dp)) }
    }
}
