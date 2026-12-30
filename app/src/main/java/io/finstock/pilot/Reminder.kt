package io.finstock.pilot

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.time.*

private const val NOTICE_ACTION="io.finstock.pilot.DUE"
private const val CHANNEL="debt"
const val OPEN_DEAL="io.finstock.pilot.REVIEW"

fun DueNotice.epoch():Long=LocalDateTime.parse(due).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
fun schedule(context:Context,n:DueNotice) {
    val alarms=context.getSystemService(AlarmManager::class.java)
    val intent=Intent(context,DueReceiver::class.java).setAction(NOTICE_ACTION).setData(Uri.fromParts("finstock",n.deal,null))
    val alarm=PendingIntent.getBroadcast(context,0,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    alarms.cancel(alarm)
    context.getSystemService(NotificationManager::class.java).cancel(n.deal,1)
    if(!n.closed) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,n.epoch(),alarm)
}

// The transaction must commit before Android sees any changes.
internal suspend fun PilotDb.restoreWithNotices(
    trial:TransferPreview, apply:(DueNotice)->Unit
):Int {
    val old=salesDao().notices()
    replace(trial)
    if(trial.same) return 0
    val current=salesDao().notices()
    val now=System.currentTimeMillis()
    var failures=0
    val notices=old.associateBy {it.deal}+current.associateBy {it.deal}
    val future=current.filter { !it.closed && it.epoch()>now }.map {it.deal}.toSet()
    for((id,n) in notices) {
        try {
            apply(if(id in future) n else n.copy(closed=true))
        } catch(e:CancellationException) {throw e}
        catch(_:RuntimeException) {failures++}
    }
    return failures
}

class DueReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val token=goAsync()
        val app=context.applicationContext as PilotApplication
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val notices=app.db.salesDao().notices().filterNot {it.closed}
                if(intent.action!=NOTICE_ACTION) {
                    notices.filter {it.epoch()>System.currentTimeMillis()}.forEach {schedule(app,it)}
                    return@launch
                }
                val n=notices.find {it.deal==intent.data?.schemeSpecificPart} ?: return@launch
                if(n.epoch()>System.currentTimeMillis()) {schedule(app,n);return@launch}
                if(app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return@launch
                val manager=app.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(NotificationChannel(CHANNEL,"Напоминания об оплате",NotificationManager.IMPORTANCE_DEFAULT))
                val open=Intent(app,MainActivity::class.java).setAction(OPEN_DEAL).setData(intent.data)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                val tap=PendingIntent.getActivity(app,0,open,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val notice=Notification.Builder(app,CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentTitle("FinStock").setContentText("Откройте приложение, чтобы проверить напоминание")
                    .setVisibility(Notification.VISIBILITY_SECRET).setAutoCancel(true).setContentIntent(tap).build()
                manager.notify(n.deal,1,notice)
            } finally {token.finish()}
        }
    }
}

@Composable
fun ReminderForm(id:String,old:DueNotice?,save:(DueNotice)->Unit) {
    val context=LocalContext.current
    var granted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {granted=it}
    val initial=old?.let {LocalDateTime.parse(it.due)}
    var day by remember {mutableStateOf(dateLabel((initial?.toLocalDate() ?: LocalDate.now().plusDays(1)).toString()))}
    var hour by remember {mutableStateOf(initial?.toLocalTime()?.toString() ?: "10:00")}
    var note by remember {mutableStateOf(old?.note ?: "Проверить оплату")}
    var error by remember {mutableStateOf(false)}
    Text("Напоминание",style=MaterialTheme.typography.titleLarge)
    Field(day,"Дата · ДД.ММ.ГГГГ") {day=it}
    Field(hour,"Время · ЧЧ:ММ") {hour=it}
    Field(note,"Текст внутри приложения") {note=it}
    if(!granted) OutlinedButton({permission.launch(Manifest.permission.POST_NOTIFICATIONS)}) {Text("Разрешить уведомления")}
    Text(if(granted) "Система может доставить уведомление с задержкой." else "Напоминание останется в списке приложения.")
    Button({
        try {
            val due=LocalDateTime.of(LocalDate.parse(parseDate(day)),LocalTime.parse(hour))
            require(due.isAfter(LocalDateTime.now()))
            save(DueNotice(id,due.toString(),note))
        } catch (_:Exception) {error=true}
    }) {Text("Сохранить напоминание")}
    if(old!=null && !old.closed) TextButton({save(old.copy(closed=true))}) {Text("Закрыть напоминание")}
    if(error) Text("Укажите будущую дату и время")
}
