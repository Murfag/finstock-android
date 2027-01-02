package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
private fun TaxEditor(dao:TaxDao,state:Taxes,old:TaxBill?,busy:Boolean,
                      save:(TaxBill,List<TaxBasis>,TaxScope?,AdjustmentReview?)->Unit) {
    val now=LocalDate.now()
    val key=remember {old?.id ?: uid()}
    var regime by remember {mutableStateOf(old?.regime ?: regimes.first())}
    var business by remember {mutableStateOf(old?.business ?: true)}
    var name by remember {mutableStateOf(old?.name.orEmpty())}
    var direction by remember {mutableStateOf(old?.direction.orEmpty())}
    var from by remember {mutableStateOf(dateLabel(old?.start ?: now.withDayOfYear(1).toString()))}
    var to by remember {mutableStateOf(dateLabel(old?.end ?: now.toString()))}
    var due by remember {mutableStateOf(old?.due?.let(::dateLabel).orEmpty())}
    var amount by remember {mutableStateOf(old?.amount?.let(::display).orEmpty())}
    var adjustment by remember {mutableStateOf(old?.adjustment?.let(::display).orEmpty())}
    var source by remember {mutableStateOf(old?.source.orEmpty())}
    var reason by remember {mutableStateOf("")}
    var error by remember {mutableStateOf(false)}
    var chosen by remember {mutableStateOf(old?.let {state.sources(it).associateBy {r->r.document}}.orEmpty())}
    var removed by remember {mutableStateOf<Map<String,TaxBasis>>(emptyMap())}
    val saved=if(old!=null) rememberOriginalSelection(dao,state,old) else null
    var show by remember {mutableStateOf(false)}
    val version=(old?.version ?: 0)+1
    Text("Обязательство",style=MaterialTheme.typography.titleLarge)
    val choices=state.currentScopes.filter {it.active && (old==null || old.business==it.business)}
    var selected by remember {mutableStateOf(old?.let {state.scope(it)}?.takeIf {it in choices})}
    if(choices.isNotEmpty()) Choice("Профиль и направление",selected,listOf(null)+choices,
        {it?.caption() ?: "Без привязки"}) {entry->
        selected=entry
        if(entry!=null) {
            regime=entry.regime
            direction=entry.direction
            business=entry.business
            if(old==null) {from=dateLabel(entry.start);to=dateLabel(entry.end)}
        }
    }
    var detach by remember {mutableStateOf(false)}
    val needsDecision=old!=null && state.scope(old)!=null && selected==null
    if(needsDecision) ToggleLabel("Снять прежнюю привязку и сохранить без направления из справочника",detach) {detach=it}
    if(old!=null && state.changedScope(old)) Text("Условия изменены. Выберите действующую версию или явно снимите привязку.")
    if(selected==null) {
        Choice("Вид",regime,regimes,{it}) {regime=it;business=it!=regimes[3]}
        if(regime==regimes.last()) ToggleLabel("Относится к ИП",business) {business=it}
        Text(if(business) "ИП" else "Личное")
        Field(direction,"Направление деятельности") {direction=it}
    }
    Field(name,"Название") {name=it}
    Field(from,"Начало периода") {from=it}
    Field(to,"Конец периода") {to=it}
    Field(due,"Срок платежа · ДД.ММ.ГГГГ") {due=it}
    Field(source,"Источник расчёта или уведомление") {source=it}
    Field(adjustment,"Уточнённая сумма, ₽ · заменяет исходную") {adjustment=it}
    Field(reason,"Причина изменения") {reason=it}
    ToggleLabel("Показать исходные операции · выбрано "+chosen.size,show) {show=it}
    val start=runCatching {parseDate(from)}.getOrDefault("")
    val end=runCatching {parseDate(to)}.getOrDefault("")
    val validPeriod=start.isNotEmpty() && start<=end
    val draft=TaxBill(key,version,business,regime,name,start,end,end,direction,0L)
    val current=remember(state,draft,chosen) {
        if(!validPeriod) null else runCatching {
            state.preview(draft,chosen.values)
        }.getOrNull()
    }
    if(validPeriod) ForeignTaxPanel(state,draft)
    val decision=approvedRules.decide(selected,draft,current?.takeIf {chosen.isNotEmpty()},now)
    val quote=decision.quote
    var automatic by remember(quote,selected,chosen,draft) {mutableStateOf(false)}
    val calculation=quote?.takeIf {automatic}
    if(quote==null) {
        Text("Ручной ввод. Укажите сумму из документа.")
        var reasons by remember {mutableStateOf(false)}
        TextButton({reasons=!reasons}) {Text("Почему автоматический расчёт недоступен")}
        if(reasons) for(block in decision.blocks) Text(block.explanation)
    } else {
        val (rule,trace)=quote
        Text("Расчёт по выбранным операциям · "+rule.version)
        Text(rule.conditions+" · "+rule.exclusions)
        Text(rule.officialSource)
        Text("Сверка "+rule.reviewId+" · с "+dateLabel(rule.reviewedFrom.toString())+" по "+dateLabel(rule.reviewedThrough.toString()))
        for(line in rule.explanation(trace,requireNotNull(current).income)) Text(line)
        ToggleLabel("Условия проверены. Применить расчёт "+rubles(trace.total),automatic) {automatic=it}
    }
    if(calculation==null) Field(amount,"Исходное начисление, ₽") {amount=it}
    if(current!=null) {
        Text("Выбрано доходов "+rubles(current.income)+" · расходов "+rubles(current.expenses))
        Text("Исключено "+rubles(current.excluded)+" · разница выбранных доходов и расходов "+rubles(current.income-current.expenses))
        if(current.unresolved.isNotEmpty()) Text("Нужно проверить строки · "+current.unresolved.size+". Их суммы временно исключены из сводки.")
        if(current.overlaps.isNotEmpty()) Text("В других обязательствах отмечено тех же операций · "+current.overlaps.size+". Сверьте распределение.")
    } else Text(if(validPeriod) "Суммы слишком велики для сводки" else "Уточните даты периода")
    if(!show && current!=null && current.unresolved.isNotEmpty()) {
        TextButton({show=true}) {Text("Проверить исходные операции")}
    }
    val partial=remember(state,key,start,end,chosen) {state.partialEvidence(draft,chosen.values)}
    if(validPeriod) {
        TaxPortionsPanel(draft,partial)
        SharedEvidencePanel(state,draft,chosen.values.toList())
    }
    val all=remember(state,start,end) {if(validPeriod) state.sourceRows(start,end) else emptyList()}
    val remaining=remember(all,business,chosen.keys) {unselectedSources(all,business,chosen.keys)}
    if(show && validPeriod) {
        var query by remember {mutableStateOf("")}
        var markedOnly by remember {mutableStateOf(false)}
        val accounts=remember(state) {state.book.wallets.associateBy {it.id}}
        // Freeze only the filter while typing a decision. A live filter would
        // remove the new row before the user could enter the reason and amount.
        var reviewIds by remember(state,start,end,business) {mutableStateOf<Set<String>?>(null)}
        var partialOnly by remember(state,start,end,business) {mutableStateOf(false)}
        val owner=if(business) "ИП" else "Личное"
        Text("Не выбрано · "+owner+" · "+remaining.documents.size)
        Text("За весь период в рублях · доходы "+remaining.income.calendarMoney()+" · расходы "+remaining.expenses.calendarMoney())
        if(reviewIds==null) {
            if(remaining.documents.isNotEmpty()) TextButton({
                markedOnly=false;query="";partialOnly=false;reviewIds=remaining.documents
            }) {Text("Показать невыбранные операции")}
            if(partial.ids.isNotEmpty()) TextButton({
                markedOnly=false;query="";partialOnly=true;reviewIds=partial.ids
            }) {Text("Показать частично выбранные операции")}
        } else {
            Text(if(partialOnly) "Частично выбранные операции. Исправленные строки останутся здесь до обновления."
                else "Список по назначению операции, независимо от карты. Проверьте основания по документам. Отмеченные строки останутся здесь до обновления.")
            TextButton({reviewIds=if(partialOnly) partial.ids else remaining.documents;query=""}) {
                Text(if(partialOnly) "Обновить список частичных сумм" else "Обновить список невыбранных")
            }
            TextButton({reviewIds=null;query="";partialOnly=false}) {Text("Показать все операции периода")}
        }
        Field(query,"Поиск по названию, категории и заметке") {query=it}
        ToggleLabel("Только выбранные",markedOnly) {markedOnly=it;reviewIds=null;partialOnly=false}
        UnavailableBasisPanel(state,chosen,saved,start,end,removed,
            remove={line->
                removed=removed+(line.document to line)
                chosen=chosen-line.document
            },
            restore={line->
                if(line.document !in chosen) chosen=chosen+(line.document to line)
                removed=removed-line.document
            })
        val visible=remember(all,query,markedOnly,reviewIds,if(markedOnly) chosen.keys else null) {
            all.filter {r->
                val rev=r.revision
                (reviewIds?.contains(rev.document)!=false) && (!markedOnly || rev.document in chosen) &&
                    (query.isBlank() || listOf(rev.label,rev.title,rev.note).any {it.contains(query.trim(),ignoreCase=true)})
            }
        }
        key(start,end,query,markedOnly,reviewIds) {
            ReportPage(visible) {r->
                val id=r.revision.document
                key(id) {
                    val v=chosen[id]
                    val title=listOf(dateLabel(r.revision.day),r.revision.label,r.revision.title,display(r.amount)+" ₽",id.take(6))
                        .filter {it.isNotBlank()}.joinToString(" · ")
                    val purpose=if(r.revision.business) "ИП" else "Личное"
                    Text("Назначение · "+purpose+" · счёт "+accounts.getValue(r.wallet).name)
                    ToggleLabel(title,v!=null) {
                        removed=removed-id
                        chosen=if(it) chosen+(id to TaxBasis(key,version,id,r.revision.version,kotlin.math.abs(r.amount),false,"")) else chosen-id
                    }
                    if(v!=null) {
                        var raw by remember(v.revision) {mutableStateOf(if(v.amount<0) "" else display(v.amount))}
                        if(r.revision.version!=v.revision) {
                            val full=kotlin.math.abs(r.amount)
                            Text("Операция изменена. В прежней версии выбрано "+rubles(v.amount)+". Сверьте сумму и основание.")
                            if(v.reason.isNotBlank()) Text("Прежнее основание · "+v.reason)
                            Text("Выберите сумму. Включение в расчёт и основание нужно указать заново.")
                            if(v.amount in 1 until full) OutlinedButton({
                                chosen=chosen+(id to v.revise(version,r.revision.version,full,true))
                            }) {Text("Оставить прежнюю часть · "+rubles(v.amount))}
                            OutlinedButton({
                                chosen=chosen+(id to v.revise(version,r.revision.version,full,false))
                            }) {Text("Взять всю сумму · "+rubles(full))}
                        } else {
                            ToggleLabel("Включено в расчёт",v.included) {chosen=chosen+(id to v.copy(included=it))}
                            Field(raw,"Учитываемая сумма, ₽") {raw=it;chosen=chosen+(id to v.copy(amount=runCatching {moneyOrZero(it)}.getOrDefault(-1L)))}
                            Field(v.reason,"Основание включения или исключения") {chosen=chosen+(id to v.copy(reason=it))}
                        }
                    }
                }
            }
        }
    }
    val lines=remember(chosen,version) {chosen.values.map {it.copy(version=version)}}
    if(old!=null) {
        if(lines.isNotEmpty() || state.sources(old).isNotEmpty()) EvidencePreview(saved,old,current,lines)
        if(old.adjustment!=null) Text("Прежняя ручная корректировка · "+rubles(old.adjustment)+". Проверьте сумму после изменения источников.")
        if(adjustment.isNotBlank()) TextButton({adjustment=""}) {Text("Снять корректировку и взять исходное начисление")}
        Text(runCatching {
            val initial=calculation?.second?.total ?: moneyOrZero(amount.also {require(it.isNotBlank())})
            old.previewChange(initial,adjustment,state.paid(old.id))
        }.getOrDefault("Проверьте исходное начисление и уточнённую сумму."))
    }
    val pending=chosen.values.count {it.reason.isBlank()}
    if(pending>0) Text("Не указано основание · "+pending)
    val resolved=current!=null && current.unresolved.isEmpty() && pending==0 && (!needsDecision || detach)
    val proposed=runCatching {
        TaxBill(key,version,business,regime,name.ifBlank {regime},parseDate(from),parseDate(to),parseDate(due),
            direction,calculation?.second?.total ?: amount.also {require(it.isNotBlank())}.let(::moneyOrZero),
            adjustment.takeIf {it.isNotBlank()}?.let(::moneyOrZero),reason,source,rule=calculation?.first?.version ?: MANUAL_RULE)
    }.getOrNull()
    if(old!=null && proposed!=null) TaxMonthImpact(old,proposed)
    val review=remember(state,proposed,lines,selected,resolved) {
        if(!resolved || proposed==null) null else state.retainedAdjustment(proposed,lines,selected)
    }
    var keep by remember(review,adjustment,amount,from,to,due,detach) {mutableStateOf(false)}
    if(review!=null) {
        Text("Исходные данные изменились. Прежняя корректировка заменит новую исходную сумму.",
            color=MaterialTheme.colorScheme.error)
        Text("Без корректировки · "+rubles(review.next.amount)+" · "+taxBalanceLabel(review.next.amount-review.paid))
        Text("С корректировкой · "+rubles(review.next.total)+" · "+taxBalanceLabel(review.next.total-review.paid))
        if(reason.isBlank()) Text("Сначала укажите причину изменения.")
        OutlinedButton({keep=!keep},enabled=!busy && reason.isNotBlank()) {
            Text(if(keep) "Отменить выбор корректировки" else "Оставить прежнюю корректировку")
        }
    }
    var confirmed by remember(chosen,selected,detach,regime,direction,business,name,from,to,due,source,amount,adjustment,reason,calculation,keep) {mutableStateOf(false)}
    if(!show && validPeriod && remaining.documents.isNotEmpty()) {
        Text("Вне выбора · "+(if(business) "ИП" else "Личное")+" · "+remaining.documents.size+
            " · доходы "+remaining.income.calendarMoney()+" · расходы "+remaining.expenses.calendarMoney())
        TextButton({show=true}) {Text("Показать операции периода")}
    }
    ToggleLabel("Сумма сверена с документом",confirmed) {confirmed=it}
    Button({
        if(proposed==null) error=true
        else save(proposed.copy(confirmed=confirmed),lines,selected,review)
    },enabled=!busy && resolved && (review==null || keep)) {Text("Записать начисление")}
    if(error) Text("Проверьте даты и суммы")
}

@Composable
private fun TaxPay(dao:TaxDao,state:Taxes,h:TaxBill,busy:Boolean,save:(TaxPaymentReview,Boolean)->Unit) {
    val accounts=remember(state) {state.book.wallets.filter {it.currency=="RUB" && !it.archived && !it.isLoanSettlement}}
    if(accounts.isEmpty()) {Text("Нет активного рублёвого счёта");return}
    var index by remember(state) {mutableStateOf<TaxPaymentIndex?>(null)}
    var failed by remember(state) {mutableStateOf(false)}
    LaunchedEffect(state) {
        try {
            index=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                TaxPaymentIndex(state,dao.linkedExpenses())
            }
        } catch(e:kotlinx.coroutines.CancellationException) {throw e}
        catch(_:Exception) {failed=true}
    }
    val lookup=index
    if(lookup==null) {
        if(failed) Text("Не удалось проверить связи расходов. Откройте раздел налогов снова.")
        else LinearProgressIndicator()
        return
    }
    val cash=remember(lookup,h.business) {lookup.available(h.business)}
    val names=remember(accounts) {accounts.associate {it.id to it.name}}
    fun describe(r:Posted)=dateLabel(r.revision.day)+" · "+names.getValue(r.wallet)+" · "+
        r.revision.title.ifBlank {r.revision.label}+" · "+rubles(-r.amount)+" · № "+r.revision.document.takeLast(8)
    var existing by remember {mutableStateOf<Posted?>(null)}
    var wallet by remember {mutableStateOf(accounts.first())}
    var day by remember {mutableStateOf(todayLabel())}
    var parts by remember {mutableStateOf(mapOf(h.id to state.due(h).takeIf {it>0}?.let(::display).orEmpty()))}
    Choice("Платёж",existing,listOf(null)+cash,{it?.let {r->describe(r)} ?: "Новый"}) {existing=it}
    if(existing!=null) {
        Text("Будет привязан выбранный расход. Повторного списания не будет.")
        TextButton({existing=null}) {Text("Вернуться к новому платежу")}
    }
    if(existing==null) {
        Choice("Счёт",wallet,accounts,{it.name}) {wallet=it}
        Field(day,"Дата платежа") {day=it}
    }
    for(x in state.latest.filter {it.business==h.business}) {
        Field(parts[x.id].orEmpty(),x.name+" · к "+dateLabel(x.due)) {parts=parts+(x.id to it)}
        val input=parts[x.id].orEmpty()
        val left=state.due(x)
        val amount=if(input.isBlank()) 0L else runCatching {minor(input)}.getOrNull()
        if(amount!=null && amount>=0L) {
            val after=runCatching {Math.subtractExact(left,amount)}.getOrNull()
            if(after!=null) Text("После платежа · "+taxBalanceLabel(after))
        }
    }
    val split=runCatching {
        val values=parts.filterValues {it.isNotBlank()}.mapValues {minor(it.value)}
        require(values.isNotEmpty() && values.values.all {it>0L})
        values to values.values.fold(0L,Math::addExact)
    }.getOrNull()
    if(split!=null) Text("Распределено · "+rubles(split.second))
    val difference=existing?.let { -it.amount-(split?.second ?: 0L) }
    if(difference!=null && difference!=0L)
        Text((if(difference>0L) "Осталось распределить " else "Превышение суммы расхода ")+rubles(kotlin.math.abs(difference)))
    val review=remember(lookup,split,existing,day,wallet) {
        if(split==null || (difference!=null && difference!=0L)) null else runCatching {
            val tx=existing
            val input=SettlementInput("Налог",tx?.revision?.day ?: parseDate(day),split.second,
                tx?.wallet ?: wallet.id,tx?.revision?.document)
            lookup.review(input,split.first)
        }.getOrNull()
    }
    var separate by remember(review,parts,existing,day,wallet) {mutableStateOf(false)}
    if(review?.needsConfirmation==true) {
        Text("В журнале есть расходы с той же датой, суммой и счётом · "+review.matches.size,
            color=MaterialTheme.colorScheme.error)
        Text("Если это тот же платёж, выберите расход. Для отдельного списания подтвердите его ниже.")
        key(review) {
            ReportPage(review.matches) {match->
                Text(describe(match.row))
                when(match.use) {
                    ExpenseUse.FREE -> OutlinedButton({existing=match.row}) {Text("Привязать этот расход")}
                    ExpenseUse.TAX -> Text("Уже распределён по налогам")
                    ExpenseUse.LINKED -> Text("Уже связан с другим документом")
                    ExpenseUse.OTHER_OWNER -> Text("Другое назначение расхода · "+if(match.row.revision.business) "ИП" else "Личное")
                }
            }
        }
        ToggleLabel("Подтверждаю отдельное списание",separate) {separate=it}
    }
    if(split!=null && review==null && (difference==null || difference==0L))
        Text("Проверьте дату, доступность счёта и сумму.",color=MaterialTheme.colorScheme.error)
    Button({save(requireNotNull(review),separate)},
        enabled=!busy && review!=null && (!review.needsConfirmation || separate)) {Text("Подтвердить оплату")}
}

@Composable
fun TaxScreen(db:PilotDb,close:()->Unit) {
    val scope=journalScope()
    var data by remember {mutableStateOf<Taxes?>(null)}
    var selected by remember {mutableStateOf("")}
    var allocating by remember {mutableStateOf("")}
    var comparing by remember {mutableStateOf<TaxBill?>(null)}
    var page by remember {mutableStateOf("list")}
    var editing by remember {mutableStateOf<TaxScope?>(null)}
    var owner by remember {mutableStateOf("Все")}
    var month by remember {mutableStateOf("")}
    var error by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    val book=remember {TaxBook(db)}
    DisposableEffect(Unit) {
        val job=scope.launch {try {data=db.taxes()} catch(_:Exception){error="Не удалось загрузить обязательства"}}
        onDispose {job.cancel()}
    }
    fun write(id:String,action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {action();data=db.taxes();selected=id;page=if(id.isEmpty()) "list" else "detail";error=""}
            catch(_:TaxPaymentChanged){error="Расход или распределение изменились. Откройте налоги заново и сверьте платежи."}
            catch(_:AdjustmentChanged){error="Операции или данные начисления изменились. Откройте налоги заново и сверьте операции периода и суммы."}
            catch(_:Exception){error="Проверьте период, источник, причины и сумму. Платёж не должен быть уже связан."}
            finally {busy=false}
        }
    }
    fun back() {
        if(busy) return
        error=""
        if(page=="compare") {comparing=null;page="detail";return}
        if(page=="list") close() else if(page=="detail" || selected=="") {page="list";selected=""} else page="detail"
    }
    BackHandler {back()}
    key(page,data) {
        Sheet {
            TextButton({back()}) {Text("Назад")}
            if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            val s=data ?: return@Sheet
            val h=s.latest.find {it.id==selected}
            when(page) {
                "allocate"->AllocationEditor(s,allocating,busy) {review->
                    write(selected) {db.reallocateTaxPayment(review)}
                }
                "compare"->TaxComparisonView(db,s,requireNotNull(comparing))
                "edit"->TaxEditor(db.taxDao(),s,h,busy) {row,basis,x,accepted->
                    write(row.id) {book.recordReviewed(row,basis,x,accepted,s.revisionReview(row,basis))}
                }
                "scope"->ScopeEditor(s,editing) {x->write("") {book.saveScope(x)}}
                "pay"->TaxPay(db.taxDao(),s,requireNotNull(h),busy) {review,separate->
                    write(h.id) {book.payReviewed(review,separate)}
                }
                "detail"->if(h!=null) {
                    Text(h.name,style=MaterialTheme.typography.titleLarge)
                    Text(h.regime+" · "+h.direction)
                    Text(dateLabel(h.start)+" — "+dateLabel(h.end)+" · срок "+dateLabel(h.due))
                    Text("Начислено "+display(h.total)+" ₽ · оплачено "+display(s.paid(h.id))+" ₽")
                    Text(taxBalanceLabel(s.due(h)))
                    if(s.changedScope(h)) Text("Направление изменилось. Проверьте привязку в новой версии начисления.")
                    if(s.stale(h)) Text("Проверьте исходные данные и сумму перед подтверждением.")
                    val totals=s.summary(h)
                    Text("Выбранные операции · ₽",style=MaterialTheme.typography.titleMedium)
                    Text("Включено доходов "+display(totals.income)+" · расходов "+display(totals.expenses))
                    Text("Исключено по основаниям "+display(totals.excluded))
                    if(totals.unresolved.isNotEmpty()) Text("Итоги неполные. Изменены или отменены операции · "+totals.unresolved.size)
                    if(totals.overlaps.isNotEmpty()) Text("Включены и в другие обязательства · "+totals.overlaps.size+". Сверьте распределение.")
                    val omitted=remember(s,h) {
                        unselectedSources(s.sourceRows(h.start,h.end),h.business,s.sources(h).map {it.document}.toSet())
                    }
                    if(omitted.documents.isNotEmpty()) {
                        Text("Вне выбора · "+(if(h.business) "ИП" else "Личное")+" · "+omitted.documents.size+
                            " · доходы "+omitted.income.calendarMoney()+" · расходы "+omitted.expenses.calendarMoney())
                        Text("Чтобы проверить остальные рублёвые операции за период, откройте уточнение и покажите исходные операции. Эти суммы не меняют начисление.")
                    }
                    ForeignTaxPanel(s,h)
                    val partial=remember(s,h) {s.partialEvidence(h,s.sources(h))}
                    TaxPortionsPanel(h,partial)
                    SharedEvidencePanel(s,h,s.sources(h))
                    if(h.rule==MANUAL_RULE) Text("Сводка показывает введённые суммы. Начисление задаётся вручную по документу.")
                    else approvedRules.byId(h.rule)?.let {rule->
                        Text("Сохранённый расчёт "+h.rule+" · "+rubles(h.amount))
                        Text(rule.officialSource)
                        Text("Расчёт от "+dateLabel(h.changed)+" · версия с "+dateLabel(rule.reviewedFrom.toString())+
                            " по "+dateLabel(rule.reviewedThrough.toString()))
                        if(!rule.validOn(LocalDate.now())) Text("Сегодня эта версия не действует. Сверьте начисление перед изменением.")
                    }
                    Button({page="pay"}) {Text("Оплатить или привязать расход")}
                    OutlinedButton({page="edit"}) {Text("Уточнить начисление")}
                    val paid=s.payments.filter {it.bill==h.id}.sortedByDescending {s.cash.getValue(it.document).revision.day}
                    if(paid.isNotEmpty()) Text("Платежи по обязательству",style=MaterialTheme.typography.titleMedium)
                    for(p in paid) {
                        val tx=s.cash.getValue(p.document)
                        val account=s.book.wallets.single {it.id==tx.wallet}
                        Text(dateLabel(tx.revision.day)+" · "+account.name+" · "+rubles(p.amount))
                        if(-tx.amount!=p.amount) Text("Из общего платежа "+rubles(-tx.amount))
                        Text("№ "+p.document.takeLast(8)+" · "+tx.revision.title.ifBlank {tx.revision.label})
                        OutlinedButton({allocating=p.document;page="allocate"}) {Text("Изменить распределение")}
                    }
                    val changes=remember(s,h) {s.allocationChanges.filter {it.bill==h.id}
                        .sortedWith(compareByDescending<TaxAllocationChange> {it.changed}.thenByDescending {it.version})}
                    if(changes.isNotEmpty()) {
                        Text("История распределения",style=MaterialTheme.typography.titleMedium)
                        ReportPage(changes) {row->
                            Text(dateLabel(row.changed)+" · платёж № "+row.document.takeLast(8)+" · правка "+row.version)
                            Text("Начисление версии "+row.billVersion+" · "+rubles(row.priorAmount)+" → "+rubles(row.nextAmount))
                            Text(row.reason)
                        }
                    }
                    for(x in s.history.filter {it.id==h.id}) {
                        HorizontalDivider()
                        Text("Версия "+x.version+" · "+dateLabel(x.changed)+" · "+x.rule)
                        s.scope(x)?.let {Text(it.caption()+" · "+it.source)}
                        Text(x.source+" · "+display(x.amount)+" ₽ · итог "+display(x.total)+" ₽ · "+x.reason)
                        OutlinedButton({comparing=x;page="compare"}) {
                            Text(if(x.version==1) "Исходные операции версии 1"
                                else "Сравнить версии "+(x.version-1)+" и "+x.version)
                        }
                        if(s.sources(x).isNotEmpty()) ReportPage(s.sources(x)) {r->
                            val original=s.cash[r.document]
                            val label=if(original==null || original.revision.version!=r.revision) "Версия изменена или отменена"
                                else dateLabel(original.revision.day)+" · "+original.revision.label
                            Text(label+" · версия "+r.revision)
                            Text((if(r.included) "Включено " else "Исключено ")+display(r.amount)+" ₽ · "+r.reason+" · "+r.document.take(6))
                            if(h.version==x.version && r.document in totals.overlaps) Text("Есть и в другом обязательстве")
                        }
                    }
                }
                else-> {
                    Text("Налоги и взносы",style=MaterialTheme.typography.headlineSmall)
                    Button({page="edit"}) {Text("Добавить обязательство")}
                    Choice("Профиль",owner,listOf("Все","ИП","Личное"),{it}) {owner=it}
                    fun matches(b:Boolean)=owner=="Все" || b==(owner=="ИП")
                    OutlinedButton({editing=null;page="scope"}) {Text("Добавить направление и режим")}
                    for(x in s.currentScopes.filter {matches(it.business)}) {
                        TextButton({editing=x;page="scope"}) {Text(x.caption()+if(x.active) "" else " · архив")}
                    }
                    Text("Календарь по введённым срокам",style=MaterialTheme.typography.titleMedium)
                    val today=LocalDate.now().toString()
                    val months=s.latest.map {it.due.take(7)}.distinct()
                    val chosen=month.takeIf {it in months}.orEmpty()
                    Choice("Месяц срока",chosen,listOf("")+months,{it.ifEmpty {"Все месяцы"}}) {month=it}
                    val business=when(owner) {"ИП"->true;"Личное"->false;else->null}
                    val calendar=remember(s,owner,chosen,today) {s.calendar(today,business,chosen)}
                    if(calendar.rows.isEmpty()) Text("За выбранный период обязательств нет")
                    else {
                        Text("Осталось оплатить · "+calendar.balance.calendarMoney())
                        if(calendar.overdue.signum()>0) Text("Из них просрочено · "+calendar.overdue.calendarMoney())
                        if(calendar.overpaid.signum()>0) Text("Переплаты отдельно · "+calendar.overpaid.calendarMoney())
                        calendar.next?.let {Text("Ближайший срок · "+dateLabel(it))}
                        if(calendar.unverified>0) Text("Требуют сверки · "+calendar.unverified)
                    }
                    val ids=remember(calendar) {calendar.rows.map {it.id}.toSet()}
                    for((period,bills) in s.deadlines(today)) {
                        val visible=bills.filter {it.id in ids}
                        if(visible.isEmpty()) continue
                        HorizontalDivider()
                        Text(period,style=MaterialTheme.typography.titleMedium)
                        for(x in visible) {
                            val due=s.due(x)
                            TextButton({selected=x.id;page="detail"}) {
                                Text(dateLabel(x.due)+" · "+(if(x.business) "ИП" else "Личное")+" · "+x.name+" · "+
                                    taxBalanceLabel(due))
                            }
                            if(s.stale(x) || !x.confirmed) Text("Требуется сверка")
                        }
                    }
                }
            }
            if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        }
    }
}
