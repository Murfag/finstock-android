package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.*

fun rubles(value:Long?)=value?.let {display(it)+" ₽"} ?: "Нет полной оценки"

@Composable
private fun Bars(rows:List<GroupTotal>,metric:ProfitMetric,select:(List<Figure>)->Unit) {
    val years=remember(rows) {rows.groupBy {it.name.take(4)}.toSortedMap()}
    if(years.isEmpty()) {Text("Нет операций за период");return}
    var year by rememberSaveable {mutableStateOf(years.lastKey())}
    val shown=year.takeIf {it in years} ?: years.lastKey()
    if(years.size>1) Choice("Год графика",shown,years.keys.toList(),{it}) {year=it}
    val months=years.getValue(shown)
    val series=months.map {it.value}
    val max=series.filterNotNull().maxOfOrNull {kotlin.math.abs(it.toDouble())}?.coerceAtLeast(1.0) ?: 1.0
    val positive=MaterialTheme.colorScheme.primary
    val negative=MaterialTheme.colorScheme.error
    val gray=MaterialTheme.colorScheme.outline
    Text("Месяцы с записями · "+shown+". Нажмите столбец или сумму ниже.")
    if(series.any {it==null}) Text("Точка означает неполную оценку. Откройте месяц для проверки.")
    Canvas(Modifier.fillMaxWidth().height(132.dp).testTag("monthly-results")
        .semantics {contentDescription=metric.title+" за "+shown+". Суммы по месяцам ниже."}
        .pointerInput(months) {
        detectTapGestures {point->
            if(size.width>0) select(months[(point.x/size.width*months.size).toInt().coerceIn(months.indices)].rows)
        }
    }) {
        val w=size.width/series.size
        val base=size.height/2
        drawLine(gray,Offset(0f,base),Offset(size.width,base))
        series.forEachIndexed {i,y->
            if(y==null) drawCircle(gray,4.dp.toPx(),Offset(w*(i+0.5f),base))
            else {
                val h=(y/max*base).toFloat()
                drawRect(if(y<0) negative else positive,Offset((i+0.12f)*w,base-maxOf(0f,h)),Size(w*0.76f,kotlin.math.abs(h)))
            }
        }
    }
    months.forEach {m->TextButton({select(m.rows)}) {Text(m.name+" · "+rubles(m.value))}}
}

internal enum class ReportPreset(val title:String) {
    WEEK("Последние 7 дней"),TODAY("Сегодня"),YESTERDAY("Вчера"),
    MONTH("С начала месяца"),LAST_MONTH("Прошлый месяц"),
    YEAR("С начала года"),LAST_YEAR("Прошлый год");

    fun dates(today:LocalDate):ClosedRange<String> {
        val (from,to)=when(this) {
            WEEK -> today.minusDays(6) to today
            TODAY -> today to today
            YESTERDAY -> today.minusDays(1).let {it to it}
            MONTH -> today.withDayOfMonth(1) to today
            LAST_MONTH -> today.withDayOfMonth(1).let {it.minusMonths(1) to it.minusDays(1)}
            YEAR -> today.withDayOfYear(1) to today
            LAST_YEAR -> today.withDayOfYear(1).let {it.minusYears(1) to it.minusDays(1)}
        }
        return from.toString()..to.toString()
    }
}

@Composable
internal fun ReportScreen(db:PilotDb,resume:ReportExport?=null,exportReport:((ReportExport)->Unit)?=null,openedAt:Long?=null,close:()->Unit) {
    val scope=journalScope()
    val focus=LocalFocusManager.current
    var model by remember {mutableStateOf<Analytics?>(null)}
    val initialRange=remember {ReportPreset.YEAR.dates(LocalDate.now())}
    var first by remember {mutableStateOf(dateLabel(resume?.first ?: initialRange.start))}
    var last by remember {mutableStateOf(dateLabel(resume?.last ?: initialRange.endInclusive))}
    var method by remember {mutableStateOf(resume?.method ?: methods.first())}
    var client by remember {mutableStateOf(resume?.returnClient.orEmpty())}
    var compareBy by remember {mutableStateOf("Деятельность")}
    var clientsBy by remember {mutableStateOf("Клиент")}
    var group by remember {mutableStateOf((resume as? CashExport)?.group ?: "Категория")}
    var mode by remember {mutableStateOf(resume?.section ?: "Бизнес")}
    var details by remember {mutableStateOf<List<Figure>?>(null)}
    var bankLoan by remember {mutableStateOf<BankLoan?>(null)}
    var statement by remember {mutableStateOf<StatementReview?>(null)}
    var creditEntry by remember {mutableStateOf<Posted?>(null)}
    var doc by remember {mutableStateOf<Figure?>(null)}
    var error by remember {mutableStateOf("")}
    var comparison by remember {mutableStateOf<CostComparison?>(null)}
    var applied by remember {mutableStateOf(emptyList<String>())}
    var busy by remember {mutableStateOf(false)}
    val timing=remember {ReportTiming()}
    var showTiming by remember {mutableStateOf(false)}
    fun refresh(initial:Boolean=false,automatic:Boolean=false) {
        if(busy) return
        busy=true
        val args=listOf(first,last,method,client)
        when {
            initial && openedAt!=null -> timing.start(ReportStep.OPEN,openedAt)
            initial || automatic -> timing.cancel()
            applied.isNotEmpty() && args!=applied && args.drop(2)==applied.drop(2) -> timing.start(ReportStep.PERIOD)
            else -> timing.start(ReportStep.RECALCULATE)
        }
        scope.launch {
            try {
                val source=model ?: db.analytics().also {model=it}
                comparison=withContext(Dispatchers.Default) {source.comparison(parseDate(args[0]),parseDate(args[1]),args[2],args[3])}
                if(args!=listOf(first,last,method,client)) timing.cancel()
                applied=args
                error=""
            } catch(e:CancellationException) {throw e}
            catch(_:Exception) {
                timing.cancel()
                error="Не удалось рассчитать отчёт. Проверьте даты и исходные данные."
            }
            finally {busy=false}
        }
    }
    DisposableEffect(Unit) {refresh(initial=true);onDispose {timing.cancel()}}
    val holder=rememberSaveableStateHolder()
    var branchChoices by remember {mutableStateOf<List<CashBranch>?>(null)}
    fun back() {
        if(showTiming) {holder.removeState("timing");showTiming=false;return}
        if(details!=null) timing.cancel()
        if(branchChoices!=null) {holder.removeState("choose-branch");branchChoices=null}
        else if(creditEntry!=null) {holder.removeState("payment");creditEntry=null}
        else if(bankLoan!=null) {holder.removeState("bank-loan");bankLoan=null}
        else if(statement!=null) {holder.removeState("statement");statement=null}
        else if(doc!=null) {holder.removeState("entry");doc=null}
        else if(details!=null) {holder.removeState("list");details=null} else close()
    }
    BackHandler {back()}
    // Keep completed sections when showing a document. Rebuild them on
    // filter, section or snapshot changes, not on the back gesture.
    val taxRows=remember(model,mode,applied) {ReportLoad<List<TaxClosing>>()}
    val bankLoanRows=remember(model,mode,applied) {ReportLoad<List<BankLoan>>()}
    val cardRows=remember(model,mode,applied) {ReportLoad<CardOverview>()}
    val accountRows=remember(model,mode,applied) {ReportLoad<List<WalletPeriod>>()}
    var cashFilter by remember {mutableStateOf((resume as? CashExport)?.filter ?: CashSelection())}
    val cashRows=remember(model,mode,applied,cashFilter,group) {ReportLoad<CashView>()}
    val clientRows=remember(model,mode,applied) {ReportLoad<List<ClientFigures>>()}
    val customerRows=remember(model,mode,applied) {ReportLoad<CustomerClosing>()}
    val carrierRows=remember(model,mode,applied) {ReportLoad<CarrierClosing>()}
    val supplierRows=remember(model,mode,applied) {ReportLoad<SupplierClosing>()}
    var site by remember {mutableStateOf((resume as? StockExport)?.site.orEmpty())}
    val stockRows=remember(model,mode,applied,site) {ReportLoad<StockSummary>()}
    val materialRows=remember(model,mode,applied) {ReportLoad<MaterialPeriod>()}
    val workRows=remember(model,mode,applied) {ReportLoad<List<WorkResult>>()}
    val profitReferences=remember(model,applied) {ProfitReferences()}
    val bridgeRows=remember(model,applied) {ReportLoad<ProfitBridge>()}
    val revenueRows=remember(model,applied) {ReportLoad<RevenueCheck>()}
    val profitRows=remember(comparison) {ReportLoad<List<GroupTotal>>()}
    val periodTaxRows=remember(model,applied) {ReportLoad<List<TaxPosition>>()}
    val rows=details
    holder.SaveableStateProvider(when {
        showTiming->"timing"
        branchChoices!=null->"choose-branch"
        creditEntry!=null->"payment"
        bankLoan!=null->"bank-loan"
        statement!=null->"statement"
        doc!=null->"entry"
        rows!=null->"list"
        else->"report-"+mode
    }) {
        Sheet {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton({back()}) {Text("Назад")}
                if(!showTiming && branchChoices==null && doc==null && statement==null && bankLoan==null && creditEntry==null)
                    TextButton({showTiming=true},enabled=!busy && model!=null && timing.pending==null) {Text("Время отклика")}
            }
            if(showTiming) {
                TimingPanel(timing,model?.book?.live?.size ?: 0)
                return@Sheet
            }
            val choices=branchChoices
            if(choices!=null) {
                CashCategoryPicker(choices) {
                    cashFilter=cashFilter.copy(branch=it)
                    back()
                }
                return@Sheet
            }
            if(error.isNotBlank()) Text(error)
            val a=model
            if(busy) LinearProgressIndicator()
            if(a==null) {if(!busy) Button({refresh()}) {Text("Повторить")};return@Sheet}
            val s=a.sales
            val selectedLoan=bankLoan
            if(selectedLoan!=null) {
                val payment=creditEntry
                Text(selectedLoan.wallet.name+" · график кредита",style=MaterialTheme.typography.titleLarge)
                if(payment==null) {
                    val cutoff=selectedLoan.cutoff
                    if(cutoff==null) {
                        Text("График не задан · по "+applied[1]+" включительно")
                        UnlinkedLoanPanel(selectedLoan.wallet,selectedLoan.unlinked) {creditEntry=it}
                    } else LoanBreakdown(selectedLoan.contract,selectedLoan.wallet,cutoff) {creditEntry=it}
                } else if(selectedLoan.unlinked.any {it.entry.revision.document==payment.revision.document}) {
                    Text("Перевод без привязки от "+dateLabel(payment.revision.day))
                    Text("Перевод не уменьшает долг по графику.")
                    CashDocumentDetails(a.book,payment)
                } else {
                    Text("Платёж по кредиту от "+dateLabel(payment.revision.day))
                    CashDocumentDetails(a.book,payment,"Проценты и комиссия")
                }
                return@Sheet
            }
            val card=statement
            val transferDetail=creditEntry
            if(card==null && transferDetail!=null) {
                if(doc==null) {
                    Text("Перевод без выписки от "+dateLabel(transferDetail.revision.day))
                    Text("Обязательный платёж и сумма для льготы не изменились.")
                } else {
                    Text("Платёж от "+dateLabel(transferDetail.revision.day))
                    Text("Показана вся операция. Доля этой закупки указана в накладной.")
                }
                CashDocumentDetails(a.book,transferDetail)
                return@Sheet
            }
            if(card!=null) {
                val payment=creditEntry
                Text(card.wallet.name+" · "+dateLabel(card.terms.end),style=MaterialTheme.typography.titleLarge)
                if(payment==null) {
                    StatementAmounts(card,parseDate(applied[1]))
                    Text("Зачисления по "+applied[1]+" включительно, без комиссии")
                    if(card.payments.isEmpty()) Text("На эту дату зачислений нет.")
                    else ReportPage(card.payments) {p->
                        TextButton({creditEntry=p}) {
                            Text(dateLabel(p.revision.day)+" · +"+display(requireNotNull(p.received))+" "+card.wallet.currency)
                        }
                    }
                } else {
                    Text("Зачисление от "+dateLabel(payment.revision.day))
                    CashDocumentDetails(a.book,payment)
                }
                return@Sheet
            }
            if(rows!=null) {
                val current=doc
                if(current==null) {
                    DetailRows(rows,applied[2]) {timing.cancel();doc=it}
                    ReportFrame(timing,detail=true)
                } else {
                    val doc=current.document
                    Text(current.title,style=MaterialTheme.typography.titleLarge)
                    Text(dateLabel(current.day)+" · "+if(current.valuation==null) rubles(current.value) else "Изменение · "+rubles(current.value))
                    current.valuation?.let {Text(it.label(applied[2]))}
                    if(current.stockMove.isNotEmpty()) StockProofDetails(a,current,applied[2])
                    else if(current.materialMove.isNotEmpty()) MaterialMovementDetails(a,current,applied[2],parseDate(applied[1]))
                    else if(current.settlement.isNotBlank()) {
                        val w=a.book.wallets.single {it.id==current.settlement}
                        if(w.isTradeOpening) {
                            val key=w.checkPrincipal()
                            Text(a.sales.trade.name(key.party)+" · "+key.reference)
                            Text("На конец "+dateLabel(w.since)+" · "+rubles(Math.abs(w.opening)))
                            for(r in a.book.live.filter {it.revision.day<=current.day && (it.wallet==w.id || it.target==w.id)}) {
                                Text(dateLabel(r.revision.day)+" · погашено "+rubles(-r.amount))
                            }
                        } else LoanDetails(a,current)
                    }
                    else if(current.lot!=null) LotDetails(a,current,applied[2])
                    else if(current.purchaseRole.isNotBlank()) PurchaseDetails(a,current) {creditEntry=it}
                    else when(current.origin) {
                        ReportOrigin.SALE,ReportOrigin.CURRENT_SALE -> SaleDetails(a,current,parseDate(applied[1]),applied[2])
                        ReportOrigin.MONEY -> s.cash[doc]?.let {r->CashDocumentDetails(a.book,r)}
                        ReportOrigin.LOSS -> s.shop.stages.find {it.id==doc && it.totalLoss}?.let {c->
                            StageDetails(a,c,applied[2],parseDate(applied[1]))
                        }
                        ReportOrigin.TAX -> TaxReportDetails(a.tax,current,parseDate(applied[1]),parseDate(applied[0]))
                    }
                }
                return@Sheet
            }
            Text("Отчёты",style=MaterialTheme.typography.headlineSmall)
            Choice("Раздел",mode,listOf("Бизнес","Деньги","Склад","Производство","Клиенты","Долги","Доходность","Сверка расходов"),{it}) {mode=it}
            Field(first,"С") {first=it}
            Field(last,"По") {last=it}
            Choice("Оценка",method,methods,{it}) {method=it}
            Choice(if(mode=="Долги") "Покупатель на дату" else "Клиент для прибыли",client,listOf("")+s.historyClients.map {it.id},{if(it=="") "Все" else s.trade.name(it)}) {client=it}
            Row {
                Button({focus.clearFocus();refresh()},Modifier.weight(1f,fill=false),enabled=!busy) {Text("Рассчитать")}
                Box(Modifier.weight(1f,fill=false)) {
                    var choosing by remember {mutableStateOf(false)}
                    TextButton({focus.clearFocus();choosing=true},enabled=!busy) {Text("Период")}
                    DropdownMenu(expanded=choosing,onDismissRequest={choosing=false}) {
                        ReportPreset.entries.forEach {preset->
                            DropdownMenuItem(text={Text(preset.title)},enabled=!busy,onClick={
                                choosing=false
                                val range=preset.dates(LocalDate.now())
                                first=dateLabel(range.start)
                                last=dateLabel(range.endInclusive)
                                refresh()
                            })
                        }
                    }
                }
            }
            val compare=comparison ?: return@Sheet
            val r=compare.chosen
            if(applied!=listOf(first,last,method,client)) {Text("Примените новые параметры");return@Sheet}
            val range=parseDate(first)..parseDate(last)
            if(!busy && error.isEmpty()) ReportFrame(timing,detail=false)
            fun openRows(source:()->List<Figure>) {
                timing.start(ReportStep.LIST)
                details=source()
            }
            fun selectRows(list:List<Figure>) {openRows {list}}
            @Composable fun metric(title:String,lines:List<Figure>,value:Long?=lines.sumKnown()) {
                TextButton({openRows {lines}}) {Text(title+" · "+rubles(value))}
            }
            if(mode=="Склад") {
                val sites=remember(a) {a.sales.stock.places.sortedBy {it.name}.map {it.id}}
                if(sites.isNotEmpty()) Choice("Место хранения",site,listOf("")+sites,
                    {if(it.isEmpty()) "Все склады" else a.places.getValue(it).name}) {site=it}
                if(client.isNotBlank()) Text("Склад показывает запасы всех клиентов на конец периода.")
            }
            if(mode in listOf("Бизнес","Склад","Производство","Доходность") && (mode!="Склад" || site.isEmpty())) {
                if(method!=methods.first()) {
                    Text("Отклонение от оценки по экземпляру",style=MaterialTheme.typography.titleMedium)
                    @Composable fun change(title:String,value:Long?,source:()->List<Figure>) {
                        TextButton(enabled=!busy,onClick={
                            if(!busy) {
                                busy=true
                                timing.start(ReportStep.LIST)
                                scope.launch {
                                    try {
                                        details=withContext(Dispatchers.Default) {source()}
                                        error=""
                                    } catch(ex:CancellationException) {throw ex}
                                    catch(_:Exception) {timing.cancel();error="Не удалось сопоставить строки двух оценок. Пересчитайте отчёт."}
                                    finally {busy=false}
                                }
                            }
                        }) {Text(title+" · "+rubles(value))}
                    }
                    change("Изменение результата сделок",compare.resultDelta,compare::saleChanges)
                    change("Изменение ожидаемого результата",compare.expectedDelta,compare::expectedChanges)
                    if(client.isBlank()) {
                        change("Изменение до налогов",compare.beforeDelta,compare::beforeChanges)
                        change("Изменение стоимости запасов",compare.inventoryDelta,compare::stockChanges)
                    }
                    Text("Изменён только отчёт. Физические остатки не менялись.")
                }
                if(compare.missing.isNotEmpty()) TextButton({openRows {compare.missing}}) {
                    Text("Без полной оценки · "+compare.missing.size)
                }
            }
            when(mode) {
                "Бизнес"-> {
                    metric("Выручка",r.revenue)
                    var showReceipts by rememberSaveable(range.start,range.endInclusive,client) {
                        mutableStateOf(resume is RevenueExport && resume.first==range.start &&
                            resume.last==range.endInclusive && resume.returnClient==client)
                    }
                    TextButton({showReceipts=!showReceipts}) {
                        Text(if(showReceipts) "Скрыть сверку выручки" else "Сверить с оплатами покупателей")
                    }
                    if(showReceipts) {
                        val loaded by revenueRows.read(range,client) {
                            withContext(Dispatchers.Default) {s.revenueCheck(range,client,r.revenue)}
                        }
                        val receipts=loaded
                        if(receipts==null) LinearProgressIndicator() else {
                            Text("Только платежи покупателей из продаж. Нажмите сумму для просмотра платежей.")
                            metric("Получено за период",receipts.received,receipts.total(receipts.received))
                            metric("Вычесть · пока вне выручки",receipts.deferred,receipts.total(receipts.deferred))
                            metric("Добавить · из прежних оплат",receipts.earlier,receipts.total(receipts.earlier))
                            if(receipts.result!=null && receipts.reconciled && receipts.result==r.revenue.sumKnown())
                                Text("Выручка по оплатам совпала · "+rubles(receipts.result))
                            else Text("Не удалось сверить выручку. Проверьте платежи и их распределение.",color=MaterialTheme.colorScheme.error)
                            if(exportReport!=null && receipts.reconciled && receipts.result!=null) {
                                OutlinedButton({
                                    exportReport(RevenueExport(range.start,range.endInclusive,method,client,
                                        if(client.isBlank()) "" else s.trade.name(client)))
                                },enabled=!busy) {Text("Сверка выручки в Excel и PDF")}
                            }
                            Text("Вычитаются авансы и доли оплат по ещё не исполненным или не полностью оплаченным сделкам. Из прежних оплат добавляются только доли признанных сейчас сделок.")
                        }
                    }
                    var showProfit by rememberSaveable(range.start,range.endInclusive,client,method) {
                        mutableStateOf(resume is ProfitExport && resume.first==range.start &&
                            resume.last==range.endInclusive && resume.returnClient==client && resume.method==method)
                    }
                    TextButton({showProfit=!showProfit}) {
                        Text(if(showProfit) "Скрыть статьи прибыли" else "Разобрать прибыль по статьям")
                    }
                    if(showProfit) {
                        val loaded by bridgeRows.read(range,client) {
                            withContext(Dispatchers.Default) {a.profitBridge(range.endInclusive,method,client,r)}
                        }
                        val bridge=loaded
                        if(bridge==null) LinearProgressIndicator() else {
                            Text("По дате признания сделки. Расходы со знаком минус. Нажмите статью для просмотра документов.")
                            for(part in bridge.parts) if(part.rows.isNotEmpty()) metric(part.title,part.rows,part.amount)
                            if(client.isNotBlank()) Text("Для покупателя показан только результат его сделок.")
                            HorizontalDivider()
                            for((title,value) in bridge.results) Text("Итог · "+title+" · "+rubles(value))
                            if(bridge.adjustments>0) Text("Проверьте начисления ИП · "+bridge.adjustments)
                            when {
                                !bridge.reconciled -> Text("Статьи расходятся с отчётом. Проверьте операции.",color=MaterialTheme.colorScheme.error)
                                !bridge.complete -> Text("Оценка неполная. Неизвестные затраты не заменяются нулём.")
                                else -> Text("Суммы по статьям совпали с отчётом.")
                            }
                            if(bridge.reconciled) ProfitControlPanel(bridge,profitReferences) {selectRows(it)}
                            if(exportReport!=null && bridge.reconciled) OutlinedButton({
                                exportReport(ProfitExport(range.start,range.endInclusive,method,client,
                                    if(client.isBlank()) "" else s.trade.name(client)))
                            },enabled=!busy) {Text("Статьи прибыли в Excel и PDF")}
                        }
                    }
                    metric("Результат сделок",r.earned)
                    metric("Ожидается по исполненным на конец периода",r.expected)
                    if(client.isBlank()) {
                        metric("Общие расходы",r.common)
                        TextButton({openRows {r.breakdown(false)}}) {Text("До налогов · "+rubles(r.before))}
                        metric("Налоги ИП",r.taxes)
                        val payments=remember(a,range) {a.tax.businessPayments(range)}
                        if(payments.isNotEmpty()) {
                            metric("Уплачено за период · ИП",payments,runCatching {payments.sumKnown()}.getOrNull())
                            Text("Платежи показаны по дате списания. Прибыль уменьшают только начисления.")
                        }
                        if(r.adjustments>0) Text("Проверьте начисления · "+r.adjustments)
                        FilledTonalButton({openRows {r.breakdown(true)}}) {
                            Text("Чистая прибыль · "+rubles(r.net),style=MaterialTheme.typography.titleLarge)
                        }
                        val time=remember(a,r,range) {a.periodWork(range.start,range.endInclusive,r)}
                        var showWork by rememberSaveable(range.start,range.endInclusive) {mutableStateOf(false)}
                        TextButton({showWork=!showWork}) {Text("Время по датам работ · "+time.duration)}
                        if(showWork) {
                            if(time.entries.isEmpty()) Text("Записей за период нет") else WorkChart(time.entries)
                        }
                        if(time.untimed>0) Text("Без длительности · "+time.untimed+". Ставка учитывает только записанные минуты.")
                        if(time.minutes>0) {
                            TextButton({openRows {r.breakdown(false)}}) {Text("До налогов за час · "+rubles(time.before))}
                            TextButton({openRows {r.breakdown(true)}}) {Text("После налогов за час · "+rubles(time.net))}
                            Text("Нажмите ставку, чтобы проверить состав прибыли. Откройте время по датам работ, чтобы сверить "+time.minutes+" мин.")
                            if(time.goal!=null) {
                                Text("Цель за час · "+rubles(time.goal))
                                Text("После налогов относительно цели · "+rubles(time.difference))
                            }
                            Text("Прибыль периода разделена на записанное за эти даты время, включая поездки и работу по неоплаченным заказам.")
                        } else Text("Для расчёта за час укажите длительность работы")
                        metric("Другие личные доходы",r.privateIncome)
                        TextButton({openRows {r.breakdown(true,true)}}) {Text("Личные доходы с прибылью ИП · "+rubles(r.personal))}
                        val other=a.book.live.filter {it.revision.business && it.revision.kind==1 && it.revision.day in range && it.revision.document !in a.allocated}
                        if(other.isNotEmpty()) metric("Поступления ИП вне сделок · не включены",other.map {Figure(it.revision.day,it.revision.label,a.book.valuation.costs[it.revision.document]?.rub,it.revision.document)})
                    }
                    TextButton({openRows {r.timed}},enabled=r.timed.isNotEmpty()) {
                        Text("За час по признанным сделкам до общих расходов · "+rubles(r.hourly)+" · сделок без времени "+r.noTime)
                    }
                    var selected by rememberSaveable {mutableStateOf(ProfitMetric.DEALS)}
                    val metric=if(client.isBlank()) selected else ProfitMetric.DEALS
                    if(client.isBlank()) {
                        Choice("По месяцам",metric,ProfitMetric.entries,{it.title}) {selected=it}
                        if(metric!=ProfitMetric.DEALS) Text("Общие расходы включают полные потери по дате этапа.")
                        if(metric==ProfitMetric.NET) Text("Налоги учтены на конец периода начисления. Оплата повторно не вычитается.")
                    } else Text("Результат сделок по месяцам",style=MaterialTheme.typography.titleMedium)
                    val months by profitRows.read(metric) {
                        withContext(Dispatchers.Default) {r.monthly(metric)}
                    }
                    val data=months
                    if(data==null) LinearProgressIndicator() else Bars(data,metric,::selectRows)
                }
                "Деньги"-> {
                    val periods by accountRows.read(range) {
                        withContext(Dispatchers.Default) {a.book.walletPeriods(range)}
                    }
                    val accounts=periods
                    if(accounts==null) {LinearProgressIndicator();return@Sheet}
                    val wallets=remember(accounts) {accounts.moneyAccounts()}
                    Choice("Группировка",group,listOf("Категория","Кошелёк","Месяц","День","Метка"),{it}) {group=it}
                    val order=chartOrder((resume as? CashExport)?.order ?: "Как в отчёте")
                    val filter=cashFilter
                    val grouping=group
                    val current by key(range,grouping,filter) {
                        cashRows.read(range,grouping) {
                            withContext(Dispatchers.Default) {filter.applyTo(accounts,grouping)}
                        }
                    }
                    val view=current
                    if(view==null) {LinearProgressIndicator();return@Sheet}
                    val names=remember(wallets) {wallets.associate {it.wallet.id to it.name}}
                    Choice("Счёт отчёта",filter.account,listOf("")+names.keys,
                        {if(it.isEmpty()) "Все счета" else names[it] ?: "Нет в периоде"}) {
                        cashFilter=filter.copy(account=it)
                    }
                    Choice("Назначение",filter.purpose,CashPurpose.values().toList(),{it.label}) {
                        cashFilter=filter.copy(purpose=it)
                    }
                    Choice("Метка операции",filter.tag,listOf(MovementTag(),MovementTag(""))+view.tags,{it.label}) {
                        cashFilter=filter.copy(tag=it)
                    }
                    if(view.branches.isNotEmpty() || filter.branch!=null) {
                        OutlinedButton({branchChoices=view.branches}) {
                            Text("Ветка категорий · "+(filter.branch?.label ?: "Все категории"))
                        }
                        if(filter.branch!=null) Text("Включены подкатегории. Переводы и операции без связи с веткой исключены.")
                    }
                    if(filter!=CashSelection()) TextButton({cashFilter=CashSelection()}) {Text("Сбросить отбор денег")}
                    if(client.isNotBlank()) Text("Выбор клиента действует на сделки и доходность. В этом разделе действуют только фильтры денег и период.")
                    if(accounts.size!=wallets.size) Text("Займы и долги до переноса вынесены в раздел «Долги». В переводах учтена только сторона денежного счёта.")
                    if(view.balances.isEmpty()) {
                        Text("Нет доступных денежных счетов на эту дату.")
                        return@Sheet
                    }
                    if(exportReport!=null) OutlinedButton({
                        exportReport(CashExport(range.start,range.endInclusive,method,filter,
                            if(filter.account.isEmpty()) "" else names.getValue(filter.account),grouping,order,client))
                    },enabled=!busy) {Text("Деньги в Excel и PDF")}
                    Text("Остатки на "+last,style=MaterialTheme.typography.titleMedium)
                    Text("Остатки включают начальные суммы и долги по картам. Нажмите на итог в валюте или конечный остаток для полной расшифровки в рублях.")
                    if(filter.limited) Text("Назначение, метка и категория ограничивают только движения и графики. Остатки показаны по всем операциям выбранных счетов.")
                    for((unit,bucket) in view.balances.groupBy {it.wallet.currency}) {
                        val sum=bucket.fold(java.math.BigDecimal.ZERO) {v,x->v+java.math.BigDecimal.valueOf(x.end.quantity,2)}
                        TextButton({openRows {bucket.flatMap {it.explain(range.start)}}}) {
                            Text("Всего "+sum.toPlainString().replace('.',',')+" "+unit,style=MaterialTheme.typography.titleMedium)
                        }
                        for(x in bucket) {
                            val startDay=maxOf(range.start,x.wallet.since)
                            Text(x.name+" · "+dateLabel(startDay)+" до операций · "+display(x.start.quantity)+" "+unit)
                            TextButton({openRows {x.explain(range.start)}}) {
                                Text("На конец · "+display(x.end.quantity)+" "+unit+
                                    if(unit=="RUB") "" else " · "+rubles(x.end.rub))
                            }
                            val entries=view.movements.getValue(x.wallet.id)
                            if(entries.isNotEmpty()) {
                                val title=if(filter.limited) "Движения по отбору" else "Движения"
                                metric(title+" · "+x.wallet.name,entries.map {it.signed()})
                            }
                        }
                    }
                    HorizontalDivider()
                    if(group=="Метка") Text("Одна операция может входить в несколько меток. Общий итог учитывает её один раз.")
                    if(view.sections.isEmpty()) Text("По этому отбору движений нет.")
                    else key(range,group,filter) {
                        val sections=cashSections
                        for((kind,section) in sections.withIndex()) key(kind) {
                            Text(section,style=MaterialTheme.typography.titleMedium)
                            val sectionRows=view.sections[kind].orEmpty()
                            if(sectionRows.isNotEmpty()) metric("Всего · "+section,sectionRows)
                            GroupChart(section,view.groups[kind].orEmpty(),order,::selectRows)
                        }
                    }
                }
                "Склад"-> {
                    val selected=site
                    val movement by stockRows.read(range,method) {
                        withContext(Dispatchers.Default) {
                            StockSummary(a.sales.stock.positions(range.endInclusive,r.inventory),
                                a.stockTurnover(range.start,range.endInclusive,method),selected)
                        }
                    }
                    val order=chartOrder((resume as? StockExport)?.order ?: "Как в отчёте")
                    val flow=movement
                    if(flow==null) LinearProgressIndicator() else {
                        metric("Стоимость на "+last,flow.balances)
                        if(exportReport!=null) OutlinedButton({
                            exportReport(StockExport(range.start,range.endInclusive,method,selected,
                                if(selected.isEmpty()) "" else a.places.getValue(selected).name,order,client))
                        },enabled=!busy) {Text("Склад в Excel и PDF")}
                        if(selected.isNotEmpty() && method!=methods.first()) {
                            val changes=remember(compare,selected) {
                                compare.stockChanges().filter {it.lot?.second==selected}
                            }
                            metric("Изменение стоимости запасов",changes)
                        }
                        if(flow.balances.isEmpty()) Text("На эту дату остатков нет.")
                        if(flow.groups.isNotEmpty()) {
                            Text("Количество на "+last,style=MaterialTheme.typography.titleMedium)
                            key(selected,range) {
                                ReportPage(flow.groups) {bucket->
                                    TextButton({openRows {bucket.lines}}) {Text(bucket.caption)}
                                }
                            }
                            if(flow.hasLengths) Text("После частичного расхода длина рулона расчётная. В расшифровке указана стоимость всей позиции, включая рулоны без метража.")
                        }
                        if(flow.routes.isNotEmpty()) {
                            TextButton({openRows {flow.routes}}) {Text("Перемещения между складами · "+flow.routes.size)}
                            Text("Каждая строка показывает путь одного экземпляра. Перемещение не меняет общую стоимость запасов.")
                        }
                        if(flow.incoming.isNotEmpty() || flow.outgoing.isNotEmpty()) {
                            Text("Движения за период",style=MaterialTheme.typography.titleMedium)
                            Text("Поступления включают введённые начальные остатки. Выбытия уменьшают запас.")
                            if(flow.incoming.isNotEmpty()) metric("Поступления",flow.incoming)
                            if(flow.outgoing.isNotEmpty()) metric("Выбытия",flow.outgoing)
                        }
                        if(flow.balances.isNotEmpty()) {
                            Text("Откройте позицию для просмотра партий и движений на конец периода.")
                            val stocks=remember(flow) {flow.balances.map {it.title to listOf(it)}}
                            key(selected) {
                                GroupChart("Склад",stocks,order) {lines->details=flow.balances;doc=lines.single()}
                            }
                        }
                    }
                }
                "Производство"-> {
                    val times=s.shop.times.filter {it.day in range}
                    Text("Рабочее время "+times.sumOf {it.minutes?.toLong() ?: 0L}+" мин")
                    val missing=times.count {it.minutes==null}
                    if(missing>0) Text("Итог неполный. Без длительности · "+missing)
                    WorkChart(times)
                    val materials by materialRows.read(range,method) {
                        withContext(Dispatchers.Default) {a.materialPeriod(range.start,range.endInclusive,method)}
                    }
                    materials?.takeIf {it.visible}?.let {period->
                        Text("Сверка сырья без выпуска",style=MaterialTheme.typography.titleMedium)
                        Text("По всем партиям без выпуска. К начальному остатку прибавьте списания и вычтите закрытое сырьё. Прямые затраты в остаток не входят.")
                        for((title,lines) in period.sections()) {
                            if(lines.isEmpty()) Text(title+" · "+rubles(0L))
                            else metric(title,lines)
                        }
                        if(period.impact.isNotEmpty())
                            Text("Потери уже учтены в общих расходах в день подтверждения. Повторно вычитать их не нужно.")
                        if(client.isBlank()) remember(a,range,r) {a.lossTiming(range.start,r)}?.let {example->
                            Text("Если учитывать потерю в день списания",style=MaterialTheme.typography.titleMedium)
                            Text("Только для сравнения. Переносится весь расход подтверждённого этапа, включая прямые затраты. Списание до начала периода исключается из варианта. Журнал и прибыль не меняются.")
                            metric("Этапы с разными датами",example.moved)
                            metric("Чистая прибыль по подтверждению",example.confirmed)
                            metric("Для сравнения по списанию",example.issued)
                            ReportPage(remember(example) {example.monthly(range.endInclusive)}) {line->
                                Text(line.day.take(7)+" · "+line.title+" · "+rubles(line.value))
                            }
                        }
                    }
                    var expanded by rememberSaveable(applied) {mutableStateOf("")}
                    val targets=remember(s) {s.shop.plans.groupBy {it.batch to it.stage}}
                    val outputs=remember(s) {s.shop.outputs.groupBy {it.action}}
                    ReportPage(s.shop.stages.filter {it.day in range}) {c->
                        HorizontalDivider()
                        Text(dateLabel(c.day)+" · "+c.batch.take(6)+" · этап "+c.stage)
                        for(t in targets[c.batch to c.stage].orEmpty().filter {it.role==OUTPUT})
                            Text("План "+s.trade.item(t.variant).name+" · "+t.need+" "+t.unit)
                        for(y in outputs[c.id].orEmpty()) {
                            val x=s.items.getValue(y.item)
                            Text("Факт "+s.trade.item(x.variant).name+" · "+x.initial+" "+s.stock.catalog.typeOf(s.trade.item(x.variant)).unit)
                        }
                        if(c.loss.isNotEmpty()) Text("Потери "+c.loss+" м")
                        if(c.totalLoss) Text("Полная потеря")
                        TextButton({expanded=if(expanded==c.id) "" else c.id}) {
                            Text(if(expanded==c.id) "Свернуть этап" else "Из чего сложилась стоимость")
                        }
                        if(expanded==c.id) key(c.id) {StageDetails(a,c,method,range.endInclusive)}
                    }
                }
                "Клиенты"-> {
                    Choice("Сгруппировать по",clientsBy,listOf("Клиент","Город","Канал"),{it}) {clientsBy=it}
                    Text("Отгрузки и услуги учитываются на дату исполнения без возмещения доставки. Оплаты включают авансы.")
                    Text("Долги и авансы на "+last+" включают остатки до начала периода. Они не вычитаются друг из друга.")
                    val groups by clientRows.read(range,client,clientsBy) {
                        withContext(Dispatchers.Default) {a.clientsFor(range,client,clientsBy,r.revenue)}
                    }
                    if(groups==null) LinearProgressIndicator()
                    val order=chartOrder()
                    Text("Передано за период",style=MaterialTheme.typography.titleMedium)
                    val delivered=remember(groups) {groups.orEmpty().filter {it.delivered.isNotEmpty()}.map {it.name to it.delivered}}
                    if(groups!=null) GroupChart("Передано · "+clientsBy,delivered,order,::selectRows)
                    val sorted=remember(groups,order) {
                        when(order) {
                            "По сумме"->groups.orEmpty().sortedByDescending {it.delivered.sumKnown()}
                            "По названию"->groups.orEmpty().sortedBy {it.name.lowercase()}
                            else->groups.orEmpty()
                        }
                    }
                    ReportPage(sorted) {g->
                        HorizontalDivider()
                        Text(g.name,style=MaterialTheme.typography.titleMedium)
                        for((unit,q) in g.quantities) Text(q.label()+" "+unit)
                        metric("Передано за период",g.delivered)
                        metric("Признанная выручка",g.recognized)
                        metric("Поступило с авансами",g.received)
                        metric("Осталось по сделкам на дату",g.open)
                        if(g.carried.isNotEmpty()) metric("Долг до переноса на дату",g.carried)
                        metric("Свободные авансы на дату",g.advances)
                    }
                }
                "Доходность"-> {
                    Choice("Сравнить",compareBy,listOf("Деятельность","Товар или услуга","Заказ"),{it}) {compareBy=it}
                    Text("По дате признания прибыли, до общих расходов. В расчёт за час входят только сделки с указанным временем.")
                    val sort=chartOrder()
                    val groups by workRows.read(compareBy,sort) {
                        withContext(Dispatchers.Default) {
                            val all=a.compareWork(r,compareBy)
                            if(sort=="По сумме") all.sortedByDescending {it.earned.sumKnown()} else all
                        }
                    }
                    val result=groups
                    if(result==null) {LinearProgressIndicator();return@Sheet}
                    if(result.isEmpty()) Text("Нет полностью оплаченных и исполненных сделок за период")
                    ReportPage(result) {g->
                        HorizontalDivider()
                        Text(g.name,style=MaterialTheme.typography.titleMedium)
                        metric("Результат всех сделок",g.earned)
                        metric("Результат сделок с временем",g.timed)
                        Text("Часов "+g.hours.setScale(2,java.math.RoundingMode.HALF_UP).label()+" · без времени "+g.noTime)
                        TextButton({openRows {g.timed}},enabled=g.timed.isNotEmpty()) {Text("За час · "+rubles(g.hourly))}
                        val goal=s.shop.goal
                        if(goal!=null && g.hourly!=null) Text("Отклонение от цели · "+rubles(g.hourly-goal))
                        Bars(remember(g.earned) {g.earned.monthlyTotals()},ProfitMetric.DEALS,::selectRows)
                    }
                }
                "Сверка расходов"->ReconcilePanel(a,range,busy) {target,row,party,remove->
                    if(!busy) {
                        busy=true
                        scope.launch {
                            try {
                                db.reconcileExpense(target,row,party,remove)
                                model=null
                                comparison=null
                                busy=false
                                refresh(automatic=true)
                            } catch(_:Exception) {
                                error="Связь не изменена. Проверьте сумму, назначение и другие привязки платежа."
                                busy=false
                            }
                        }
                    }
                }
                "Долги"-> {
                    if(client.isBlank() && a.tax.latest.isNotEmpty()) {
                        val cutoff=range.endInclusive
                        val balances by taxRows.read(cutoff) {
                            withContext(Dispatchers.Default) {a.tax.closingTaxes(cutoff)}
                        }
                        val groups=balances
                        if(groups==null) LinearProgressIndicator()
                        else if(groups.isNotEmpty()) {
                            Text("Налоги и взносы на "+last,style=MaterialTheme.typography.titleMedium)
                            Text("Суммы по последним версиям с учётом оплат по этот день. Долг показан с конца периода или срока, что наступит раньше. Ранние платежи и переплаты показаны отдельно.")
                            for(group in groups) {
                                for((name,lines) in group.sections()) {
                                    if(lines.isNotEmpty()) metric(group.profile+" · "+name,lines,lines.taxTotal())
                                    else if(lines===group.unpaid) Text(group.profile+" · К оплате · "+rubles(0L))
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    if(client.isBlank() && a.tax.latest.isNotEmpty()) {
                        val positions by periodTaxRows.read(range) {
                            withContext(Dispatchers.Default) {a.tax.positions(range.start,range.endInclusive)}
                        }
                        val closed=positions.orEmpty().filter {it.closing==0L}.map {it.figure()}
                        if(closed.isNotEmpty()) metric("ИП · Закрыто за период",closed)
                    }
                    if(client.isBlank() && a.book.contracts.any {it.type==LOAN}) {
                        val cutoff=range.endInclusive
                        val loans by bankLoanRows.read(cutoff) {
                            withContext(Dispatchers.Default) {a.book.bankLoans(cutoff)}
                        }
                        val current=loans
                        if(current==null) LinearProgressIndicator()
                        else if(current.isNotEmpty()) {
                            Text("Банковские кредиты на "+last,style=MaterialTheme.typography.titleMedium)
                            Text("Учтены платежи с начала договора по выбранный день. Остаток основного долга не включает проценты и комиссии.")
                            key("bank-loans",cutoff) {
                                ReportPage(current) {row->BankLoanSummary(row) {bankLoan=row}}
                            }
                            HorizontalDivider()
                        }
                    }
                    if(client.isBlank() && a.book.contracts.any {it.type==CREDIT}) {
                        val cutoff=range.endInclusive
                        val statements by cardRows.read(cutoff) {
                            withContext(Dispatchers.Default) {a.book.cardOverview(cutoff)}
                        }
                        val overview=statements
                        if(overview==null) LinearProgressIndicator()
                        else if(overview.periods.isNotEmpty()) {
                            val periods=overview.periods
                            Text("Кредитные карты на "+last,style=MaterialTheme.typography.titleMedium)
                            Text("Выписки с начала каждого периода по выбранный день. Остатки обязательного платежа и суммы для льготы не складываются.")
                            key(cutoff) {
                                PendingCardCredits(overview.pending,cutoff) {creditEntry=it}
                                ReportPage(periods) {row->
                                    TextButton({statement=row}) {
                                        Text(row.wallet.name+" · выписка "+dateLabel(row.terms.end))
                                    }
                                    val currency=row.wallet.currency
                                    fun remainder(target:StatementTarget)=target.remaining?.let {display(it)+" "+currency} ?: "нет данных"
                                    Text("Остаток обязательного платежа · "+remainder(row.mandatory))
                                    Text("До суммы для льготы · "+remainder(row.grace))
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    if(a.book.wallets.any {it.isLoanSettlement}) {
                        // The visible field is DD.MM.YYYY. Ledger boundaries and source
                        // drill-downs must use the parsed date, just like the workbook.
                        val cutoff=range.endInclusive
                        val loans by accountRows.read(cutoff) {
                            withContext(Dispatchers.Default) {a.book.walletPeriods(cutoff..cutoff).filter {it.wallet.isLoanSettlement}}
                        }
                        val cut=loans
                        if(cut==null) LinearProgressIndicator()
                        else {
                            val prior=cut.filter {it.wallet.isTradeOpening}
                            if(prior.isNotEmpty()) {
                                Text("Долги до переноса на "+last,style=MaterialTheme.typography.titleMedium)
                                metric("Мне должны · с фильтром покупателя",prior.tradeDues(true,client))
                                metric("Я должен · все поставщики",prior.tradeDues(false))
                                Text("Документы до переноса показаны отдельно от сделок, закупок и займов.")
                            }
                            val pm=cut.loanAccounts()
                            if(pm.isNotEmpty()) {
                                Text("Займы из FinancePM на "+last,style=MaterialTheme.typography.titleMedium)
                                metric("Мне должны",pm.loanDues(true))
                                metric("Я должен",pm.loanDues(false))
                                Text("Закрыто или без остатка · "+pm.count {it.end.quantity==0L})
                            }
                        }
                        HorizontalDivider()
                    }
                    Text("Покупатели на "+last,style=MaterialTheme.typography.titleMedium)
                    val closing by customerRows.read(range.endInclusive,client) {
                        withContext(Dispatchers.Default) {a.customerClosing(range.endInclusive,client)}
                    }
                    val snapshot=closing
                    if(snapshot==null) LinearProgressIndicator()
                    else {
                        metric("Осталось по сделкам на дату",snapshot.due)
                        metric("Свободные авансы на дату",snapshot.advances)
                    }
                    Text("Включены сделки с даты оформления, даже до отгрузки. Зачёт учитывает даты сделки и поступления по действующим связям. Авансы показаны отдельно.")
                    HorizontalDivider()
                    if(client.isBlank()) {
                        val suppliers by supplierRows.read(range.endInclusive) {
                            withContext(Dispatchers.Default) {a.supplierClosing(range.endInclusive)}
                        }
                        val invoices=suppliers
                        if(invoices==null) LinearProgressIndicator()
                        else if(invoices.hasSources) {
                            Text("Закупки на "+last,style=MaterialTheme.typography.titleMedium)
                            metric("Долг по закупкам на дату",invoices.due)
                            metric("Предоплаты по закупкам на дату",invoices.advances)
                            Text("Товар и доставка до склада показаны отдельно. Оплата будущих поставок входит в предоплаты. Суммы рассчитаны по действующим накладным.")
                            val inbound=invoices.inbound
                            if(inbound.charges.isNotEmpty()) {
                                Text("Доставка до склада на "+last,style=MaterialTheme.typography.titleMedium)
                                metric("По принятым накладным",inbound.charges)
                                metric("Зачтено за доставку до склада",inbound.applied)
                                metric("К оплате за доставку до склада",inbound.due)
                                if(inbound.pendingWeight.isNotEmpty())
                                    metric("В начислениях без распределения по массе",inbound.pendingWeight)
                                Text("Эти суммы уже входят в закупки. Нажмите на начисления для проверки массы и стоимости. Для общего аванса показана только доля доставки.")
                            }
                            HorizontalDivider()
                        }
                    }
                    val freight by carrierRows.read(range.endInclusive,client) {
                        withContext(Dispatchers.Default) {a.carrierClosing(range.endInclusive,client)}
                    }
                    val outgoing=freight
                    if(outgoing==null) LinearProgressIndicator()
                    else if(outgoing.hasSources) {
                        Text("Отправки клиентам на "+last,style=MaterialTheme.typography.titleMedium)
                        for((title,entries) in outgoing.totals()) metric(title,entries)
                        metric("Затраты ИП после согласованного возмещения",outgoing.ownCharges())
                        Text("Отправка учитывается с даты сделки. Возмещение входит в цену для покупателя и не погашает долг перевозчику. Прямая оплата покупателем исключена.")
                        HorizontalDivider()
                    }
                    Text("Текущие долги вне фильтра дат")
                    Text("Долги и авансы всех контрагентов показаны отдельно. Возмещение от клиента не уменьшает долг перевозчику.")
                    val balances=remember(a) {listOf(
                        "Покупатели" to s.data.deals.filter {a.results.getValue(it.id).due>0}.map {
                            Figure(it.day,s.trade.name(it.customer),a.results.getValue(it.id).due,it.id,origin=ReportOrigin.CURRENT_SALE)},
                        "Авансы покупателей" to a.buyerAdvances,
                        "Поставщикам и перевозчикам по закупкам" to a.supplierDues,
                        "За отправку клиентам" to a.carrierDues,
                        "Авансы поставщикам" to a.supplierAdvances
                    )}
                    GroupChart("Долги",balances,chartOrder(),::selectRows)
                }
            }
        }
    }
}
