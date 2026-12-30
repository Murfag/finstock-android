package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.math.RoundingMode
import java.util.UUID
import kotlinx.coroutines.*

private val titles = listOf("Расход","Доход","Перевод")
private fun Wallet.unit() = if (currency=="RUB") "₽" else currency

@Composable
private fun WalletPicker(title: String, wallets: List<Wallet>, current: Wallet, choose: (Wallet) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open=true }) { Text("$title · ${current.name} · ${current.unit()}") }
        DropdownMenu(open,{open=false}) {
            wallets.forEach { w -> DropdownMenuItem({ Text(w.name+" · "+w.unit()) },{open=false; choose(w)}) }
        }
    }
}

@Composable
private fun Editor(initial: Draft, available: List<Wallet>, dao: Journal, writer: DraftWriter,
                   done: () -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var day by remember { mutableStateOf(runCatching { dateLabel(initial.day) }.getOrDefault(initial.day)) }
    val from=available.first { it.id==draft.wallet }
    val to=available.firstOrNull { it.id==draft.target }
    val transfer=draft.kind==2
    val fx=transfer && from.currency!=to?.currency
    val scope=journalScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val draftFailed by writer.failed.collectAsState()

    fun update(next: Draft) {
        if (busy) return
        draft=next.copy(day=runCatching { parseDate(day) }.getOrDefault(day))
        writer.write(draft)
        error=""
    }
    fun finish(post: Boolean) {
        if (busy) return
        busy=true
        scope.launch {
            try {
                writer.flush()
                if (post) {
                    val iso=runCatching { parseDate(day) }.getOrNull()
                    require(iso!=null)
                    dao.commit(draft.copy(day=iso))
                } else dao.discard(draft.action)
                done()
            } catch (e: CancellationException) { throw e }
            catch (_: IllegalArgumentException) { error="Заполните поля. Проверьте сумму, категорию и дату открытия счёта." }
            catch (_: IllegalStateException) { error="Операция изменилась или связана с другим документом. Проверьте историю." }
            catch (_: Exception) { error="Запись не сохранена. Проверьте свободное место." }
            finally { busy=false }
        }
    }
    BackHandler { finish(false) }
    Sheet {
        Text(if(draft.base>0) "Исправить · ${titles[draft.kind]}" else titles[draft.kind],
            style=MaterialTheme.typography.headlineSmall)
        Field(draft.amount,if(transfer) "Списать, ${from.unit()}" else "Сумма, ${from.unit()}") {
            update(draft.copy(amount=it))
        }
        if(draft.amount.any { it in "+-*/×÷−()" }) {
            val result=runCatching { MoneyExpression.evaluate(draft.amount) }
            val preview=result.getOrNull()?.let { "= "+display(it)+" "+from.unit() }
            Text(preview ?: if(result.exceptionOrNull()?.message=="Деление на ноль") "Деление на ноль" else "Проверьте выражение")
        }
        if(!transfer) Field(draft.label,"Категория") { update(draft.copy(label=it)) }
        if(fx && to!=null) {
            Field(draft.received,"Зачислить, ${to.unit()}") { update(draft.copy(received=it)) }
            val rate=runCatching { MoneyExpression.evaluate(draft.amount).toBigDecimal().divide(
                MoneyExpression.evaluate(draft.received).toBigDecimal(),6,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() }.getOrNull()
            if(rate!=null) Text("1 ${to.currency} ≈ $rate ${from.currency}")
        }
        Row {
            Button({finish(true)},enabled=!busy) { Text("Сохранить") }
            TextButton({finish(false)},enabled=!busy) { Text("Назад") }
        }
        if (draftFailed) Text("Черновик не сохранён. Не закрывайте форму до записи.",color=MaterialTheme.colorScheme.error)
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        WalletPicker(if(transfer) "Откуда" else "Счёт",available,from) { w ->
            update(draft.copy(wallet=w.id,target=if(w==to) from.id else draft.target,received=""))
        }
        if (transfer && to!=null) {
            WalletPicker("Куда",available.filter { it!=from },to) { update(draft.copy(target=it.id,received="")) }
            if (!fx) Text("К зачислению · ${draft.amount} ${to.unit()}")
        }
        Field(day,"Дата · ДД.ММ.ГГГГ") { if(!busy) { day=it;update(draft) } }
        if (!transfer) Row {
            FilterChip(!draft.business,{ update(draft.copy(business=false)) },{Text("Личное")})
            Spacer(Modifier.width(10.dp))
            FilterChip(draft.business,{ update(draft.copy(business=true)) },{Text("ИП")})
        }
        Text("При выходе из приложения черновик сохраняется. «Назад» удаляет его без проведения.",
            style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun BookScreen(dao: Journal, writer: DraftWriter, ledger: Ledger, addWallet: () -> Unit,
               changePin: () -> Unit, backup: () -> Unit, lock: () -> Unit) {
    val scope=journalScope()
    val wallets=ledger.wallets
    val available=wallets.filterNot { it.archived }
    val byId=wallets.associateBy { it.id }
    var draft by remember { mutableStateOf(ledger.draft) }
    var details by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<Posted?>(null) }
    var settings by remember { mutableStateOf(false) }
    var cancelled by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val legacy=wallets==legacyWallets
    val editing=draft
    if(editing!=null) {
        Editor(editing,available,dao,writer) { draft=null;details=null }
        return
    }
    if(settings) {
        BackHandler { settings=false }
        Sheet {
            Text("Настройки",style=MaterialTheme.typography.headlineSmall)
            Button(changePin) { Text("Сменить PIN") }
            OutlinedButton(lock) { Text("Заблокировать") }
            OutlinedButton(addWallet) { Text("Добавить кошелёк") }
            if (legacy) TextButton(backup) { Text("Копия") }
            Text("Сборка для испытаний. Используйте вымышленные данные. Копии M00 содержат только действующие операции двух исходных кошельков без версий и назначения ИП.")
            TextButton({ settings=false }) { Text("Назад") }
        }
        return
    }
    fun begin(row: Draft) {
        writer.write(row)
        draft=row
    }
    val id=details
    if(id!=null) {
        var versions by remember(id) { mutableStateOf<List<Posted>>(emptyList()) }
        var links by remember(id) { mutableStateOf<List<Dependency>>(emptyList()) }
        LaunchedEffect(id) { versions=dao.history(id);links=dao.links(id) }
        BackHandler { details=null }
        Sheet {
            TextButton({ details=null }) { Text("К журналу") }
            Text("История операции",style=MaterialTheme.typography.headlineSmall)
            versions.firstOrNull()?.let { row ->
                if(!row.revision.voided && links.isEmpty()) Button({begin(row.edit())}) { Text("Исправить") }
                OutlinedButton({begin(row.edit().copy(base=0,document=UUID.randomUUID().toString(),
                    day=java.time.LocalDate.now().toString()))}) { Text("Повторить") }
            }
            links.forEach { link ->
                val other=if(link.parent==id) link.child else link.parent
                TextButton({details=other}) { Text("Связанный документ · $other") }
            }
            versions.forEach { row ->
                val r=row.revision
                Text("Версия ${r.version} · "+if(r.voided) "Отмена" else titles[r.kind],style=MaterialTheme.typography.titleMedium)
                Text(r.label+" · "+dateLabel(r.day))
                Text(r.source+" · "+if (r.business) "ИП" else "Личное")
                val w=byId.getValue(row.wallet)
                Text("${w.name}   ${display(row.amount)} ${w.unit()}")
                row.target?.let { to ->
                    val target=byId.getValue(to)
                    Text("${target.name}   +${display(row.received!!)} ${target.unit()}")
                }
                HorizontalDivider()
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=16.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(vertical=12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text("FinStock",style=MaterialTheme.typography.headlineSmall)
                if(legacy) TextButton(backup) { Text("Копия") }
                TextButton({settings=true}) { Text("Настройки") }
            }
            Card(colors=CardDefaults.cardColors(containerColor=Color(0xff114c41),contentColor=Color.White)) {
                Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    wallets.forEachIndexed { index,w ->
                        val total=display(ledger.balances.getValue(w.id))+" "+w.unit()
                        if (index==0) {
                            Text(w.name+" · "+if(w.business) "ИП" else "Личное")
                            Text(total,style=MaterialTheme.typography.headlineMedium)
                        } else Text(w.name+"   "+total)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                titles.forEachIndexed { kind,title ->
                    FilledTonalButton(onClick={
                        if (kind==2 && available.size<2) addWallet()
                        else begin(Draft(kind=kind, wallet=available.first().id,
                            target=if(kind==2) available[1].id else ""))
                    },contentPadding=PaddingValues(11.dp)) {
                        Text(if(kind==2 && legacy) "Обмен" else title)
                    }
                }
            }
            if (available.size<2) Text("Для перевода добавьте второй кошелёк.",style=MaterialTheme.typography.bodySmall)
            if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text(if(cancelled) "Отменённые" else "Операции",style=MaterialTheme.typography.titleMedium)
                TextButton({cancelled=!cancelled}) { Text(if(cancelled) "Действующие" else "Отменённые") }
            }
        }
        val visible=ledger.rows.filter { it.revision.voided==cancelled }
        if (visible.isEmpty()) item { Text(if(cancelled) "Нет отменённых операций" else "Пока записей нет.") }
        items(visible,key={it.revision.action}) { row ->
            val r=row.revision
            val w=byId.getValue(row.wallet)
            ListItem(modifier=Modifier.clickable {details=r.document},headlineContent={ Text(r.label) },
                supportingContent={ Text(dateLabel(r.day)+" · "+w.name+" · "+if(r.business) "ИП" else "Личное") },
                trailingContent={
                    Column {
                        Text(display(row.amount)+" "+w.unit(),color=if(row.amount<0) Color(0xffa43e2d) else Color(0xff126451))
                        if (row.target!=null) Text("+"+display(row.received!!)+" "+byId.getValue(row.target).unit())
                        if(!cancelled) TextButton({ remove=row }) { Text("Отменить") }
                    }
                })
            HorizontalDivider()
        }
    }
    remove?.let { row ->
        AlertDialog(onDismissRequest={remove=null},title={Text("Отменить операцию?")},
            text={Column {
                Text(row.revision.label+" · "+display(row.amount)+" "+byId.getValue(row.wallet).unit())
                Text("Движения будут исключены из остатков. История сохранится.")
            }},
            confirmButton={ TextButton({
                remove=null
                scope.launch {
                    try { dao.commit(row.edit(),cancel=true);error="" }
                    catch (_: Exception) { error="Отмена не выполнена. Проверьте связанные документы и доступное место." }
                }
            }) { Text("Удалить") } },
            dismissButton={TextButton({remove=null}) {Text("Назад")}})
    }
}
