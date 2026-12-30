package io.finstock.pilot

import android.accounts.Account
import android.accounts.AccountManager
import android.app.job.*
import android.content.*
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.*
import java.io.File
import java.net.URL
import java.security.KeyStore
import java.time.*
import java.util.Base64
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

const val SEND_SCOPE="oauth2:https://www.googleapis.com/auth/gmail.send"
private const val WEEKLY=1301
private const val DISPATCH=1302
private const val ALIAS="FinStock.schedule.v1"
private const val RECIPIENT="recipient"
private const val ACCOUNT="sender"
private const val SECRET="secret"
private const val ENABLED="enabled"
private const val STATUS="status"
private val mutex=kotlinx.coroutines.sync.Mutex()
private fun key(create:Boolean):SecretKey {
    val store=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
    (store.getKey(ALIAS,null) as? SecretKey)?.let {return it}
    require(create)
    val builder=KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {init(builder.build())}.generateKey()
}
private fun wrap(code:String):String {
    val aes=Cipher.getInstance("AES/GCM/NoPadding")
    aes.init(Cipher.ENCRYPT_MODE,key(true))
    return Base64.getEncoder().encodeToString(aes.iv+aes.doFinal(code.toByteArray()))
}
private fun unwrap(secret:String):String {
    val data=Base64.getDecoder().decode(secret)
    val aes=Cipher.getInstance("AES/GCM/NoPadding")
    aes.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,data,0,12))
    return aes.doFinal(data,12,data.size-12).decodeToString()
}

fun weekOf(date:LocalDate)=date.minusDays(date.dayOfWeek.value-1L).toString()
fun validMail(to:String)=to.length in 5..200 && Regex("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+[.][a-zA-Z]{2,}").matches(to)
fun emailPayload(to:String,week:String,bytes:ByteArray):ByteArray {
    require(validMail(to) && LocalDate.parse(week).toString()==week && bytes.size in 1..MAX_FILE)
    val encoded=Base64.getMimeEncoder().encodeToString(bytes)
    val mime=listOf("To: $to","Subject: FinStock $week","MIME-Version: 1.0",
        "Content-Type: application/octet-stream; name=\"FinStock-$week.fsb\"",
        "Content-Disposition: attachment; filename=\"FinStock-$week.fsb\"",
        "Content-Transfer-Encoding: base64","",encoded,"").joinToString("\r\n")
    return ("{\"raw\":\""+Base64.getUrlEncoder().withoutPadding().encodeToString(mime.toByteArray())+"\"}").toByteArray()
}

internal fun mailOutcome(status:Int,id:String?,config:String):String=when {
    status in 200..299 && !id.isNullOrBlank() -> "sent:"+id
    status==429 -> "queue:"+config
    status==401 || status==403 -> "denied"
    status==413 -> "tooLarge"
    else -> "uncertain"
}

internal fun mailLabel(slot:String?,config:String?):String=when {
    slot=="local" -> "Только на устройстве"
    slot=="uncertain" -> "Отправка не подтверждена. Проверьте ящик, автоматического повтора не будет."
    slot=="denied" -> "Gmail отклонил доступ. Копия осталась на устройстве."
    slot=="tooLarge" -> "Размер превышает лимит Gmail. Выгрузите файл вручную."
    slot!=null && slot.startsWith("sent:") && slot.substringAfter(':').isNotBlank() -> "Принято сервером Gmail, доставка не проверена"
    slot!=null && slot.startsWith("queue:") -> if(!config.isNullOrBlank() && slot=="queue:"+config)
        "В очереди на отправку" else "Прежняя очередь отключена. Файл не будет отправлен."
    else -> "Нет подтверждения. Сохраните файл отдельно."
}

// Keep access tokens inside one short-lived connection. The queue only
// persists the file, the schedule generation and its delivery outcome.
internal interface MailSession {
    suspend fun post(body:ByteArray,beforeWrite:()->Unit):Pair<Int,String?>
    fun invalidate()
}

private fun gmail(app:PilotApplication,sender:String):MailSession? {
    val auth=AccountManager.get(app)
    val token=try {
        auth.getAuthToken(Account(sender,"com.google"),SEND_SCOPE,null,false,null,null)
            .result.getString(AccountManager.KEY_AUTHTOKEN)
    } catch(e:java.io.IOException) {throw e}
      catch(_:android.accounts.AccountsException) {null}
      catch(_:SecurityException) {null}
    if(token.isNullOrBlank()) return null
    return object:MailSession {
        override fun invalidate() {auth.invalidateAuthToken("com.google",token)}
        override suspend fun post(body:ByteArray,beforeWrite:()->Unit):Pair<Int,String?> {
            val http=URL("https://gmail.googleapis.com/gmail/v1/users/me/messages/send").openConnection() as HttpsURLConnection
            try {
                http.connectTimeout=15000
                http.readTimeout=45000
                http.instanceFollowRedirects=false
                http.requestMethod="POST"
                http.setRequestProperty("Authorization","Bearer "+token)
                http.setRequestProperty("Content-Type","application/json")
                http.doOutput=true
                http.setFixedLengthStreamingMode(body.size)
                http.connect()
                currentCoroutineContext().ensureActive()
                beforeWrite()
                http.outputStream.use {it.write(body)}
                val status=http.responseCode
                val id=if(status in 200..299) try {
                    JSONObject(http.inputStream.use {it.bounded(65536)}.decodeToString()).opt("id") as? String
                } catch(_:org.json.JSONException) {null}
                  catch(_:ImportIssue) {null}
                else null
                return status to id
            } finally {http.disconnect()}
        }
    }
}

class MailPlan(val app:PilotApplication) {
    private val prefs=app.getSharedPreferences("schedule",Context.MODE_PRIVATE)
    private val jobs=app.getSystemService(JobScheduler::class.java)
    private val dir=File(app.filesDir,"weekly")
    val active get()=prefs.getBoolean(ENABLED,false)
    val recipient get()=prefs.getString(RECIPIENT,"").orEmpty()
    val currentWeekExists get()=prefs.contains(name(weekOf(LocalDate.now())))
    val sender get()=prefs.getString(ACCOUNT,"").orEmpty()
    val summary get()=listOf(prefs.getString(STATUS,"Расписание выключено"),prefs.getString("created",""),prefs.getString("accepted","")).filterNot {it.isNullOrEmpty()}.joinToString("\n")
    fun observe(listener:SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }
    fun forget(listener:SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
    fun label(file:File)=mailLabel(prefs.getString(name(file.nameWithoutExtension),null),prefs.getString("config",null))
    private fun saveStatus(value:String) {prefs.edit().putString(STATUS,value).commit()}
    private fun name(week:String)="copy_"+week
    private fun requestSend() {
        val job=JobInfo.Builder(DISPATCH,ComponentName(app,BackupJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setBackoffCriteria(15*60*1000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        check(jobs.schedule(job)==JobScheduler.RESULT_SUCCESS)
    }
    fun enable(code:String,address:String,account:String) {
        require(code.length==43 && (address.isEmpty() || (validMail(address) && validMail(account))))
        val config=uid()
        check(prefs.edit().putString(SECRET,wrap(code)).putString(RECIPIENT,address).putString(ACCOUNT,account)
            .putString("config",config).putBoolean(ENABLED,true).putString(STATUS,if(currentWeekExists) "Копия этой недели уже создана. Новое расписание действует со следующей недели." else "Включено").commit())
        val job=JobInfo.Builder(WEEKLY,ComponentName(app,BackupJob::class.java))
            .setPeriodic(24*60*60*1000L).setPersisted(true).build()
        if(jobs.schedule(job)!=JobScheduler.RESULT_SUCCESS) {disable();error("Расписание недоступно")}
    }
    fun disable() {
        jobs.cancel(WEEKLY)
        jobs.cancel(DISPATCH)
        prefs.edit().remove(SECRET).remove(ACCOUNT).remove(RECIPIENT).remove("config")
            .putBoolean(ENABLED,false).putString(STATUS,"Расписание выключено").commit()
    }
    fun files()=dir.listFiles().orEmpty().filter {it.extension=="fsb"}.sortedByDescending {it.name}
    suspend fun create() {
        mutex.lock()
        try {
            if(!active) return
            val config=prefs.getString("config",null) ?: return
            val week=weekOf(LocalDate.now())
            val slot=name(week)
            if(!prefs.contains(slot)) {
                val code=unwrap(requireNotNull(prefs.getString(SECRET,null)))
                val snap=app.db.exportAll()
                val bytes=FullBackup.seal(snap,code)
                dir.mkdirs()
                val file=AtomicFile(File(dir,"$week.fsb"))
                val stream=file.startWrite()
                try {stream.write(bytes);file.finishWrite(stream)} catch(e:Exception) {file.failWrite(stream);throw e}
                check(FullBackup.open(file.readFully(),code)==snap)
                if(config!=prefs.getString("config",null)) return
                check(prefs.edit().putString(slot,if(recipient.isBlank()) "local" else "queue:"+config)
                    .putString("created","Копия "+LocalDateTime.now().withNano(0)+" · "+bytes.size+" байт").commit())
                saveStatus(if(recipient.isBlank()) "Хранится на устройстве" else "Ожидает сеть")
            }
            if(recipient.isNotBlank() && files().any {prefs.getString(name(it.nameWithoutExtension),"")=="queue:"+config}) requestSend()
        } finally {mutex.unlock()}
    }
    suspend fun deliver():Boolean=deliverUsing {gmail(app,it)}

    internal suspend fun deliverUsing(connect:(String)->MailSession?):Boolean {
        mutex.lock()
        try {
            val config=prefs.getString("config",null) ?: return false
            fun current()=active && config==prefs.getString("config",null)
            val address=recipient
            val account=sender
            if(!current() || address.isBlank()) return false
            val pending=files().filter {prefs.getString(name(it.nameWithoutExtension),"")=="queue:"+config}
            if(pending.isEmpty()) return false
            val session=try {connect(account)} catch(_:java.io.IOException) {
                if(!current()) return false
                saveStatus("Нет соединения. Ожидается повтор.")
                return true
            }
            if(!current()) return false
            if(session==null) {saveStatus("Нет доступа Gmail. Проверьте подключение аккаунта.");return false}
            for(file in pending) {
                val week=file.nameWithoutExtension
                val slot=name(week)
                if(!current()) return false
                require(file.length() in 1L..MAX_FILE.toLong())
                val bytes=file.readBytes()
                FullBackup.open(bytes,unwrap(requireNotNull(prefs.getString(SECRET,null))))
                val body=emailPayload(address,week,bytes)
                if(!current()) return false
                val job=currentCoroutineContext()
                try {
                    val (status,id)=session.post(body) {
                        job.ensureActive()
                        if(!current()) throw ScheduleChanged()
                        check(prefs.edit().putString(slot,"uncertain").putString(STATUS,"Результат не подтверждён. Перед повтором проверьте почту.").commit())
                        job.ensureActive()
                        if(!current()) throw ScheduleChanged()
                    }
                    val result=mailOutcome(status,id,config)
                    val edit=prefs.edit().putString(slot,result)
                    if(current()) {
                        if(result.startsWith("sent:")) edit.putString("accepted","Gmail принял "+LocalDateTime.now().withNano(0))
                        edit.putString(STATUS,if(status==429) "Ограничение Gmail, повтор позднее" else mailLabel(result,config))
                    }
                    check(edit.commit())
                    if(status==401) runCatching {session.invalidate()}
                    if(!current() || !result.startsWith("sent:")) return current() && result=="queue:"+config
                } catch(_:ScheduleChanged) {return false}
                  catch(_:java.io.IOException) {
                    if(!current() || prefs.getString(slot,"")=="uncertain") return false
                    saveStatus("Нет соединения. Ожидается повтор.")
                    return true
                }
            }
            return false
        } finally {mutex.unlock()}
    }
    private class ScheduleChanged:Exception()

}
class BackupJob:JobService() {
    private val pending=mutableMapOf<Int,Job>()
    override fun onStartJob(params:JobParameters):Boolean {
        val plan=MailPlan(application as PilotApplication)
        pending[params.jobId]=CoroutineScope(Dispatchers.IO).launch {
            val again=try {if(params.jobId==WEEKLY) {plan.create();false} else plan.deliver()}
                catch(e:CancellationException){throw e}
                catch(_:Exception){getSharedPreferences("schedule",MODE_PRIVATE).edit().putString(STATUS,"Ошибка копии. Проверьте место и доступ.").apply();false}
            withContext(Dispatchers.Main) {pending.remove(params.jobId);jobFinished(params,again)}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean {pending.remove(params.jobId)?.cancel();return true}
}
