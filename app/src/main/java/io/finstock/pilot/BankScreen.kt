package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.launch

private fun String.optionalDay()=if(isBlank()) "" else parseDate(this)
private fun String.dateOrEmpty()=if(isBlank()) "" else dateLabel(this)
private fun String.optionalMoney()=if(isBlank()) null else if(matches(Regex("0([,.]0{1,2})?"))) 0L else minor(this)

@Composable
private fun ContractEditor(account:Wallet,others:List<Wallet>,previous:Contract?,statements:List<Contract>,
                           book:Ledger,busy:Boolean,save:(Contract,StatementRevision?)->Unit) {
    val now=LocalDate.now()
    var type by remember { mutableStateOf(previous?.type ?: account.type.takeIf { it in listOf(SAVINGS,CREDIT,LOAN) } ?: DEPOSIT) }
    var other by remember { mutableStateOf(others.find { it.id==previous?.other } ?: others.first()) }
    var start by remember { mutableStateOf(dateLabel(previous?.start ?: maxOf(account.since,now.toString()))) }
    var end by remember { mutableStateOf(dateLabel(previous?.end ?: now.plusMonths(1).toString())) }
    val oldDeposit=previous?.takeIf {it.type==DEPOSIT || it.type==SAVINGS}
    var terms by remember {mutableStateOf(if(oldDeposit==null) previous?.terms.orEmpty() else rateLines(oldDeposit.terms))}
    var payoutDates by remember {mutableStateOf(oldDeposit?.payoutEnds()?.joinToString("\n") {dateLabel(it.toString())}.orEmpty())}
    var capitalise by remember { mutableStateOf(previous?.capitalise ?: false) }
    val payoutOptions=listOf("В конце месяца","В конце срока","По датам договора")
    var payout by remember {mutableStateOf(when {
        payoutDates.isNotEmpty()->payoutOptions[2]
        previous?.monthly==false->payoutOptions[1]
        else->payoutOptions[0]
    })}
    val monthly=payout==payoutOptions[0]
    var minimum by remember { mutableStateOf(previous?.minimum ?: false) }
    var daily by remember { mutableStateOf(previous?.daily ?: false) }
    var calendar by remember { mutableIntStateOf(previous?.calendar ?: 0) }
    var credit by remember { mutableStateOf(previous?.limit?.let(::display).orEmpty()) }
    var mandatory by remember { mutableStateOf(previous?.minimumDue?.let(::display).orEmpty()) }
    var grace by remember { mutableStateOf(previous?.graceAmount?.let(::display).orEmpty()) }
    var due by remember { mutableStateOf(previous?.due.orEmpty().dateOrEmpty()) }
    var graceDate by remember { mutableStateOf(previous?.graceDate.orEmpty().dateOrEmpty()) }
    var note by remember { mutableStateOf(previous?.comment.orEmpty()) }
    var invalid by remember { mutableStateOf(false) }
    val investment=type==DEPOSIT || type==SAVINGS
    val custom=investment && payout==payoutOptions[2]
    val dates=remember(custom,payoutDates,start,end) {
        if(!custom) emptyList() else runCatching {enteredPayouts(payoutDates,parseDate(start),parseDate(end))}.getOrNull()
    }
    val statementEnd=if(type==CREDIT) runCatching {parseDate(end)}.getOrNull() else null
    val duplicate=statementEnd!=null && statementEnd!=previous?.end && statements.any {it.end==statementEnd}
    Text(account.name+" · "+account.currency,style=MaterialTheme.typography.titleLarge)
    if(previous==null) Choice("Продукт",type,listOf(DEPOSIT,SAVINGS,CREDIT,LOAN),{it}) {type=it;terms=""}
    else Text(type+" · новая версия условий")
    Choice(if(investment) "Связанный счёт" else "Откуда погашать",other,others,{it.name}) {other=it}
    Field(start,if(type==CREDIT) "Начало расчётного периода" else "Начало договора") { start=it }
    Field(end,if(type==CREDIT) "Конец расчётного периода" else "Окончание договора") { end=it }
    if(investment) {
        Text("Прогноз использует остаток этого кошелька и движения по датам. Для пополнения и снятия оформите перевод.")
        Text("По одной ставке в строке. Укажите начало, конец и процент за год. Обе границы входят в период.")
        OutlinedTextField(terms,{ terms=it.take(32000) },Modifier.fillMaxWidth(),minLines=2,
            label={Text("Ставки")},placeholder={Text("01.01.2026 31.01.2026 10,5")})
        Choice("Дней в году",calendar,listOf(0,365,366,360),{if(it==0) "По календарю" else it.toString()}) {calendar=it}
        Choice("Основа",minimum,listOf(false,true),{if(it) "Минимум за период" else "На каждый день"}) {minimum=it}
        Choice("Выплаты",payout,payoutOptions,{it}) {payout=it}
        if(custom) {
            Text("Укажите последние дни промежуточных периодов по одному в строке. День окончания договора добавится сам.")
            OutlinedTextField(payoutDates,{payoutDates=it},Modifier.fillMaxWidth(),minLines=2,
                label={Text("Даты выплат по договору")},placeholder={Text("15.01.2026\n15.02.2026")})
            when {
                dates==null->Text("Введите даты по порядку, без повторов, от начала договора до дня перед окончанием.",color=MaterialTheme.colorScheme.error)
                terms.isBlank()->Text("Укажите ставки для расчёта по датам.",color=MaterialTheme.colorScheme.error)
                else->Text("Периодов с учётом окончания договора · "+(dates.size+1))
            }
        }
        Choice("Округлять",daily,listOf(false,true),{if(it) "Ежедневно" else "При выплате"}) {daily=it}
        Row { Checkbox(capitalise,{capitalise=it});Text("Капитализация со следующего дня",Modifier.padding(top=10.dp)) }
        Text("Проценты зачисляются на "+if(capitalise) account.name else other.name)
    } else if(type==CREDIT) {
        Text("Введите сведения по выписке. Срок и сумма для льготы берутся из договора.")
        when {
            duplicate -> Text("Выписка с такой датой уже есть. Откройте её для исправления.",color=MaterialTheme.colorScheme.error)
            statementEnd==null -> Unit
            previous?.end==statementEnd -> Text("Сохранится новая версия этой выписки. Для нового периода измените даты.")
            else -> Text("Будет добавлена отдельная выписка. Проверьте суммы и оба срока.")
        }
        Field(credit,"Кредитный лимит") {credit=it}
        Field(mandatory,"Обязательный платёж") {mandatory=it}
        Field(due,"Внести до · ДД.ММ.ГГГГ") {due=it}
        Field(grace,"Для сохранения льготы") {grace=it}
        Field(graceDate,"Льгота до · ДД.ММ.ГГГГ") {graceDate=it}
    } else {
        Text("Для выдачи кредита оформите перевод с долгового счёта на карту. Для уже взятого кредита укажите отрицательный начальный остаток.")
        Text("По одному платежу в строке. Дата, основной долг и проценты.")
        OutlinedTextField(terms,{terms=it.take(32000)},Modifier.fillMaxWidth(),minLines=3,
            label={Text("График")},placeholder={Text("20.02.2026 1500 50")})
    }
    Field(note,"Примечание") {note=it}
    if(invalid) Text("Проверьте даты и суммы.",color=MaterialTheme.colorScheme.error)
    val row=runCatching {
        val last=book.contracts.filter {it.wallet==account.id}.maxOfOrNull {it.version} ?: 0
        val details=if(investment) payoutTerms(terms,requireNotNull(dates)) else terms.trim()
        Contract(account.id,last+1,type,other.id,parseDate(start),parseDate(end),details,calendar,
            capitalise,minimum,monthly,daily,credit.optionalMoney(),mandatory.optionalMoney(),
            grace.optionalMoney(),graceDate.optionalDay(),due.optionalDay(),note)
    }.getOrNull()
    val blocked=remember(book,row) {row?.payoutConflict(book)}
    if(blocked!=null) Text(blocked,color=MaterialTheme.colorScheme.error)
    val correcting=type==CREDIT && previous!=null && previous.end==statementEnd
    val review=remember(book,row,correcting) {
        if(correcting && row!=null) book.statementRevision(row) else null
    }
    var agreed by remember(review) {mutableStateOf(false)}
    if(review!=null) {
        Text("Исправление выписки до "+dateLabel(review.before.end),style=MaterialTheme.typography.titleMedium)
        Text("Связанных платежей · "+review.progress.rows.size+" · "+display(review.progress.paid())+" "+account.currency)
        if(review.before.other!=review.after.other) Text("Новый счёт используется для будущих платежей. Прежние переводы остаются на своих счетах.")
        val early=review.tooEarly
        when {
            early!=null -> Text("Платёж "+dateLabel(early)+" раньше нового начала периода. Проверьте даты и привязку.",
                color=MaterialTheme.colorScheme.error)
            else -> {
                for(label in review.comparison(account.currency)) Text(label)
                Text("Каждый срок учитывает зачисления по этот день включительно. Комиссии не входят в сумму.")
                if(review.progress.rows.isNotEmpty()) {
                    ToggleLabel("Сверил оба срока и связанные платежи",agreed) {agreed=it}
                }
            }
        }
    }
    val needsReview=review!=null && review.progress.rows.isNotEmpty()
    Button({
        invalid=row==null
        if(row!=null) save(row,review)
    },enabled=!busy && blocked==null && !duplicate && review?.tooEarly==null && (!needsReview || agreed)) { Text("Сохранить условия") }
}

private data class PayForm(val period:String,val amount:Long,val fee:Long=0,val statement:Contract?=null,val progress:CardProgress?=null,
                           val loan:InstallmentReview?=null)

private class PaymentFields(payment:PayForm) {
    val day=mutableStateOf(dateLabel(LocalDate.now().toString()))
    val amount=mutableStateOf(if(payment.amount==0L) "" else display(payment.amount))
    val fee=mutableStateOf(display(payment.fee))
    val note=mutableStateOf("")
}

@Composable
fun BankScreen(book:Ledger,dao:Journal,close:()->Unit,transfer:(Draft)->Unit) {
    val wallets=book.wallets.filterNot { it.archived || it.isLoanSettlement }
    val scope=journalScope()
    var wallet by remember { mutableStateOf(wallets.first().id) }
    if(wallets.none { it.id==wallet }) {
        LaunchedEffect(wallets) { wallet=wallets.first().id }
        return
    }
    val account=wallets.first { it.id==wallet }
    val other=wallets.filter { it.currency==account.currency && it.id!=wallet }
    val history=book.contracts.filter { it.wallet==wallet }
    val statements=remember(book.contracts,wallet) {book.cardStatements(wallet)}
    var selectedEnd by remember {mutableStateOf("")}
    var calendar by remember {mutableStateOf(false)}
    var matching by remember(wallet) {mutableStateOf<Contract?>(null)}
    var loanHistory by remember(wallet) {mutableStateOf(false)}
    var matchingLoan by remember(wallet) {mutableStateOf<Pair<Contract,String>?>(null)}
    val statementIndex=statements.indexOfFirst {it.end==selectedEnd}.coerceAtLeast(0)
    val contract=statements.getOrNull(statementIndex) ?: history.firstOrNull()
    val balance=book.balances.getValue(wallet)
    var edit by remember(wallet) { mutableStateOf(false) }
    var versions by remember(wallet) { mutableStateOf(false) }
    var pay by remember(wallet) { mutableStateOf<PayForm?>(null) }
    var error by remember(wallet) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun run(action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try { action(); edit=false; pay=null;matching=null;matchingLoan=null;error="" }
            catch (_:CardCreditsChanged) {error="Похожие переводы изменились. Проверьте их перед записью платежа."}
            catch (_:StaleStatement) {error="Выписка или платежи изменились. Откройте условия заново и сверьте сроки."}
            catch (_:Exception) {error="Проверьте условия и даты, сумму или повтор платежа. Для расхождения укажите пояснение."}
            finally {busy=false}
        }
    }
    fun back() {
        if(busy) return
        error=""
        when { loanHistory->loanHistory=false; matchingLoan!=null->matchingLoan=null; matching!=null->matching=null; calendar->calendar=false; pay!=null -> pay=null; edit->edit=false; versions->versions=false;else->close() }
    }
    BackHandler {back()}
    Sheet {
        TextButton({back()}) {Text("Назад")}
        Text("Банковские продукты",style=MaterialTheme.typography.headlineSmall)
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        val payment=pay
        // Checking the journal should preserve typed values, never confirmation.
        val fields=remember(payment) {payment?.let(::PaymentFields)}
        val matchTerms=matching
        val loanChoice=matchingLoan
        if(loanHistory) {
            if(contract==null || contract.type!=LOAN || contract.terms.isBlank())
                Text("График изменился. Вернитесь к договору.")
            else key(contract) {LoanCutoffScreen(contract,book,account)}
        } else if(loanChoice!=null) {
            if(contract!=loanChoice.first) Text("Договор изменился. Вернитесь к графику и выберите строку заново.")
            else key(book,loanChoice) {
                MatchLoanScreen(book,dao,account,loanChoice.first,loanChoice.second,busy) {choice,reason->
                    run {dao.matchLoanTransfer(choice,reason)}
                }
            }
        } else if(matchTerms!=null) {
            if(contract!=matchTerms) Text("Выписка изменилась. Вернитесь и выберите её заново.")
            else key(book,matchTerms) {
                MatchCardScreen(book,dao,account,matchTerms,busy) {choice,reason->
                    run {dao.matchCardTransfer(choice,reason)}
                }
            }
        } else if(calendar) {
            StatementCalendar(book) {row->
                wallet=row.wallet
                selectedEnd=row.end
                calendar=false
            }
        } else if(payment!=null && contract!=null) {
            if(payment.statement!=null && payment.statement!=contract) {
                Text("Условия выписки изменились. Вернитесь и проверьте платёж заново.")
                return@Sheet
            }
            val loan=payment.loan
            if(loan!=null && loan!=remember(contract,book,loan.plan.date) {
                    contract.loanSchedule(book).singleOrNull {it.plan.date==loan.plan.date}
                }) {
                Text("Платежи изменились. Вернитесь к графику и проверьте остаток.",color=MaterialTheme.colorScheme.error)
                return@Sheet
            }
            val progress=payment.progress
            if(progress!=null && progress!=remember(contract,book) {contract.cardProgress(book)}) {
                Text("Зачисления изменились. Вернитесь в выписку и проверьте суммы заново.",color=MaterialTheme.colorScheme.error)
                return@Sheet
            }
            val editFields=requireNotNull(fields)
            var day by editFields.day
            var amount by editFields.amount
            var fee by editFields.fee
            var note by editFields.note
            Text(account.name+" · "+dateLabel(payment.period.substringBefore("/")))
            if(contract.type==CREDIT && contract.minimumDue==null) Text("Обязательная сумма не указана")
            else if(loan!=null) {
                Text("Остаток основного долга по графику · "+display(loan.principalLeft)+" "+account.currency)
                Text("Суммы предложены по графику. Укажите фактические проценты и комиссию именно этого платежа.")
            } else Text("По плану "+display(payment.amount)+" "+account.currency)
            if(contract.type==CREDIT) {
                Text("Списание со счёта · "+book.wallets.first {it.id==contract.other}.name)
                Text("Запишите только новый платёж по этой выписке. Проверьте сумму зачисления без комиссии по данным банка.")
            }
            Field(day,"Дата по выписке") {day=it}
            val posting=runCatching {parseDate(day)}.getOrNull()
            if(posting!=null && (progress==null || posting<contract.start)) for(hint in contract.timing(payment.period,posting))
                Text(hint,color=if(posting<contract.start) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            Field(amount,if(contract.type==LOAN) "Основной долг" else "Фактическая сумма") {amount=it}
            if(contract.type==LOAN || contract.type==CREDIT) Field(fee,"Проценты и комиссия") {fee=it}
            Field(note,"Пояснение при расхождении") {note=it}
            if(progress!=null) {
                val source=book.wallets.first {it.id==contract.other}
                val earliest=maxOf(contract.start,source.since,account.since)
                val preview=remember(progress,contract,posting,amount,fee,source,account.since) {
                    if(posting==null || posting<earliest || source.archived) null else runCatching {
                        CardPayment(contract,progress,posting,minor(amount),fee.optionalMoney() ?: 0L)
                    }.getOrNull()
                }
                val similar=remember(book,contract,preview?.day,preview?.amount) {
                    if(preview==null) emptyList() else book.similarCardCredits(contract,preview.day,preview.amount)
                }
                var separate by remember(similar,preview,day,amount,fee,note) {mutableStateOf(false)}
                SimilarTransfers(similar,account,false,busy,separate,{separate=!separate}) {matching=contract;error=""}
                if(preview!=null) {
                    Text("Спишется с учётом комиссии · "+display(preview.debit)+" "+account.currency)
                    Text("Зачислено по выписке · "+display(progress.paid())+" → "+display(preview.paidAfter)+" "+account.currency)
                    CardDeadlines(preview.changes,preview.day,account.currency)
                    if(preview.needsReason && note.isBlank()) Text("При отличии от плана укажите пояснение.")
                    if(note.length>256) Text("Сократите пояснение до 256 знаков.")
                } else if(posting==null) Text("Проверьте дату зачисления.")
                else if(source.archived) Text("Счёт списания в архиве. Выберите действующий счёт в условиях выписки.")
                else if(posting>=contract.start && posting<earliest) Text("Счета доступны с "+dateLabel(earliest))
                else if(posting>=earliest) Text("Укажите сумму зачисления и проверьте комиссию.")
                Button({
                    val selected=requireNotNull(preview)
                    val reason=note
                    run {dao.settle(contract.wallet,contract.version,progress.next,selected.day,
                        selected.amount,selected.fee,reason,progress,similar)}
                },enabled=!busy && preview?.accepts(note)==true && (similar.isEmpty() || separate)) {Text("Подтвердить по выписке")}
            } else if(loan!=null) {
                val principal=runCatching {minor(amount)}.getOrNull()
                val charge=runCatching {fee.optionalMoney() ?: 0L}.getOrNull()
                val from=book.wallets.first {it.id==contract.other}
                val earliest=maxOf(contract.start,account.since,from.since)
                Text("Списание со счёта · "+from.name)
                if(posting!=null && posting<earliest) Text("Счета доступны с "+dateLabel(earliest))
                if(principal==null || charge==null || principal<=0L || charge<0L || charge>Long.MAX_VALUE-principal)
                    Text("Проверьте сумму платежа и проценты.",color=MaterialTheme.colorScheme.error)
                else if(principal>loan.principalLeft)
                    Text("Сумма больше остатка по строке графика.",color=MaterialTheme.colorScheme.error)
                else {
                    Text("Спишется со счёта · "+display(principal+charge)+" "+account.currency)
                    Text("Останется основного долга по строке · "+display(loan.principalLeft-principal)+" "+account.currency)
                    if(loan.explain(principal,charge)) Text("Укажите пояснение для оплаты частями или отличия от графика.")
                }
                val similar=remember(book,contract,posting,principal) {
                    if(posting==null || principal==null) emptyList()
                    else book.similarCardCredits(contract,posting,principal)
                }
                var separate by remember(similar,day,amount,fee,note) {mutableStateOf(false)}
                SimilarTransfers(similar,account,true,busy,separate,{separate=!separate}) {
                    matchingLoan=contract to loan.plan.date
                    error=""
                }
                Button({
                    val value=requireNotNull(principal)
                    val date=requireNotNull(posting)
                    val cost=requireNotNull(charge)
                    val reason=note
                    run {dao.settle(contract.wallet,contract.version,loan.key(value),date,value,cost,reason,reviewedCredits=similar,reviewedLoan=loan)}
                },enabled=!busy && !from.archived && posting!=null && posting>=earliest &&
                    principal!=null && charge!=null && loan.accepts(principal,charge,note) &&
                    (similar.isEmpty() || separate)) {Text("Подтвердить по выписке")}
            } else {
                Button({run {dao.settle(wallet,contract.version,payment.period,parseDate(day),minor(amount),fee.optionalMoney() ?: 0L,note)}},
                    enabled=!busy && posting!=null && posting>=contract.start) {Text("Подтвердить по выписке")}
            }
        } else if(edit && other.isNotEmpty()) {
            ContractEditor(account,other,contract,statements,book,busy) {row,review-> run {
                if(review==null) dao.saveContract(row) else dao.reviseStatement(review)
                selectedEnd=row.end
            } }
        } else if(versions) {
            history.forEach { row->
                Text("Версия "+row.version+" · "+row.type,style=MaterialTheme.typography.titleMedium)
                Text(dateLabel(row.start)+" – "+dateLabel(row.end))
                if(row.terms.isNotBlank()) Text(row.terms)
                if(row.type==CREDIT) {
                    Text("Лимит "+(row.limit?.let(::display) ?: "не указан")+" · платёж "+(row.minimumDue?.let(::display) ?: "не указан"))
                    Text("Срок платежа · "+row.due.dateOrEmpty().ifBlank {"не указан"})
                    Text("Для льготы · "+(row.graceAmount?.let(::display) ?: "нет суммы")+" · "+row.graceDate.dateOrEmpty().ifBlank {"нет срока"})
                }
                if(row.comment.isNotBlank()) Text(row.comment)
                HorizontalDivider()
            }
        } else {
            Choice("Счёт",account,wallets,{it.name}) {
                if(wallet!=it.id) selectedEnd=""
                wallet=it.id
            }
            if(book.contracts.any {c->c.type==CREDIT && wallets.any {it.id==c.wallet}}) {
                OutlinedButton({calendar=true},enabled=!busy) {Text("Сроки по всем картам")}
            }
            Text(display(balance)+" "+account.currency,style=MaterialTheme.typography.titleLarge)
            if(other.isEmpty()) Text("Добавьте второй кошелёк в той же валюте для зачислений или погашения.")
            else Button({edit=true}) {Text(when {
                contract==null -> "Добавить договор"
                contract.type==CREDIT -> "Изменить условия или добавить выписку"
                else -> "Изменить условия"
            })}
            if(contract!=null) {
                val c=contract
                if(statements.size>1) {
                    Text("Выписка "+(statementIndex+1)+" из "+statements.size+" · сначала новые")
                    Column {
                        if(statementIndex<statements.lastIndex) TextButton({selectedEnd=statements[statementIndex+1].end}) {
                            Text("Предыдущая выписка")
                        }
                        if(statementIndex>0) TextButton({selectedEnd=statements[statementIndex-1].end}) {
                            Text("Следующая выписка")
                        }
                    }
                }
                Text(c.type+" · "+dateLabel(c.start)+" – "+dateLabel(c.end))
                TextButton({versions=true}) {Text("История условий")}
                val connected=other.find { it.id==c.other }
                if(connected!=null) {
                    fun move(out:Boolean,amount:String="") {
                        transfer(Draft(kind=2,wallet=if(out) wallet else c.other,target=if(out) c.other else wallet,
                            amount=amount,business=account.business))
                    }
                    Row {
                        TextButton({move(false)}) { Text("Пополнить") }
                        TextButton({move(true)}) { Text(if(c.type==LOAN) "Выдать кредит" else "Снять") }
                    }
                }
                when(c.type) {
                    DEPOSIT,SAVINGS -> {
                        val blocked=remember(book,c) {c.payoutConflict(book)}
                        val periods=remember(book,c) { runCatching { c.projection(book) }.getOrNull() }
                        if(blocked!=null) Text(blocked,color=MaterialTheme.colorScheme.error)
                        else if(periods==null) Text("Нужны данные договора. Проверьте интервалы ставок и остатки.")
                        else {
                            Text("План процентов за срок · "+display(periods.sumOf { it.expected }))
                            Text("Подтверждено · "+display(periods.sumOf { it.actual ?: 0L }))
                            Text("Прогноз не меняет баланс.")
                            if(connected!=null) RateChange(c,book,account.currency,busy) {quote->
                                run {dao.applyRate(quote)}
                            }
                            var detailDay by remember(c,book) {mutableStateOf("")}
                            for(p in periods) {
                                HorizontalDivider()
                                Text(dateLabel(p.date)+" · план "+display(p.expected))
                                TextButton({detailDay=if(detailDay==p.date) "" else p.date}) {
                                    Text(if(detailDay==p.date) "Скрыть расчёт по дням" else "По дням · "+dateLabel(p.date))
                                }
                                if(detailDay==p.date) key(c,book,p) {InterestDetails(c,book,p,account.currency)}
                                if(p.actual!=null) {
                                    Text("Факт "+display(p.actual)+" · "+dateLabel(p.paidDay!!))
                                    for(hint in c.timing(p.date,requireNotNull(p.paidDay))) Text(hint)
                                    if(p.recalculated!=p.expected) {
                                        Text("По текущим условиям и движениям · "+display(p.recalculated)+" "+account.currency)
                                        Text("План при сверке отличался. Проверьте выписку. Фактическое зачисление сохранено.")
                                    }
                                    book.payment(wallet,p.date)?.revision?.note?.takeIf { it.isNotBlank() }?.let { Text(it) }
                                } else TextButton({pay=PayForm(p.date,p.expected)}) {Text("Сверить")}
                            }
                        }
                        if(connected!=null && blocked==null) DepositPanel(c,book,account,connected,busy) {row,value->
                            run {dao.terminateDeposit(row,value)}
                        }
                        if(connected!=null && balance>0) TextButton({
                            transfer(Draft(kind=2,wallet=wallet,target=c.other,amount=display(balance),title="Возврат вклада",business=account.business))
                        }) {Text("Перевести весь остаток")}
                        if(connected!=null && blocked==null && balance>0 && LocalDate.now().toString()>=c.end) {
                            var confirm by remember(c) { mutableStateOf<DepositClosure?>(null) }
                            OutlinedButton({
                                val quote=runCatching {c.closure(book,LocalDate.now().toString())}.getOrNull()
                                if(quote==null) error="Проверьте условия вклада и связанные счета."
                                else {error="";confirm=quote}
                            },enabled=!busy) {Text("Закрыть вклад")}
                            confirm?.let {quote->
                                DepositCloseDialog(quote,{confirm=null}) {
                                    confirm=null
                                    run {dao.closeDeposit(c.wallet,c.version,quote.day,quote)}
                                }
                            }
                        }
                    }
                    CREDIT -> {
                        val used=(-balance).coerceAtLeast(0)
                        Text("Долг по карте за все периоды · "+display(used)+" "+account.currency)
                        c.limit?.let { Text("Лимит "+display(it)+" · доступно "+display((it-used).coerceAtLeast(0))) }
                        if(c.limit==null || c.minimumDue==null || c.due.isEmpty() || c.graceAmount==null || c.graceDate.isEmpty())
                            Text("Нужны данные договора")
                        c.minimumDue?.let {Text("Обязательный платёж "+display(it)+" · "+c.due.dateOrEmpty())}
                        c.graceAmount?.let {Text("Для сохранения льготы "+display(it)+" · "+c.graceDate.dateOrEmpty())}
                        val progress=remember(c,book) {c.cardProgress(book)}
                        if(connected!=null) Text("Откуда погашать · "+connected.name)
                        else Text("Для погашения выберите действующий счёт в условиях выписки.")
                        Text("Зачислено по выписке · "+display(progress.paid())+" "+account.currency)
                        Text("Вся выписка, включая платежи с будущей датой. Для среза на день откройте «Сроки по всем картам».")
                        progress.left(c.minimumDue,c.due)?.let {
                            Text("Разница до обязательной суммы на дату платежа · "+display(it))
                        }
                        progress.left(c.graceAmount,c.graceDate)?.let {
                            Text("Разница до суммы для льготы на её дату · "+display(it))
                        }
                        Text("Каждый срок сравнивается отдельно с платежами по выписке по эту дату включительно. Не складывайте разницы. Условия льготы сверьте с банком.")
                        for(post in progress.rows) {
                            val source=book.wallets.first {it.id==post.wallet}
                            Text(dateLabel(post.revision.day)+" · "+source.name+" · "+display(requireNotNull(post.received))+
                                if(post.fee==0L) "" else " · комиссия и проценты "+display(post.fee))
                            for(hint in c.timing(c.end,post.revision.day)) Text(hint)
                        }
                        OutlinedButton({matching=c;error=""},enabled=!busy) {
                            Text("Переводы из журнала")
                        }
                        val pending=c.minimumDue?.let {(it-progress.paid()).coerceAtLeast(0L)} ?: 0L
                        Button({pay=PayForm(progress.next,pending,statement=c,progress=progress)},enabled=connected!=null && !busy) {
                            Text(if(progress.rows.isEmpty()) "Внести платёж" else "Ещё один платёж по выписке")
                        }
                    }
                    LOAN -> {
                        Text("К погашению по счёту "+display((-balance).coerceAtLeast(0)))
                        val asOf=LocalDate.now().toString()
                        if(remember(book,wallet,asOf) {book.live.any { (it.target==wallet || it.wallet==wallet) && it.revision.day>asOf }})
                            Text("В остатке счёта есть будущие операции. Для сверки по дням откройте график на дату.")
                        if(c.terms.isBlank()) Text("Нужны данные договора")
                        else {
                            Text("Привяжите уже внесённый перевод к сроку или запишите новый платёж. Сравните с банком. Проценты и комиссии не погашают основной долг.")
                            OutlinedButton({loanHistory=true;error=""},enabled=!busy) {Text("Долг по графику на дату")}
                            val schedule=remember(c,book) {c.loanSchedule(book)}
                            val today=LocalDate.now().toString()
                            ReportPage(schedule) {row->
                                val p=row.plan
                                HorizontalDivider()
                                Text(dateLabel(p.date)+" · долг "+display(p.principal)+" · проценты "+display(p.interest))
                                for(line in row.lines(account.currency,today)) Text(line)
                                for(paid in row.payments) {
                                    Text(dateLabel(paid.revision.day)+" · внесено "+display(requireNotNull(paid.received))+
                                        " · проценты и комиссия "+display(paid.fee))
                                    for(hint in c.timing(p.date,paid.revision.day)) Text(hint)
                                }
                                OutlinedButton({matchingLoan=c to p.date;error=""},enabled=!busy) {
                                    Text("Переводы из журнала · "+dateLabel(p.date))
                                }
                                if(row.principalLeft>0L) TextButton({
                                    pay=PayForm(p.date,row.principalLeft,row.chargeSuggestion,statement=c,loan=row)
                                },enabled=connected!=null && !busy) {
                                    Text(if(row.payments.isEmpty()) "Погасить" else "Доплатить по графику")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SimilarTransfers(similar:List<SimilarCardCredit>,account:Wallet,loan:Boolean,busy:Boolean,
                             separate:Boolean,toggle:()->Unit,open:()->Unit) {
    if(similar.isNotEmpty()) {
        Text("Похожие переводы · "+similar.size,style=MaterialTheme.typography.titleMedium)
        Text("В журнале уже есть перевод между этими счетами в тот же день на ту же сумму. Новый платёж спишет деньги ещё раз.",
            color=MaterialTheme.colorScheme.error)
        ReportPage(similar) {match->
            val row=match.entry
            Text("№ "+row.creation+" · "+dateLabel(row.revision.day)+" · "+display(requireNotNull(row.received))+" "+account.currency)
            Text((if(loan) "Проценты и комиссия · " else "Комиссия · ")+display(row.fee)+" "+account.currency)
            Text(match.link?.let {(if(loan) "Срок по графику · " else "Выписка до ")+dateLabel(it.statementEnd)}
                ?: if(loan) "Без привязки к графику" else "Без привязки к выписке")
        }
        OutlinedButton(open,enabled=!busy) {Text("Проверить переводы из журнала")}
        TextButton(toggle,enabled=!busy) {
            Text(if(separate) "Отменить выбор отдельного платежа" else "Это отдельный платёж")
        }
    }
}
