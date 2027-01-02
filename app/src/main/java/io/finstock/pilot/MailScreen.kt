package io.finstock.pilot

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.io.File

@Composable
fun MailScreen(app:PilotApplication,code:String,stored:Boolean,visible:Boolean,
               selectDigest:((String)->Unit)?=null,export:(File)->Unit) {
    val plan=remember {MailPlan(app)}
    val scope=journalScope()
    val activity=LocalContext.current as Activity
    var active by remember {mutableStateOf(plan.active)}
    var status by remember {mutableStateOf(plan.summary)}
    var sender by remember {mutableStateOf("")}
    var email by remember {mutableStateOf("")}
    var repeat by remember {mutableStateOf("")}
    var consent by remember {mutableStateOf(false)}
    var online by remember {mutableStateOf(false)}
    var busy by remember {mutableStateOf(false)}
    var test by remember(visible,online,email,repeat,sender) {mutableStateOf<MailTarget?>(null)}
    var testResult by remember(visible,online,email,repeat,sender) {mutableStateOf("")}
    var files by remember {mutableStateOf(emptyList<WeeklyRecord>())}
    var historyEpoch by remember {mutableIntStateOf(0)}
    var verifyFiles by remember(visible) {mutableStateOf(false)}
    var loading by remember {mutableStateOf(true)}
    var unavailable by remember {mutableStateOf(false)}
    var rehearsal by remember(visible) {mutableStateOf<Pair<File,String>?>(null)}
    LaunchedEffect(plan,visible,historyEpoch,verifyFiles) {
        if(!visible) return@LaunchedEffect
        loading=true
        unavailable=false
        val verify=verifyFiles
        try {
            files=withContext(Dispatchers.IO) {plan.inventory(verify)}
            rehearsal=rehearsal?.takeIf {result->files.any {it.file==result.first && it.local.usable}}
        } catch(e:CancellationException) {throw e}
          catch(_:Exception) {
              files=emptyList()
              unavailable=true
          } finally {loading=false}
    }
    DisposableEffect(plan,visible) {
        val change=android.content.SharedPreferences.OnSharedPreferenceChangeListener {_,_->
            active=plan.active
            status=plan.summary
            historyEpoch++
        }
        if(visible) {
            plan.observe(change)
            active=plan.active
            historyEpoch++
            status=plan.summary
        }
        onDispose {plan.forget(change)}
    }
    var confirmation by remember(visible) {mutableStateOf<RetryTicket?>(null)}
    fun authorize(name:String) {
        busy=true
        consent=false
        sender=""
        val account=Account(name,"com.google")
        try {
            AccountManager.get(activity).getAuthToken(account,SEND_SCOPE,null,activity,{future->
                busy=false
                val ok=runCatching { !future.result.getString(AccountManager.KEY_AUTHTOKEN).isNullOrBlank() &&
                    future.result.getString(AccountManager.KEY_ACCOUNT_NAME)==name }.getOrDefault(false)
                sender=if(ok) name else ""
                status=if(ok) "Доступ на отправку подтверждён" else "Не удалось подключить Gmail. Доступны локальные копии."
            },null)
        } catch(_:Exception){busy=false;status="Нет доступа к службе аккаунтов"}
    }
    val choose=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {result->
        val name=result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if(result.resultCode==Activity.RESULT_OK && !name.isNullOrBlank()) authorize(name)
    }
    fun task(block:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {withContext(Dispatchers.IO) {block()};status=plan.summary}
            catch(e:CancellationException){throw e}
            catch(e:ImportIssue){status=e.detail}
            catch(e:Exception){status=e.storageMessage("Проверьте доступ, размер копии и свободное место")}
            finally {busy=false;active=plan.active;historyEpoch++}
        }
    }
    if(!visible) return
    test?.let {target->
        if(!active && online && target.matches(sender,email,repeat)) AlertDialog(
            onDismissRequest={test=null},
            title={Text("Отправить одно тестовое письмо?")},
            text={Text("От "+target.account+"\nКому "+target.address+
                "\nТема FinStock test\n\n"+TEST_TEXT+"\n\nРасписание не включится. Автоматических повторов нет.")},
            confirmButton={TextButton({
                if(test!=target || busy || plan.active || !target.matches(sender,email,repeat)) return@TextButton
                test=null
                busy=true
                consent=false
                testResult="Проверяем отправку…"
                scope.launch {
                    try {
                        val result=withContext(Dispatchers.IO) {target.checkMail {app.connectMail(it)}}
                        if(target.matches(sender,email,repeat)) {
                            if(result==CheckMail.DENIED) {sender="";status=result.message}
                            else testResult=result.message
                        }
                    } finally {busy=false}
                }
            },enabled=!busy) {Text("Отправить одно письмо")}},
            dismissButton={TextButton({test=null}) {Text("Отмена")}}
        )
    }
    confirmation?.let {ticket->
        AlertDialog(
            onDismissRequest={confirmation=null},
            title={Text(if(ticket.state=="paused") "Отправить эту копию?" else "Повторить отправку?")},
            text={
                Text("Копия за неделю "+ticket.week+"\nОт "+ticket.account+"\nКому "+ticket.address+
                    (if(ticket.state=="paused") "\n\nДругие приостановленные копии останутся на устройстве. Ключ в письмо не входит."
                    else "\n\nПроверьте входящие и отправленные письма. Если первый запрос уже принят, повтор создаст второе письмо. Ключ в письмо не входит."))
            },
            confirmButton={
                TextButton({
                    confirmation=null
                    sender=""
                    task {plan.retry(ticket)}
                },enabled=!busy) {Text(if(ticket.state=="paused") "Отправить эту неделю" else "Проверил почту, повторить")}
            },
            dismissButton={TextButton({confirmation=null}) {Text("Отмена")}}
        )
    }
    Text("Раз в неделю",style=MaterialTheme.typography.titleLarge)
    Text(status)
    if(active) {
        if(plan.recipient.isNotBlank()) Text("Из "+plan.sender+" в "+plan.recipient)
        Button({task {plan.create()}},enabled=!busy) {Text("Проверить копию этой недели")}
        Text("При отключении ключ расписания удаляется. Сохраните ключ отдельно. Отправленный запрос отозвать нельзя.")
        OutlinedButton({consent=false;online=false;sender="";email="";repeat="";task {plan.disable()}},enabled=!busy) {Text("Выключить расписание")}
    } else {
        Text("Для расписания создайте ключ выше и сохраните отдельно. На устройстве ключ защищается Android Keystore. Локальные копии могут быть утеряны вместе с телефоном.")
        ToggleLabel("Отправлять зашифрованные файлы через Gmail",online) {online=it;consent=false}
        if(online) {
            Field(email,"Адрес получателя") {email=it;consent=false}
            Field(repeat,"Повторите адрес") {repeat=it;consent=false}
            OutlinedButton({
                try {choose.launch(AccountManager.newChooseAccountIntent(null,null,arrayOf("com.google"),null,SEND_SCOPE,null,null))}
                catch(_:Exception){status="Системный выбор аккаунта недоступен"}
            },enabled=!busy) {Text(if(sender.isBlank()) "Подключить Gmail" else sender)}
            val ready=validMail(sender) && validMail(email) && email==repeat
            if(email.isNotBlank() && !validMail(email)) Text("Проверьте адрес получателя")
            else if(repeat.isNotBlank() && email!=repeat) Text("Адреса не совпадают")
            OutlinedButton({test=MailTarget(sender,email)},enabled=ready && !busy) {
                Text("Проверить Gmail без вложений")
            }
            if(testResult.isNotBlank()) Text(testResult)
            ToggleLabel(if(plan.currentWeekExists) "Разрешаю отправку со следующей недели на указанный адрес" else "Разрешаю отправку копии за эту и следующие недели на указанный адрес",consent) {consent=it}
        }
        Button({
            val to=if(online) email else ""
            val account=if(online) sender else ""
            consent=false
            sender=""
            task {plan.enable(code,to,account);plan.create()}
        },enabled=stored && code.isNotBlank() && !busy && (!online || (consent && validMail(email) && email==repeat && validMail(sender)))) {
            Text(if(plan.currentWeekExists) "Включить со следующей недели" else if(online) "Включить и отправить копию" else "Включить локальные копии")
        }
    }
    Text("Одна копия за календарную неделю. Повторное включение не заменяет файл той же недели.")
    var recovery by remember(visible) {mutableStateOf("")}
    HorizontalDivider()
    Text("История недельных копий",style=MaterialTheme.typography.titleMedium)
    Text("Сведения о неделях хранятся на этом устройстве. Проверка файлов не отправляет письма.")
    OutlinedButton({
        rehearsal=null
        verifyFiles=true
        historyEpoch++
    },enabled=!busy && !loading) {Text("Проверить файлы на устройстве")}
    if(loading) {
        Text("Проверка локальных файлов…")
        return
    }
    if(unavailable) {
        Text("Не удалось открыть историю. Проверьте доступ к папке и повторите проверку.")
        return
    }
    if(files.isEmpty()) Text("На этом устройстве ещё нет записей о копиях.")
    if(verifyFiles && files.isNotEmpty()) {
        Text("Всего недель · "+files.size+" · SHA-256 совпала · "+files.count {it.local==LocalCopy.VERIFIED}+
            " · без исходной суммы · "+files.count {it.local==LocalCopy.LEGACY}+
            " · требуют внимания · "+files.count {!it.local.usable})
    }
    if(files.any {it.local.usable}) {
        Text("Пробное восстановление проходит в памяти. Оставьте поле пустым для ключа текущего расписания или проверьте свой сохранённый ключ.")
        OutlinedTextField(recovery,{if(it.length<=60) recovery=it},enabled=!busy,singleLine=true,
            label={Text("Исходный ключ недельной копии")},
            visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())
    }
    for(item in files) {
        val f=item.file
        HorizontalDivider()
        Text("Неделя с "+dateLabel(f.nameWithoutExtension),style=MaterialTheme.typography.titleSmall)
        if(item.previousSchedule) Text("Прежнее расписание")
        Text(item.creationLine())
        Text(item.delivery)
        item.acceptanceLine()?.let {Text(it)}
        Text(item.local.detail)
        item.digest?.let {digest->
            var expanded by remember(f,digest) {mutableStateOf(false)}
            TextButton({expanded=!expanded}) {Text(if(expanded) "Скрыть SHA-256" else "Показать SHA-256 при создании")}
            if(expanded) androidx.compose.foundation.text.selection.SelectionContainer {Text(digest)}
            if(selectDigest!=null) {
                TextButton({selectDigest(digest)},enabled=!busy) {Text("Сверить вложение за эту неделю")}
            }
        }
        if(!item.local.usable) {
            Text("Поищите "+f.name+" в письмах или на другом носителе. Для восстановления нужен исходный ключ.")
            continue
        }
        TextButton({export(f)},enabled=!busy) {Text("Выгрузить "+f.name+" · "+item.size+" байт")}
        OutlinedButton({
            if(!busy) {
                busy=true
                val entered=recovery
                recovery=""
                rehearsal=f to "Восстановление в памяти…"
                scope.launch {
                    try {
                        rehearsal=f to plan.rehearse(f,entered)
                    } catch(e:CancellationException) {throw e}
                      catch(e:ImportIssue) {rehearsal=f to e.detail}
                      catch(_:Exception) {rehearsal=f to "Проверка не завершена. Проверьте доступ к копии и свободное место."}
                    finally {busy=false}
                }
            }
        },enabled=!busy && (recovery.isBlank() || recovery.trim().length==43)) {Text("Проверить восстановление")}
        rehearsal?.takeIf {it.first==f}?.let {result->
            androidx.compose.foundation.text.selection.SelectionContainer {Text(result.second)}
        }
        val ticket=plan.retryTicket(f)
        if(ticket!=null) {
            if(ticket.state in listOf("denied","paused") && sender!=ticket.account) {
                OutlinedButton({authorize(ticket.account)},enabled=!busy) {Text("Подключить прежний аккаунт Gmail")}
            } else {
                OutlinedButton({confirmation=ticket},enabled=!busy) {Text(if(ticket.state=="paused") "Проверить и отправить эту копию" else "Проверить и повторить отправку")}
            }
        }
    }
}
