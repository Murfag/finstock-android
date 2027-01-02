package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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
private fun WalletPicker(title: String, wallets: List<Wallet>, current: Wallet,
                         enabled: Boolean, browse: () -> Unit, choose: (Wallet) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ if(wallets.size>5) browse() else open=true },enabled=enabled) {
            Text("$title · ${current.name} · ${current.unit()}")
        }
        DropdownMenu(open,{open=false}) {
            wallets.forEach { w -> DropdownMenuItem({ Text(w.name+" · "+w.unit()) },{open=false; choose(w)}) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(initial: Draft, ledger: Ledger, dao: Journal, writer: DraftWriter,
                   done: () -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var day by remember { mutableStateOf(runCatching { dateLabel(initial.day) }.getOrDefault(initial.day)) }
    val available=ledger.wallets.filterNot { it.archived }
    val from=available.first { it.id==draft.wallet }
    val to=available.firstOrNull { it.id==draft.target }
    val transfer=draft.kind==2
    val fx=transfer && from.currency!=to?.currency
    val scope=journalScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val draftFailed by writer.failed.collectAsState()

    var browsing by remember { mutableStateOf(false) }
    val review=remember(ledger,initial.document) {
        if(initial.base>0 && initial.kind==2) ledger.paymentReview(initial.document) else null
    }
    var reviewedTaxes by remember(initial.document) {mutableStateOf<JournalTaxReview?>(null)}
    var impacts by remember(review) { mutableStateOf<List<String>>(emptyList()) }
    fun update(next: Draft) {
        if (busy) return
        draft=next.copy(day=runCatching { parseDate(day) }.getOrDefault(day))
        writer.write(draft)
        error=""
    }
    val sources=if(transfer) available else available.filterNot {it.isLoanSettlement}
    val destinations=available.filter {it.id!=from.id}
    var picker by remember {mutableStateOf<WalletSide?>(null)}
    var pending by remember {mutableStateOf<WalletChange?>(null)}
    fun pick(side:WalletSide,wallet:Wallet) {
        picker=null
        val change=draft.changeWallet(from,to,side,wallet)
        if(change.next==draft) return
        if(change.cleared.isEmpty()) update(change.next) else pending=change
    }
    val side=picker
    if(side!=null) {
        val target=side==WalletSide.TARGET
        WalletList(ledger,if(target) destinations else sources,
            title=if(target || draft.kind==1) "Счёт зачисления" else "Счёт списания",
            select={pick(side,it)}) {picker=null}
        return
    }
    pending?.let { change ->
        AlertDialog(onDismissRequest={pending=null},
            title={Text("Сменить валюту операции?")},
            text={Text(change.description+"\nЗаново введите следующие данные — "+change.cleared.joinToString()+".")},
            confirmButton={TextButton({pending=null;update(change.next)}) {Text("Сменить счёт")}},
            dismissButton={TextButton({pending=null}) {Text("Оставить как есть")}})
    }
    if(browsing) {
        CategoryPage(dao,ledger.categories,draft.kind,{
            update(draft.copy(categoryId=it.id,label=Directory(ledger.categories).path(it.id)))
            browsing=false
        },{browsing=false})
        return
    }
    fun finish(post: Boolean, confirmed:Boolean=false) {
        if (busy) return
        busy=true
        scope.launch {
            try {
                writer.flush()
                if (post) {
                    val iso=runCatching { parseDate(day) }.getOrNull()
                    require(iso!=null)
                    val row=draft.copy(day=iso)
                    if(!confirmed) {
                        val taxes=if(row.kind!=2) dao.reviewSourceChange(row,false) else null
                        if(taxes?.locked==true) throw TaxJournalChanged()
                        reviewedTaxes=taxes
                        impacts=withContext(Dispatchers.Default) {
                            taxes?.impact(row,false,ledger).orEmpty()+review?.impact(row,false).orEmpty()+
                                limitWarnings(row,ledger)+if(row.base>0 || ledger.live.any { it.revision.day>iso })
                                ledger.impact(row,false) else emptyList()
                        }
                        if(impacts.isNotEmpty()) return@launch
                    }
                    if(row.base>0 && row.kind==2) dao.commitTransferChange(row,false,review)
                    else if(row.kind!=2) dao.commitSourceChange(row,false,requireNotNull(reviewedTaxes))
                    else dao.commit(row)
                } else dao.discard(draft.action)
                done()
            } catch (e: CancellationException) { throw e }
            catch (_: TaxJournalChanged) { error="Начисления или операция изменились. Проверьте запись заново. Распределённый платёж нельзя исправить в журнале." }
            catch (_: MissingPaymentReason) { error="Укажите причину изменения суммы или комиссии в поле «Комментарий или основание»." }
            catch (e: BeforeAgreement) { error="Дата раньше начала договора · "+dateLabel(e.first) }
            catch (_: IllegalArgumentException) { error="Заполните поля. Проверьте сумму, категорию и дату открытия счёта." }
            catch (_: IllegalStateException) { error="Операция изменилась или связана с другим документом. Проверьте историю." }
            catch (e: Exception) { error=e.storageMessage("Запись не сохранена. Проверьте свободное место.") }
            finally { busy=false }
        }
    }
    if(impacts.isNotEmpty()) AlertDialog(onDismissRequest={impacts=emptyList()},
        title={Text("Проверьте изменения")},text={ImpactList(impacts)},
        confirmButton={ TextButton({impacts=emptyList();finish(true,true)}) { Text("Подтвердить") } },
        dismissButton={TextButton({impacts=emptyList()}) { Text("Назад") }})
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
        if(!transfer) {
            Field(draft.label,"Категория") { update(draft.copy(label=it,categoryId=null)) }
            TextButton({browsing=true}) { Text("Выбрать или создать категорию") }
        }
        if(from.isLoanSettlement || to?.isLoanSettlement==true)
            Text("Погашение проводится переводом в рублях в пределах остатка. Для долга до переноса выберите дату после среза. Комиссию запишите отдельным расходом по карте.")
        if(fx && to!=null) {
            val credit=runCatching { transferCredit(draft,false) }.getOrNull()
            Field(if(draft.rate.isEmpty()) draft.received else credit?.let(::display).orEmpty(),"Зачислить, ${to.unit()}") {
                update(draft.copy(received=it,rate=""))
            }
            val rate=runCatching { MoneyExpression.evaluate(draft.amount).toBigDecimal().divide(
                requireNotNull(credit).toBigDecimal(),6,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() }.getOrNull()
            if(rate!=null) Text("1 ${to.currency} ≈ $rate ${from.currency}")
        }
        FlowRow(Modifier.fillMaxWidth()) {
            Button({finish(true)},enabled=!busy) { Text("Сохранить") }
            TextButton({finish(false)},enabled=!busy) { Text("Назад") }
        }
        if (draftFailed) {
            Text("Черновик не сохранён. Не закрывайте форму до записи.",color=MaterialTheme.colorScheme.error)
            OutlinedButton({writer.write(draft)},enabled=!busy) {Text("Повторить запись черновика")}
        }
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        if(review!=null && to!=null) {
            Text("Счета платежа · "+from.name+" → "+to.name)
            Text("При изменении суммы или комиссии заполните поле «Комментарий или основание».")
        } else {
            WalletPicker(if(transfer) "Откуда" else "Счёт",sources,from,!busy,
                {picker=WalletSide.SOURCE}) {pick(WalletSide.SOURCE,it)}
            if (transfer && to!=null) {
                WalletPicker("Куда",destinations,to,!busy,
                    {picker=WalletSide.TARGET}) {pick(WalletSide.TARGET,it)}
                if (!fx) Text("К зачислению · ${draft.amount} ${to.unit()}")
            }
        }
        if(fx && to!=null) {
            Field(draft.rate,"Курс · 1 ${to.currency} в ${from.currency}") { update(draft.copy(rate=it,received="")) }
            Text("Укажите курс или сумму зачисления. При ручном курсе зачисление вычисляется автоматически.")
        }
        if(transfer) {
            Field(draft.fee,if(review is LoanPaymentReview) "Проценты и комиссия, ${from.unit()}" else "Комиссия, ${from.unit()} · необязательно") { update(draft.copy(fee=it)) }
            val total=runCatching { MoneyExpression.evaluate(draft.amount)+
                if(draft.fee.isBlank()) 0 else MoneyExpression.evaluate(draft.fee) }.getOrNull()
            if(total!=null) Text("Всего к списанию · "+display(total)+" "+from.unit())
        }
        if(from.currency!="RUB" || fx) Text("Оценка в рублях по средней стоимости остатка на счёте.")
        if(!transfer && draft.kind==1 && from.currency!="RUB")
            Field(draft.incomeRub,"Стоимость дохода, ₽ · если известна") { update(draft.copy(incomeRub=it)) }
        Calculator(draft.amount) { update(draft.copy(amount=it)) }
        Field(day,"Дата · ДД.ММ.ГГГГ") { if(!busy) { day=it;update(draft) } }
        FlowRow(Modifier.fillMaxWidth()) {
            FilterChip(!draft.business,{ update(draft.copy(business=false)) },{Text("Личное")})
            Spacer(Modifier.width(10.dp))
            FilterChip(draft.business,{ update(draft.copy(business=true)) },{Text("ИП")})
        }
        Field(draft.title,"Название") { update(draft.copy(title=it)) }
        Field(draft.tags,"Теги через запятую") { update(draft.copy(tags=it)) }
        Field(draft.note,"Комментарий или основание") { update(draft.copy(note=it)) }
        Text("При выходе из приложения черновик сохраняется. «Назад» удаляет его без проведения.",
            style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun WalletBalance(ledger:Ledger,w:Wallet,primary:Boolean) {
    val total=display(ledger.balances.getValue(w.id))+" "+w.unit()
    if (primary) {
        Text(w.name+" · "+if(w.business) "ИП" else "Личное")
        Text(total,style=MaterialTheme.typography.headlineMedium)
    } else Text(w.name+"   "+total)
    if(w.currency!="RUB" && ledger.balances[w.id]!=0L) {
        val rub=ledger.valuation.state[w.id]?.rub
        Text(rub?.let { "Стоимость · "+display(it)+" ₽" } ?: "Не хватает данных для итога в рублях")
    }
}

@Composable
private fun WalletList(ledger:Ledger,wallets:List<Wallet>,title:String="Действующие кошельки",
                       select:((Wallet)->Unit)?=null,back:()->Unit) {
    BackHandler(onBack=back)
    var query by remember {mutableStateOf("")}
    val results=remember(wallets,query) {
        val term=query.trim()
        wallets.filter {it.name.contains(term,true) || it.currency.contains(term,true)}
    }
    val state=key(query) {rememberLazyListState()}
    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal=16.dp).testTag("wallet-list"),
        state=state,contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item {
            TextButton(onClick=back) {Text(if(select==null) "К журналу" else "К операции")}
            Text(title,style=MaterialTheme.typography.titleLarge)
            Field(query,"Название или валюта") {query=it}
            Text("Найдено · "+results.size+" из "+wallets.size)
            if(results.isEmpty()) TextButton({query=""}) {Text("Сбросить поиск")}
        }
        items(results,key={it.id}) {w->
            val action=if(select==null) Modifier else Modifier.clickable {select(w)}.padding(vertical=8.dp)
            Column(Modifier.fillMaxWidth().then(action)) {
                Text(if(w.business) "ИП" else "Личное",style=MaterialTheme.typography.labelMedium)
                WalletBalance(ledger,w,false)
            }
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookScreen(dao: Journal, writer: DraftWriter, ledger: Ledger, addWallet: () -> Unit,
               changePin: () -> Unit, backup: () -> Unit, lock: () -> Unit, open: (String) -> Unit) {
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
    var banking by remember { mutableStateOf(false) }
    var planning by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(MoneyFilter()) }
    val visible=remember(ledger,filter,cancelled) { filter.select(ledger,cancelled) }
    val directory=remember(ledger.categories) { Directory(ledger.categories) }
    val legacy=wallets==legacyWallets
    // Preserve the selected operation when returning from history. A new
    // filter or switching to voided entries starts a different list.
    val listState=key(filter,cancelled) {rememberLazyListState()}
    var showWallets by remember {mutableStateOf(false)}
    if(showWallets) {
        WalletList(ledger,available) {showWallets=false}
        return
    }
    val editing=draft
    if(editing!=null) {
        Editor(editing,ledger,dao,writer) { draft=null;details=null }
        return
    }
    if(banking) {
        BankScreen(ledger,dao,{banking=false}) { writer.write(it);draft=it;banking=false }
        return
    }
    if(planning) {
        PlanScreen(ledger,dao,{planning=false}) {filter=it;cancelled=false;planning=false}
        return
    }
    if(filters) {
        FilterPage(filter.copy(limitId=""),ledger,{filters=false}) { filter=it;filters=false }
        return
    }
    if(settings) {
        BackHandler { settings=false }
        Sheet {
            Text("Настройки",style=MaterialTheme.typography.headlineSmall)
            Button({open("Склад")}) { Text("Склад") }
            Button({open("Закупки")}) { Text("Закупки") }
            Button({banking=true;settings=false}) { Text("Банковские продукты") }
            Button({planning=true;settings=false}) { Text("Лимиты и цели") }
            Button({open("Производство")}) { Text("Производство") }
            Button({open("Продажи")}) { Text("Продажи и услуги") }
            Button({open("Налоги")}) { Text("Налоги") }
            Button({open("Отчёты")}) { Text("Отчёты") }
            Button({open("Обмен файлами")}) {Text("Excel, PDF и полная копия")}
            Button(changePin) { Text("Сменить PIN") }
            OutlinedButton(lock) { Text("Заблокировать") }
            OutlinedButton(addWallet) { Text("Добавить кошелёк") }
            wallets.forEach { w-> key(w.id) { WalletSettings(w,dao) } }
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
        val taxLoad=rememberJournalTaxes(dao,id)
        val taxLinks=taxLoad?.review
        LaunchedEffect(id) { versions=dao.history(id);links=dao.links(id) }
        BackHandler { details=null }
        Sheet {
            TextButton({ details=null }) { Text("К журналу") }
            Text("История операции",style=MaterialTheme.typography.headlineSmall)
            versions.firstOrNull()?.let { row ->
                val active=available.any { it.id==row.wallet } && (row.target==null || available.any { it.id==row.target })
                if(!active) Text("Верните счёт из архива, чтобы повторить или исправить операцию.")
                if(taxLoad!=null && taxLinks==null) Text("Не удалось проверить налоги. Откройте историю заново.")
                if(active && !row.revision.voided && links.isEmpty() && taxLinks?.locked==false)
                    Button({begin(row.edit())}) { Text("Исправить") }
                if(active && taxLinks?.locked==false) OutlinedButton({begin(row.edit().copy(base=0,document=UUID.randomUUID().toString(),
                    day=java.time.LocalDate.now().toString()))}) { Text("Повторить") }
                if(taxLinks!=null && (taxLinks.links.isNotEmpty() || taxLinks.periods.isNotEmpty() || taxLinks.foreignPeriods.isNotEmpty())) {
                    HorizontalDivider()
                    Text("Связи с налогами",style=MaterialTheme.typography.titleMedium)
                    for(line in taxLinks.details(row.revision.version,row.revision.voided)) Text(line)
                    if(taxLinks.locked) Text("Для нового платежа откройте раздел «Налоги».")
                }
            }
            links.forEach { link ->
                val other=if(link.parent==id) link.child else link.parent
                TextButton({details=other}) { Text("Связанный документ · $other") }
            }
            versions.forEach { row ->
                val r=row.revision
                Text("Версия ${r.version} · "+if(r.voided) "Отмена" else titles[r.kind],style=MaterialTheme.typography.titleMedium)
                Text(r.label+" · "+dateLabel(r.day))
                if(r.title.isNotBlank()) Text(r.title)
                if(r.tags.isNotBlank()) Text("Теги · "+r.tags)
                if(r.note.isNotBlank()) Text(r.note)
                if(row.fee>0) Text("Комиссия · "+display(row.fee)+" "+byId.getValue(row.wallet).unit())
                Text(r.source+" · "+if (r.business) "ИП" else "Личное")
                val w=byId.getValue(row.wallet)
                Text("${w.name}   ${display(row.amount)} ${w.unit()}")
                if(w.currency!="RUB" && r.action==versions.first().revision.action && !r.voided) {
                    val cost=ledger.valuation.costs[r.document]
                    val rub=cost?.rub
                    if(rub==null) Text("Нет стоимости в рублях") else {
                        val rate=rub.toBigDecimal().divide(kotlin.math.abs(row.amount).toBigDecimal(),6,RoundingMode.HALF_UP).stripTrailingZeros()
                        Text(display(rub)+" ₽ · 1 "+w.currency+" ≈ "+rate.toPlainString()+" ₽")
                        Text(cost.origin)
                    }
                }
                row.target?.let { to ->
                    val target=byId.getValue(to)
                    Text("${target.name}   +${display(row.received!!)} ${target.unit()}")
                    row.rateLines(w,target).forEach {Text(it)}
                }
                if(r.action==versions.first().revision.action && !r.voided && (row.target!=null || w.currency!="RUB"))
                    MovementHistory(ledger,row)
                HorizontalDivider()
            }
        }
        return
    }
    val stacked=LocalConfiguration.current.screenWidthDp<380 || LocalDensity.current.fontScale>=1.3f
    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=16.dp).testTag("book-journal"),state=listState,
        verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(vertical=12.dp)) {
        item {
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("FinStock",style=MaterialTheme.typography.headlineSmall)
                TextButton({open("Каталог")}) { Text("Каталог") }
                if(legacy) TextButton(backup) { Text("Копия") }
                TextButton({settings=true}) { Text("Настройки") }
            }
            Card(colors=CardDefaults.cardColors(containerColor=Color(0xff114c41),contentColor=Color.White)) {
                Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    available.take(2).forEachIndexed {index,w->WalletBalance(ledger,w,index==0)}
                }
            }
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                titles.forEachIndexed { kind,title ->
                    FilledTonalButton(onClick={
                        val money=available.firstOrNull {!it.isLoanSettlement}
                        if (money==null || (kind==2 && available.size<2)) addWallet()
                        else begin(Draft(kind=kind, wallet=money.id,
                            target=if(kind==2) available.first {it.id!=money.id}.id else ""))
                    },contentPadding=PaddingValues(11.dp)) {
                        Text(if(kind==2 && legacy) "Обмен" else title)
                    }
                }
            }
            if(available.size>2) TextButton(onClick={showWallets=true}) {
                Text("Все кошельки · "+available.size)
            }
            if(!legacy) Row(Modifier.horizontalScroll(rememberScrollState())) {
                for(title in listOf("Склад","Закупки","Производство","Продажи","Налоги","Отчёты","Обмен файлами")) TextButton({open(title)}) { Text(title) }
                TextButton({planning=true}) { Text("Цели") }
            }
            if (available.size<2) Text("Для перевода добавьте второй кошелёк.",style=MaterialTheme.typography.bodySmall)
            if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text(if(cancelled) "Отменённые" else "Операции",style=MaterialTheme.typography.titleMedium)
                TextButton({filters=true}) { Text(if(filter==MoneyFilter()) "Фильтр" else "Отбор ✓") }
                TextButton({cancelled=!cancelled}) { Text(if(cancelled) "Действующие" else "Отменённые") }
            }
        }
        if(filter!=MoneyFilter()) item {
            Text("Найдено · "+visible.size)
            totals(wallets,visible,filter.wallet).forEach { (currency,total) ->
                Text("+ "+display(total.income)+"   − "+display(total.expense)+" "+currency)
            }
            TextButton({filter=MoneyFilter()}) { Text("Сбросить отбор") }
        }
        if (visible.isEmpty()) item { Text(if(cancelled) "Нет отменённых операций" else "Пока записей нет.") }
        items(visible,key={it.revision.action}) { row ->
            val r=row.revision
            val w=byId.getValue(row.wallet)
            val label=r.title.ifBlank {r.categoryId?.let(directory::path) ?: r.label}
            val info=dateLabel(r.day)+" · "+w.name+" · "+if(r.business) "ИП" else "Личное"
            val amount=display(row.amount)+" "+w.unit()
            val credit=row.target?.let {"+"+display(row.received!!)+" "+byId.getValue(it).unit()}
            val fee=if(row.fee>0) "Сбор −"+display(row.fee)+" "+w.unit() else null
            val vertical=stacked || amount.length>14 || (credit?.length ?: 0)>14 || (fee?.length ?: 0)>14
            val amounts:@Composable ()->Unit={
                Column {
                    Text(amount,color=if(row.amount<0) Color(0xffa43e2d) else Color(0xff126451))
                    if(credit!=null) Text(credit)
                    if(fee!=null) Text(fee)
                    if(!cancelled) TextButton({remove=row}) {Text("Отменить")}
                }
            }
            val openRow=Modifier.clickable {details=r.document}
            if(vertical) {
                Column(Modifier.fillMaxWidth().then(openRow).padding(vertical=8.dp),
                    verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(label,style=MaterialTheme.typography.titleMedium)
                    Text(info,style=MaterialTheme.typography.bodyMedium)
                    amounts()
                }
            } else ListItem(modifier=openRow,headlineContent={Text(label)},
                supportingContent={Text(info)},trailingContent=amounts)
            HorizontalDivider()
        }
    }
    remove?.let { row ->
        val review=remember(row) { ledger.paymentReview(row.revision.document) }
        // Transfers cannot be a TaxBasis or TaxPayment. Their confirmation
        // should appear immediately, even when the database is busy.
        val taxLoad=if(row.revision.kind==2) TaxJournalLoad(JournalTaxReview(row.revision.document,emptyList()))
            else rememberJournalTaxes(dao,row.revision.document)
        val taxes=taxLoad?.review
        val changes=remember(row,taxes) {
            when {
                taxes==null->emptyList()
                taxes.locked->taxes.details(row.revision.version,row.revision.voided)
                else->taxes.impact(row.edit(),true,ledger)+review?.impact(row.edit(),true).orEmpty()+
                    ledger.transferReversal(row)+ledger.impact(row.edit(),true)
            }
        }
        AlertDialog(onDismissRequest={remove=null},title={
            Text(if(taxes?.locked==true) "Налоговый платёж" else "Отменить операцию?")
        },
            text={Column {
                Text(row.revision.label+" · "+display(row.amount)+" "+byId.getValue(row.wallet).unit())
                when {
                    taxLoad==null->Text("Проверяем связи операции…")
                    taxes==null->Text("Не удалось проверить налоги. Повторите проверку.")
                    !taxes.locked->Text("Движения будут исключены из остатков. История сохранится.")
                }
                if(changes.isNotEmpty()) ImpactList(changes)
            }},
            confirmButton={ if(taxes!=null && !taxes.locked) TextButton({
                remove=null
                scope.launch {
                    try {
                        if(row.revision.kind==2) dao.commitTransferChange(row.edit(),true,review)
                        else dao.commitSourceChange(row.edit(),true,taxes)
                        error=""
                    }
                    catch (_: TaxJournalChanged) { error="Начисления или операция изменились. Проверьте запись заново." }
                    catch (e: Exception) { error=e.storageMessage("Отмена не выполнена. Проверьте связанные документы и доступное место.") }
                }
            }) { Text("Удалить") } },
            dismissButton={TextButton({remove=null}) {Text("Назад")}})
    }
}
