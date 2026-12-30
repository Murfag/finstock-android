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
fun MailScreen(app:PilotApplication,code:String,stored:Boolean,visible:Boolean,export:(File)->Unit) {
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
    fun snapshot()=plan.files().map {it to plan.label(it)}
    var files by remember {mutableStateOf(snapshot())}
    DisposableEffect(plan,visible) {
        val change=android.content.SharedPreferences.OnSharedPreferenceChangeListener {_,_->
            active=plan.active
            status=plan.summary
            files=snapshot()
        }
        if(visible) {
            plan.observe(change)
            active=plan.active
            files=snapshot()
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
            finally {busy=false;active=plan.active;files=snapshot()}
        }
    }
    if(!visible) return
    confirmation?.let {ticket->
        AlertDialog(
            onDismissRequest={confirmation=null},
            title={Text("Повторить отправку?")},
            text={
                Text("Копия за неделю "+ticket.week+"\nОт "+ticket.account+"\nКому "+ticket.address+
                    "\n\nПроверьте входящие и отправленные письма. Если первый запрос уже принят, повтор создаст второе письмо. Ключ в письмо не входит.")
            },
            confirmButton={
                TextButton({
                    confirmation=null
                    sender=""
                    task {plan.retry(ticket)}
                },enabled=!busy) {Text("Проверил почту, повторить")}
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
            ToggleLabel(if(plan.currentWeekExists) "Разрешаю отправку со следующей недели на указанный адрес" else "Разрешаю отправку копии за эту и следующие недели на указанный адрес",consent) {consent=it}
        }
        Button({
            val to=if(online) email else ""
            val account=if(online) sender else ""
            consent=false
            sender=""
            task {plan.enable(code,to,account);plan.create()}
        },enabled=stored && code.isNotBlank() && !busy && (!online || (consent && validMail(email) && email==repeat && sender.isNotBlank()))) {
            Text(if(plan.currentWeekExists) "Включить со следующей недели" else if(online) "Включить и отправить копию" else "Включить локальные копии")
        }
    }
    Text("Одна копия за календарную неделю. Повторное включение не заменяет файл той же недели.")
    for((f,label) in files) {
        HorizontalDivider()
        TextButton({export(f)},enabled=!busy) {Text("Выгрузить "+f.name+" · "+f.length()+" байт")}
        Text(label)
        val ticket=plan.retryTicket(f)
        if(ticket!=null) {
            if(ticket.state=="denied" && sender!=ticket.account) {
                OutlinedButton({authorize(ticket.account)},enabled=!busy) {Text("Подключить прежний аккаунт Gmail")}
            } else {
                OutlinedButton({confirmation=ticket},enabled=!busy) {Text("Проверить и повторить отправку")}
            }
        }
    }
}
