package io.finstock.pilot

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.*
import java.time.LocalDate

@Composable
internal fun TransferScreen(app:PilotApplication,visible:Boolean,reportRequest:ReportExport?=null,close:()->Unit) {
    val context=LocalContext.current
    val resolver=context.contentResolver
    val scope=journalScope()
    val db=app.db
    val form=remember {MigrationForm()}
    var mailing by remember {mutableStateOf(false)}
    var copy by remember {mutableStateOf<java.io.File?>(null)}
    var operation by remember {mutableStateOf("")}
    var file by remember {mutableStateOf<Uri?>(null)}
    var status by remember {mutableStateOf("")}
    var transferCheck by remember {mutableStateOf<PmTransferReview?>(null)}
    var comparison by remember {mutableStateOf<PmComparison?>(null)}
    var controls by remember {mutableStateOf<List<String>?>(null)}
    var balances by remember {mutableStateOf<RestoreBalances?>(null)}
    var trialMatch by remember {mutableStateOf<String?>(null)}
    var checkFailed by remember {mutableStateOf(false)}
    var counting by remember {mutableStateOf(false)}
    var cancelPreview by remember {mutableStateOf(false)}
    var busy by remember {mutableStateOf(false)}
    var key by remember {mutableStateOf("")}
    var typed by remember {mutableStateOf("")}
    // Keep only the confirmed public checksum over activity recreation.
    // Never persist a document, key or a draft checksum that may contain pasted secrets.
    var verifiedDigest by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf("")}
    var compareDigest by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf(false)}
    var enteredDigest by remember {mutableStateOf("")}
    val expectedDigest=if(verifiedDigest.isNotEmpty()) verifiedDigest else if(compareDigest) enteredDigest else ""
    val canReadBackup=typed.trim().length==43 && (!compareDigest || normalizedDigest(expectedDigest)!=null)
    var saved by remember {mutableStateOf(false)}
    var preview by remember {mutableStateOf<TransferPreview?>(null)}
    var previous by remember {mutableStateOf<SafetyCopy?>(null)}
    var consent by remember {mutableStateOf(false)}
    var replace by remember {mutableStateOf(false)}
    var from by remember {mutableStateOf(dateLabel(LocalDate.now().withDayOfYear(1).toString()))}
    var to by remember {mutableStateOf(todayLabel())}
    var client by remember {mutableStateOf("")}
    var selectedName by remember {mutableStateOf("")}
    var amountsOnly by remember {mutableStateOf(false)}
    var bookConsent by remember {mutableStateOf(false)}
    fun resetConsent() {
        consent=false
        bookConsent=false
    }
    var method by remember {mutableStateOf(methods.first())}
    fun task(block:suspend ()->String) {
        if(busy) return
        busy=true
        controls=null
        balances=null
        comparison=null
        transferCheck=null
        status=""
        scope.launch {
            try {app.writer.flush();status=block()}
            catch(e:CancellationException){throw e}
            catch(_:SafetyCopyUnavailable) {
                previous=null
                replace=false
                status="Копия текущего профиля недоступна или изменилась. Сохраните новую полную копию. Журнал не изменён."
            }
            catch(e:ImportIssue){status=e.detail}
            catch(e:java.io.IOException){status=e.storageMessage("Проверьте доступ к файлу и свободное место")}
            catch(e:Exception){status=e.storageMessage("Ошибка проверки. Проверьте формат, размер, период и ключ.")}
            finally {busy=false}
        }
    }
    suspend fun rehearse():String {
        preview=null
        form.beginTrial()
        replace=false
        val migration=withContext(Dispatchers.IO) {db.migrate(context,form.raw,form.pm,form.options())}
        form.pendingRub=false
        form.retry=false
        form.result=migration
        checkFailed=false
        preview=migration.trial
        return if(migration.trial.same) "Этот файл уже загружен" else "Пробный перенос. Данные не изменены."
    }
    fun chosen(uri:Uri?) {
        file=uri
        if(uri==null) status="Выбор отменён"
    }
    val output=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream"),::chosen)
    val excel=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),::chosen)
    val pdf=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf"),::chosen)
    val input=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(),::chosen)
    // A separate result registration survives activity recreation while the
    // picker is open. Never restore a write mode, PIN, raw document or key.
    val auditInput=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        operation="transfer-check"
        chosen(uri)
    }
    val reportInput=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        operation="check-report"
        chosen(uri)
    }
    val trialInput=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        operation="compare-trial"
        chosen(uri)
    }
    val attachmentInput=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        operation="attachment-check"
        if(uri==null) typed=""
        chosen(uri)
    }
    val restoreInput=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        operation="restore"
        if(uri==null) typed=""
        chosen(uri)
    }
    suspend fun reportSnapshot():Snapshot {
        val request=reportRequest
        val start=from
        val end=to
        val valuation=method
        val selected=client
        val name=selectedName
        val limited=amountsOnly
        return withContext(Dispatchers.Default) {
            if(request!=null) return@withContext request.snapshot(db.analytics())
            if(limited) return@withContext db.salesState().buyerStatement(parseDate(start),parseDate(end),selected,name)
            val model=db.analytics()
            if(selected.isNotEmpty() && model.sales.clients.none {it.id==selected && it.name==name})
                throw ImportIssue("Покупатель изменился или недоступен. Выберите его заново.")
            statementRows(model,parseDate(start),parseDate(end),valuation,selected)
        }
    }
    fun read(uri:Uri)=requireNotNull(resolver.openInputStream(uri)).use {it.bounded()}
    LaunchedEffect(file,visible) {
        val uri=file
        if(!visible || uri==null) return@LaunchedEffect
        file=null
        task {
            when(operation) {
                "attachment-check"->{
                    val entered=typed.trim()
                    typed=""
                    if(entered.length!=43) throw ImportIssue("Введите исходный ключ копии и выберите файл заново.")
                    val result=withContext(Dispatchers.IO) {MailPlan(app).reviewAttachment(read(uri),entered,expectedDigest)}
                    verifiedDigest=result.digest
                    enteredDigest=""
                    compareDigest=false
                    result.message+"\nДля восстановления выберите тот же файл."
                }
                "check-report"->{
                    val source=reportSnapshot()
                    withContext(Dispatchers.IO) {Exchange.checkReport(read(uri),source)}
                }
                "transfer-check"->{
                    transferCheck=withContext(Dispatchers.IO) {
                        reviewFinanceTransfers(read(uri).decodeToString(throwOnInvalidSequence=true))
                    }
                    ""
                }
                "compare-finance"->{
                    comparison=withContext(Dispatchers.IO) {
                        val inputText=read(uri).decodeToString(throwOnInvalidSequence=true)
                        compareFinanceSource(db.sourceDao().rows(),inputText)
                    }
                    ""
                }
                "source"->{
                    form.raw=withContext(Dispatchers.IO) {read(uri).decodeToString(throwOnInvalidSequence=true)}
                    rehearse()
                }
                "weekly"->withContext(Dispatchers.IO) {
                    val (bytes,verification)=MailPlan(app).readForExport(requireNotNull(copy))
                    requireNotNull(resolver.openOutputStream(uri,"wt")).use {it.write(bytes)}
                    check(read(uri).contentEquals(bytes))
                    "Копия сохранена и прочитана обратно · "+bytes.size+" байт. "+verification+"\nSHA-256 файла\n"+backupDigest(bytes)
                }
                "open","restore"->{
                    form.reset()
                    preview=null
                    val restore=operation=="restore"
                    val entered=typed.trim()
                    typed=""
                    if(restore && entered.length!=43) throw ImportIssue("Введите исходный ключ копии и выберите файл заново.")
                    val next=withContext(Dispatchers.IO) {
                        val bytes=read(uri)
                        if(restore) openBackupFile(bytes,entered,expectedDigest).snapshot else Exchange.read(bytes)
                    }
                    val test=db.inspectFile(context,next)
                    preview=test
                    replace=false
                    if(test.same) "Полное совпадение, загрузка не требуется" else "Пробная загрузка прошла. Текущие записи сохранены."
                }
                "compare-trial"->{
                    val stage=form.result
                    if(stage==null || preview!=stage.trial || checkFailed)
                        throw ImportIssue("Сначала откройте пробную ведомость и повторите сверку.")
                    trialMatch=withContext(Dispatchers.IO) {
                        db.compareTrialReport(form,stage,read(uri))
                    }
                    ""
                }
                "trial-report"->{
                    val stage=form.result
                    if(stage==null || preview!=stage.trial || checkFailed)
                        throw ImportIssue("Откройте пробную ведомость заново")
                    val count=withContext(Dispatchers.IO) {
                        if(db.exportAll().sheets!=stage.trial.original.sheets)
                            throw ImportIssue("Журнал изменился. Повторите пробу перед выгрузкой.")
                        val book=form.trialReport()
                        val bytes=Exchange.write(book,true)
                        Exchange.checkReport(bytes,book)
                        requireNotNull(resolver.openOutputStream(uri,"wt")).use {it.write(bytes)}
                        check(read(uri).contentEquals(bytes))
                        book.sheets.size
                    }
                    "Пробная ведомость сохранена и проверена · листов данных "+count+". Журнал не изменён."
                }
                "backup","export","report","pdf"->{
                    val snap=if(operation=="report" || operation=="pdf") reportSnapshot() else db.exportAll()
                    val (outputInfo,receipt)=withContext(Dispatchers.IO) {
                        val bytes=when(operation) {
                            "backup"->FullBackup.seal(snap,key)
                            "pdf"->printReport(snap)
                            else->Exchange.write(snap,operation=="report")
                        }
                        require(bytes.size<=MAX_FILE)
                        // Do not open the destination for truncation before the
                        // generated file has passed the same checks as an import.
                        when(operation) {
                            "backup"->check(FullBackup.open(bytes,key)==snap)
                            "export"->check(Exchange.read(bytes)==snap)
                            "report"->Exchange.checkReport(bytes,snap)
                        }
                        requireNotNull(resolver.openOutputStream(uri,"wt")).use {it.write(bytes)}
                        check(read(uri).contentEquals(bytes))
                        val verified=if(operation=="backup") SafetyCopy(uri,snap,backupDigest(bytes)) else null
                        val info=bytes.size.toString()+" байт"+if(verified!=null) "\nSHA-256 файла\n"+verified.digest else ""
                        info to verified
                    }
                    if(receipt!=null) {
                        previous=receipt
                        replace=false
                    }
                    "Сохранено и прочитано обратно · "+snap.day+" · "+outputInfo
                }
                else->"Выберите файл заново"
            }
        }
    }
    if(mailing) {
        if(visible) BackHandler {mailing=false}
        Sheet {
            if(visible) {
                TextButton({mailing=false}) {Text("Назад")}
                SelectionContainer {Text(status)}
            }
            val choose:((String)->Unit)?=if(busy || preview!=null || form.retry || verifiedDigest.isNotEmpty()) null
                else { digest->
                    typed=""
                    enteredDigest=digest
                    compareDigest=true
                    status="Сумма недели подставлена. Введите исходный ключ и нажмите «Проверить вложение без замены»."
                    mailing=false
                }
            MailScreen(app,key,saved,visible,choose) {f->copy=f;operation="weekly";output.launch(f.name)}
        }
        return
    }
    if(!visible) return
    val pending=preview!=null || form.retry
    val countTrial=form.result?.takeIf { it.counts.isNotEmpty() && !it.trial.same && !form.retry }
    if(counting && countTrial!=null) {
        BackHandler {counting=false}
        NotebookCounting(form,countTrial) {counting=false}
        return
    }
    fun leave() {
        if(busy) return
        when {
            transferCheck!=null->transferCheck=null
            comparison!=null->comparison=null
            balances!=null->balances=null
            controls!=null->controls=null
            pending->cancelPreview=true
            else->close()
        }
    }
    BackHandler {leave()}
    trialMatch?.let {summary->
        AlertDialog(
            onDismissRequest={trialMatch=null},
            title={Text("Сверка файла завершена")},
            text={Text(summary)},
            confirmButton={TextButton({trialMatch=null}) {Text("К пробе")}}
        )
    }
    if(cancelPreview) AlertDialog(
        onDismissRequest={cancelPreview=false},
        title={Text("Закрыть сверку без загрузки?")},
        text={Text("Введённые уточнения и контрольные значения будут удалены. Текущий журнал сохранится.")},
        confirmButton={TextButton({
            cancelPreview=false
            checkFailed=false
            counting=false
            preview=null
            replace=false
            typed=""
            form.reset()
            status="Сверка отменена. Журнал не изменён."
        }) {Text("Закрыть без загрузки")}},
        dismissButton={TextButton({cancelPreview=false}) {Text("Продолжить сверку")}}
    )
    Sheet {
        val transfers=transferCheck
        if(transfers!=null) {
            TextButton({transferCheck=null}) {Text("К обмену файлами")}
            FinanceTransferReview(transfers)
            return@Sheet
        }
        val differences=comparison
        if(differences!=null) {
            TextButton({comparison=null}) {Text("К обмену файлами")}
            FinanceSourceReview(differences)
            return@Sheet
        }
        val summary=balances
        if(summary!=null) {
            RestoreBalancesPanel(summary) {balances=null}
            return@Sheet
        }
        val current=controls
        if(current!=null) {
            TextButton({controls=null}) {Text("К обмену файлами")}
            Text("Ведомость профиля",style=MaterialTheme.typography.headlineSmall)
            Text("Текущие записи за всё время, включая будущие даты. Показаны сохранённые источники, открытые работы и каждый остаток по отдельности.")
            ControlLines(current)
            return@Sheet
        }
        TextButton({leave()},enabled=!busy) {Text(if(pending) "Отменить загрузку" else "Назад")}
        Text(if(reportRequest==null) "Обмен файлами" else if(reportRequest is CashExport) "Отчёт о деньгах"
            else if(reportRequest is ProfitExport) "Прибыль по статьям"
            else if(reportRequest is RevenueExport) "Сверка выручки" else "Отчёт по складу",style=MaterialTheme.typography.headlineSmall)
        if(status.isNotBlank()) SelectionContainer {Text(status)}
        if(busy) {LinearProgressIndicator();return@Sheet}
        if(reportRequest!=null) {
            Text(reportRequest.scope,style=MaterialTheme.typography.titleMedium)
            Text(dateLabel(reportRequest.first)+" — "+dateLabel(reportRequest.last))
            Text("Оценка · "+reportRequest.method)
            Text(reportRequest.sorting)
            Text(reportRequest.contents)
            ToggleLabel("Файлы Excel и PDF будут доступны без пароля",consent) {consent=it}
            Button({operation="report";excel.launch(reportRequest.filePrefix+"-"+reportRequest.last+".xlsx")},enabled=consent) {Text("Отчёт Excel")}
            Button({operation="pdf";pdf.launch(reportRequest.filePrefix+"-"+reportRequest.last+".pdf")},enabled=consent) {Text("Отчёт PDF")}
            HorizontalDivider()
            Text("Для сверки используйте те же даты, фильтры, метод, группировку и сортировку. Просмотр файла не меняет журнал.")
            OutlinedButton({reportInput.launch(arrayOf("*/*"))}) {Text("Сверить отчёт Excel с журналом")}
            return@Sheet
        }
        if(countTrial!=null) Button({counting=true}) {Text("Сверить наличие по строкам")}
        val prepared=form.result
        if(prepared!=null && !prepared.trial.same) {
            if(form.pm) Text("Часовой пояс · "+form.zone.trim())
            ReopenMigrationOptions(form) {
                preview=null
                replace=false
                checkFailed=false
                status=""
            }
        }
        if(prepared!=null && !prepared.trial.same && !form.retry && form.changedPlacements.isEmpty()) {
            OutlinedButton({task {
                checkFailed=true
                replace=false
                form.approved=false
                val result=db.checkMigration(context,prepared,form.raw,form.pm,form.options())
                checkFailed=false
                result.summary()
            }},enabled=!form.pendingRub) {Text("Проверить повтор и возврат")}
            key(prepared) {
                TrialExport(!checkFailed && !form.pendingRub) {
                    operation="trial-report"
                    excel.launch("FinStock-trial-"+prepared.cutoff+".xlsx")
                }
            }
            OutlinedButton({trialInput.launch(arrayOf("*/*"))},
                enabled=!checkFailed && !form.pendingRub && preview==prepared.trial) {
                Text("Сверить Excel с этой пробой")
            }
            if(checkFailed) Text("Проверка не завершена. Повторите её или закройте сверку и откройте файл заново.",
                color=MaterialTheme.colorScheme.error)
        }
        val trial=preview
        if(form.retry && trial==null) {
            if(form.editingOptions) Text("Измените параметры и повторите проверку того же файла.")
            else if(prepared==null) Text("Проверка не завершена. Исправьте параметры и повторите без выбора файла.",color=MaterialTheme.colorScheme.error)
            else Text("Проверка не завершена. Исправьте строки ниже или измените параметры пробы.",color=MaterialTheme.colorScheme.error)
            if(prepared==null) {
                Field(form.day,"Дата среза ДД.ММ.ГГГГ") {form.day=it}
                if(form.pm) {
                    Field(form.zone,"Часовой пояс FinancePM") {form.zone=it}
                    Field(form.codes,"Коды валют по ID") {form.codes=it}
                } else {
                    Field(form.year,"Год записей без года") {form.year=it}
                    Field(form.place,"Склад начальных остатков") {form.place=it}
                }
            }
            RetryPlacements(form) {task {rehearse()}}
            Button({task {rehearse()}}) {Text("Повторить проверку")}
            TextButton({leave()}) {Text("Закрыть без переноса")}
            if(form.result==null) return@Sheet
            Text("Ниже — предыдущая ведомость. Её можно исправить, но нельзя применить.")
        }
        if(form.result!=null || form.archive.isNotEmpty())
            ReviewSources(form,{task {rehearse()}},{form.reset()},db)
        if(form.retry && trial==null) return@Sheet
        if(trial!=null) {
            Text("Дата книги · "+dateLabel(trial.next.day)+" · записей "+trial.next.size())
            Text("Кошельки "+trial.next.table("Wallet").rows.size+" · экземпляры "+trial.next.table("StockItem").rows.size)
            if(prepared==null) OutlinedButton({
                replace=false
                task {
                    balances=db.restoreBalances(context,trial)
                    ""
                }
            }) {Text("Сравнить остатки до замены")}
            key(trial) { ReviewImport(trial) }
            if(!trial.same) {
                val safe=!trial.needsBackup || previous?.saved?.sheets==trial.original.sheets
                if(!safe) Text("Сначала сохраните полную защищённую копию ниже. Повторно проверять выбранный файл не нужно.")
                if(safe && trial.needsBackup) Text("Перед заменой приложение ещё раз проверит сохранённый файл текущего профиля.")
                val scheduled=MailPlan(app).active
                if(scheduled) {
                    Text("Чтобы восстановленные данные не попали в прежнюю рассылку, сохраните старый ключ и выключите расписание. После переноса его можно включить заново.")
                    OutlinedButton({mailing=true;replace=false}) {Text("Перейти к расписанию")}
                }
                ToggleLabel("Заменить текущий профиль целиком. Записи не объединяются",replace) {replace=it}
                Button({
                    task {
                        val plan=MailPlan(app)
                        val issues=db.restoreAfterCheck(trial,previous,::read,{plan.active}) {schedule(app,it)}
                        preview=null;previous=null;client="";selectedName="";amountsOnly=false;resetConsent();form.reset()
                        "Загружено записей · "+trial.next.size()+
                            if(issues==0) "" else ". Проверьте напоминания. Не удалось обновить в Android · "+issues
                    }
                },enabled=!scheduled && replace && safe && (form.result==null || (!checkFailed && form.readyToApply()))) {Text("Подтвердить замену")}
            }
            TextButton({leave()}) {Text("Закрыть сверку")}
        }
        HorizontalDivider()
        Text("Защищённая копия",style=MaterialTheme.typography.titleLarge)
        Text("Сохраните отдельный ключ вне устройства. PIN и доступ к почте не переносятся.")
        OutlinedButton({key=JournalBackup.recoveryCode();saved=false}) {Text("Создать новый ключ")}
        if(key.isNotBlank()) {
            SelectionContainer {Text(key)}
            ToggleLabel("Ключ сохранён отдельно",saved) {saved=it}
            Button({operation="backup";output.launch("FinStock-"+LocalDate.now()+".fsb")},enabled=saved) {Text("Сохранить полную копию")}
        }
        OutlinedButton({mailing=true}) {Text("Еженедельные копии и Gmail")}
        OutlinedTextField(typed,{if(it.length<=60) typed=it},label={Text("Ключ восстановления")},visualTransformation=PasswordVisualTransformation())
        if(verifiedDigest.isNotEmpty()) {
            Text("Проверено вложение · SHA-256")
            SelectionContainer {Text(verifiedDigest)}
            Text("При восстановлении принимается только этот файл. Введите ключ ещё раз.")
            TextButton({
                verifiedDigest=""
                typed=""
                status=""
            },enabled=!pending) {Text("Выбрать другую копию")}
        } else {
            TextButton({
                compareDigest=!compareDigest
                enteredDigest=""
                status=""
            },enabled=!pending) {
                Text(if(compareDigest) "Убрать сравнение SHA-256" else "Сверить SHA-256 со старым телефоном")
            }
            if(compareDigest) {
                Text("Скопируйте контрольную сумму после проверки недельной копии или сохранения файла на старом телефоне.")
                OutlinedTextField(enteredDigest,{enteredDigest=it.take(256)},enabled=!pending,label={Text("SHA-256 исходного файла")})
                if(normalizedDigest(enteredDigest)==null) Text("Нужно 64 символа · цифры и буквы A–F. Пробелы допустимы.")
            }
        }
        Text("Скачайте вложение из письма и введите исходный ключ. Проверка пройдёт во временной базе. Подключать Gmail не требуется.")
        OutlinedButton({attachmentInput.launch(arrayOf("*/*"))},enabled=!pending && canReadBackup) {
            Text("Проверить вложение без замены")
        }
        Text("Для переноса данных откройте копию и сверьте изменения перед заменой.")
        OutlinedButton({restoreInput.launch(arrayOf("*/*"))},enabled=!pending && canReadBackup) {Text("Проверить копию")}
        HorizontalDivider()
        if(trial==null && form.archive.isEmpty()) {
            OutlinedButton({auditInput.launch(arrayOf("*/*"))}) {
                Text("Проверить переводы в файле FinancePM")
            }
            OutlinedButton({operation="compare-finance";input.launch(arrayOf("*/*"))}) {
                Text("Сравнить с исходным FinancePM")
            }
        }
        if(trial==null && form.archive.isEmpty()) ImportOptions(form,{finance->
            form.reset()
            form.pm=finance
            operation="source"
            input.launch(arrayOf("*/*"))
        },{task {form.reset();form.archive=db.sourceDao().rows().filterNot {it.source.startsWith(TRADE_CHANGE_SOURCE)};"Строк в архиве · "+form.archive.size}})
        HorizontalDivider()
        OutlinedButton({task {
            controls=withContext(Dispatchers.IO) {db.controlTotals()}
            ""
        }}) {Text("Ведомость текущего профиля")}
        Text("Excel и PDF",style=MaterialTheme.typography.titleLarge)
        Text("Только полная книга FinStock загружается обратно. Отчёт предназначен для просмотра.")
        ToggleLabel("Полная книга без пароля · все счета, клиенты и личные записи",bookConsent) {bookConsent=it}
        Button({operation="export";excel.launch("FinStock-"+LocalDate.now()+".xlsx")},enabled=bookConsent) {Text("Выгрузить полную книгу")}
        OutlinedButton({operation="open";input.launch(arrayOf("*/*"))},enabled=!pending) {Text("Проверить полную книгу")}
        Field(from,"Отчёт с") {from=it;consent=false}
        Field(to,"По") {to=it;consent=false}
        if(!amountsOnly) Choice("Оценка",method,methods,{it}) {method=it;consent=false}
        val clients by rememberLoad<Map<String,String>>(db,visible,trial) {
            if(visible) db.tradeDao().parties().filter {it.customer}.associate {it.id to it.name} else emptyMap()
        }
        val names=clients.orEmpty()
        val duplicates=remember(names) {names.values.groupingBy {it.trim().lowercase()}.eachCount()}
        if(names.isNotEmpty() || client.isNotEmpty()) Choice("Клиент для отчёта",client,listOf("")+names.keys,
            {id->
                val name=names[id]
                when {
                    id.isEmpty()->"Все"
                    name==null->"Выберите заново"
                    duplicates[name.trim().lowercase()]!=1->name+" · "+id
                    else->name
                }
            }) {
                client=it
                selectedName=names[it].orEmpty()
                amountsOnly=false
                resetConsent()
            }
        if(client.isNotEmpty()) {
            val modes=listOf("Внутренний отчёт","Только расчёты")
            Choice("Содержание",if(amountsOnly) modes.last() else modes.first(),modes,{it}) {
                amountsOnly=it==modes.last()
                resetConsent()
            }
            if(amountsOnly) Text("Для покупателя · даты, суммы сделок и платежей, зачёты, остаток к оплате и свободный аванс. Без имён и внутренних цен. Старые долги показаны отдельно. Номера С, П и Д действуют только в этом файле.")
            else Text("Для владельца · видны себестоимость, прибыль и затраты на доставку. Чтобы передать покупателю только суммы, выберите «Только расчёты».")
        } else Text("Общий отчёт включает личные и предпринимательские операции, остатки и долги. Для отдельного склада выберите «Отчёты» → «Склад» → «Склад в Excel и PDF».")
        val selected=clients!=null && (if(client.isEmpty()) !amountsOnly else names[client]==selectedName)
        if(clients!=null && !selected) Text("Покупатель изменился или недоступен. Выберите его заново.")
        ToggleLabel("Отчёт Excel или PDF будет доступен без пароля",consent) {consent=it}
        val ready=consent && selected
        val prefix=if(amountsOnly) "Settlement-" else "Report-"
        Button({operation="report";excel.launch(prefix+LocalDate.now()+".xlsx")},enabled=ready) {Text("Отчёт Excel")}
        Button({operation="pdf";pdf.launch(prefix+LocalDate.now()+".pdf")},enabled=ready) {Text("Отчёт PDF")}
        if(trial==null && form.archive.isEmpty()) {
            HorizontalDivider()
            Text("Проверка на этом телефоне",style=MaterialTheme.typography.titleLarge)
            Text("Для сверки выберите те же даты, содержание и клиента, что при выгрузке. Для внутреннего отчёта нужна та же оценка. Файл и журнал не изменятся.")
            OutlinedButton({reportInput.launch(arrayOf("*/*"))},enabled=!pending && selected) {
                Text("Сверить отчёт Excel с журналом")
            }
            Text("Проверяются все клиенты за выбранный период. Сначала применяется выбранная оценка, затем две остальные. Копия восстанавливается во временной базе без сохранения файла и отправки. Для выбранной оценки сверяются также промежуточные итоги по неделям. До 84 дней проверяется весь период, дальше берётся выборка из 12 недель. Проверка может занять несколько минут.")
            OutlinedButton({task {
                val first=parseDate(from)
                val last=parseDate(to)
                db.checkProfile(context,first,last,method).summary(first,last,method)
            }}) {Text("Проверить отчёты и восстановление")}
            Text("Сверка периодов сравнивает остатки по всем счетам на одном снимке журнала. До 84 дней проверяются все дни, для более длинного периода выбираются 12 недель. Файл и подключение к интернету не нужны.")
            OutlinedButton({task {
                val first=parseDate(from)
                val last=parseDate(to)
                val book=db.journal().ledger()
                withContext(Dispatchers.Default) {book.checkPeriods(first,last).summary(first,last)}
            }}) {Text("Сверить смену периодов")}
        }
    }
}
