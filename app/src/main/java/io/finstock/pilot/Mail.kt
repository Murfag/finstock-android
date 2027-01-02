package io.finstock.pilot

import android.accounts.Account
import android.accounts.AccountManager
import android.app.job.*
import android.content.*
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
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
fun validMail(to:String):Boolean {
    if(to.length !in 5..200 || !Regex("[a-zA-Z0-9._%+-]{1,64}@[a-zA-Z0-9.-]+[.][a-zA-Z]{2,}").matches(to)) return false
    val local=to.substringBefore('@')
    return !local.startsWith('.') && !local.endsWith('.') && ".." !in to &&
        to.substringAfter('@').split('.').all {it.length in 1..63 && it.first()!='-' && it.last()!='-'}
}

internal fun rawMail(mime:String)=("{\"raw\":\""+Base64.getUrlEncoder().withoutPadding()
    .encodeToString(mime.toByteArray())+"\"}").toByteArray()
fun emailPayload(to:String,week:String,bytes:ByteArray):ByteArray {
    require(validMail(to) && LocalDate.parse(week).toString()==week && bytes.size in 1..MAX_FILE)
    val encoded=Base64.getMimeEncoder().encodeToString(bytes)
    val mime=listOf("To: $to","Subject: FinStock $week","MIME-Version: 1.0",
        "Content-Type: application/octet-stream; name=\"FinStock-$week.fsb\"",
        "Content-Disposition: attachment; filename=\"FinStock-$week.fsb\"",
        "Content-Transfer-Encoding: base64","",encoded,"").joinToString("\r\n")
    return rawMail(mime)
}

internal fun mailOutcome(status:Int,id:String?,config:String):String=when {
    status in 200..299 && !id.isNullOrBlank() -> "sent:"+id
    status==429 -> "queue:"+config
    status==401 || status==403 -> "denied"
    status==413 -> "tooLarge"
    else -> "uncertain"
}

internal data class RetryTicket(val week:String,val config:String,val attempt:String,
                               val state:String,val account:String,val address:String)

internal fun retryAllowed(state:String?,owner:String?,config:String?,attempt:String?):Boolean =
    state in listOf("denied","uncertain","paused") && !owner.isNullOrBlank() && owner==config && !attempt.isNullOrBlank()

// Only pause files still pending for this schedule, never a previously
// accepted or ambiguous attempt. The rejected file gets its own status.
internal fun weeksToPause(remaining:Collection<String>,attempted:String,config:String,
                          state:(String)->String?):List<String> =
    remaining.filter {it!=attempted && state(it)=="queue:"+config}

private fun fingerprint(bytes:ByteArray):String =
    Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))

internal fun mailLabel(slot:String?,config:String?):String=when {
    slot=="damaged" -> "Файл не прошёл проверку. Отправка остановлена. Создайте отдельную полную копию."
    slot=="local" -> "Только на устройстве"
    slot=="uncertain" -> "Отправка не подтверждена. Проверьте ящик, автоматического повтора не будет."
    slot=="paused" -> "Отправка приостановлена из-за отказа в доступе Gmail. Подтвердите эту неделю отдельно."
    slot=="denied" -> "Gmail отклонил доступ. Копия осталась на устройстве."
    slot=="tooLarge" -> "Размер превышает лимит Gmail. Выгрузите файл вручную."
    acceptedByGmail(slot) -> "Принято сервером Gmail, доставка не проверена"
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

internal fun gmail(app:PilotApplication,sender:String):MailSession? {
    if(sender.endsWith(".invalid",ignoreCase=true)) return null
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
    // Dates are displayed next to their week below the schedule controls.
    val summary get()=prefs.getString(STATUS,"Расписание выключено").orEmpty()
    fun observe(listener:SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }
    fun forget(listener:SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
    fun label(file:File):String {
        val week=file.nameWithoutExtension
        val slot=prefs.getString(name(week),null)
        val config=prefs.getString("config",null)
        if(slot=="paused" && (!active || config==null || prefs.getString("owner_$week",null)!=config))
            return "Прежняя очередь отключена. Файл не будет отправлен."
        return mailLabel(slot,config)
    }
    internal fun retryTicket(file:File):RetryTicket? {
        val week=file.nameWithoutExtension
        if(!active || recipient.isBlank() || file!=File(dir,"$week.fsb") ||
            !Regex("""\d{4}-\d{2}-\d{2}""").matches(week)) return null
        val slot=name(week)
        val state=prefs.getString(slot,null)
        val config=prefs.getString("config",null)
        val attempt=prefs.getString("attempt_$week",null)
        if(!retryAllowed(state,prefs.getString("owner_$week",null),config,attempt)) return null
        return RetryTicket(week,requireNotNull(config),requireNotNull(attempt),requireNotNull(state),sender,recipient)
    }

    private class InvalidArchive:Exception()
    // A restart of the schedule must not attach the new key to an old copy.
    // Even without the old key its recorded digest is still available.
    internal fun readForExport(file:File):Pair<ByteArray,String> {
        val week=file.nameWithoutExtension
        require(file==File(dir,"$week.fsb") && LocalDate.parse(week).toString()==week)
        val config=prefs.getString("config",null)
        val same=config!=null && config==prefs.getString("owner_$week",null)
        if(same) {
            val code=unwrap(requireNotNull(prefs.getString(SECRET,null)))
            try { return verifiedFile(file,code) to "Содержимое копии проверено" }
            catch(_:InvalidArchive) {throw ImportIssue("Копия повреждена. Сохраните полную копию заново.")}
        }
        val bytes=file.inputStream().use {it.bounded()}
        val expected=prefs.getString("digest_$week",null)
        if(bytes.isEmpty() || (expected!=null && fingerprint(bytes)!=expected))
            throw ImportIssue("Копия не совпала с оригиналом. Файл не записан.")
        return bytes to if(expected==null) "Старая копия без контрольной суммы. Проверьте её исходным ключом."
            else "Контрольная сумма совпала. Для проверки содержимого нужен исходный ключ."
    }
    // Use the bytes from the picker, never the local copy or the device key.
    // A matching digest establishes file identity, not delivery by Gmail.
    internal suspend fun reviewAttachment(bytes:ByteArray,entered:String,expected:String):AttachmentReview=withContext(Dispatchers.IO) {
        val opened=openBackupFile(bytes,entered,expected)
        val snapshot=opened.snapshot
        ensureActive()
        restoreInMemory(app,snapshot)
        ensureActive()
        val digest=fingerprint(bytes)
        val recorded=prefs.all.mapNotNull { (name,value)->
            if(!name.startsWith("digest_") || value !is String || value.isBlank()) return@mapNotNull null
            val day=runCatching {LocalDate.parse(name.removePrefix("digest_"))}.getOrNull()
                ?: return@mapNotNull null
            if(day.dayOfWeek!=DayOfWeek.MONDAY) null else day.toString() to value
        }
        val matches=recorded.filter {it.second==digest}
        val identity=when {
            recorded.isEmpty() -> "На этом устройстве нет контрольных сумм для сравнения."
            matches.isEmpty() -> "Совпадений с сохранёнными контрольными суммами нет. Сверьте отправителя и неделю."
            matches.size==1 -> "Контрольная сумма совпала с копией за неделю с "+dateLabel(matches.single().first)+"."
            else -> "Контрольная сумма совпала для нескольких недель. Проверьте дату вручную."
        }
        val same=app.db.exportAll().sheets==snapshot.sheets
        val lines=listOf("Вложение восстановлено во временной базе.",
            identity,
            "Проверено таблиц · "+snapshot.sheets.size+" · строк · "+snapshot.size()+".",
            if(same) "Таблицы совпадают с журналом." else "Таблицы отличаются от журнала. Сверьте дату копии.",
            "Журнал и очередь не менялись. Письмо не отправлялось.").joinToString("\n")
        AttachmentReview(lines,opened.digest)
    }

    internal suspend fun rehearse(file:File,entered:String):String=withContext(Dispatchers.IO) {
        val week=file.nameWithoutExtension
        require(file==File(dir,"$week.fsb") && LocalDate.parse(week).toString()==week)
        val config=prefs.getString("config",null)
        fun ownsCopy()=active && config!=null && config==prefs.getString("config",null) &&
            config==prefs.getString("owner_$week",null)
        val manual=entered.isNotBlank()
        val opened=try {
            mutex.lock()
            try {
                val code=if(manual) entered.trim() else {
                    if(!ownsCopy()) throw ImportIssue("Для этой копии введите её исходный ключ.")
                    unwrap(requireNotNull(prefs.getString(SECRET,null)))
                }
                openBackupFile(checkedBytes(file),code,"")
            } finally {mutex.unlock()}
        } catch(e:CancellationException) {throw e}
          catch(e:ImportIssue) {throw e}
          catch(_:Exception) {throw ImportIssue("Не удалось открыть копию. Проверьте файл и исходный ключ.")}
        ensureActive()
        val snapshot=opened.snapshot
        restoreInMemory(app,snapshot)
        val same=app.db.exportAll().sheets==snapshot.sheets
        if(!manual && !ownsCopy()) throw ImportIssue("Расписание изменилось. Повторите проверку.")
        listOf("Пробное восстановление выполнено · "+week,
            "SHA-256 файла\n"+opened.digest,
            if(manual) "Использован введённый ключ." else "Использован ключ расписания.",
            "Проверено таблиц · "+snapshot.sheets.size+" · строк · "+snapshot.size()+". Итоги рассчитаны.",
            if(same) "Таблицы совпадают с журналом." else "Таблицы отличаются от журнала. Проверьте дату копии.",
            "Журнал и очередь не менялись. Письмо не отправлялось.").joinToString("\n")
    }

    private fun checkedBytes(file:File):ByteArray {
        if(!file.isFile || file.length() !in 1L..MAX_FILE.toLong()) throw InvalidArchive()
        val bytes=file.inputStream().use {it.bounded()}
        val expected=prefs.getString("digest_"+file.nameWithoutExtension,null)
        if(expected!=null && fingerprint(bytes)!=expected) throw InvalidArchive()
        return bytes
    }
    private fun verifiedFile(file:File,code:String):ByteArray {
        val bytes=checkedBytes(file)
        try {FullBackup.open(bytes,code)}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {throw InvalidArchive()}
        return bytes
    }

    // Only the explicit confirmation on the mail screen can move an ambiguous
    // attempt back to the queue. An old dialog cannot replay a later attempt.
    internal suspend fun retry(ticket:RetryTicket) {
        mutex.lock()
        try {
            val file=File(dir,ticket.week+".fsb")
            check(retryTicket(file)==ticket)
            val code=unwrap(requireNotNull(prefs.getString(SECRET,null)))
            try {verifiedFile(file,code)}
            catch(e:Exception) {
                if(e is CancellationException) throw e
                throw ImportIssue("Не удалось проверить файл. Отправка не начата. Сохраните новую полную копию.")
            }
            currentCoroutineContext().ensureActive()
            check(retryTicket(file)==ticket)
            check(prefs.edit().putString(name(ticket.week),"queue:"+ticket.config)
                .remove("attempt_"+ticket.week).putString(STATUS,"Повтор разрешён. Ожидается сеть.").commit())
            requestSend()
        } finally {mutex.unlock()}
    }

    private fun saveStatus(value:String) {prefs.edit().putString(STATUS,value).apply()}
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
        check(prefs.edit().remove(SECRET).remove(ACCOUNT).remove(RECIPIENT).remove("config")
            .putBoolean(ENABLED,false).putString(STATUS,"Расписание выключено").commit())
    }
    internal fun inventory(verify:Boolean=false)=weeklyHistory(dir,prefs.all,verify)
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
                val file=File(dir,"$week.fsb")
                check(FullBackup.open(bytes,code)==snap)
                saveWeekly(file,bytes)
                if(config!=prefs.getString("config",null)) return
                check(prefs.edit().putString(slot,if(recipient.isBlank()) "local" else "queue:"+config)
                    .putString("owner_$week",config).putString("digest_$week",fingerprint(bytes))
                    .putString("createdAt_$week",weeklyTimestamp()).remove("acceptedAt_$week").commit())
                saveStatus(if(recipient.isBlank()) "Хранится на устройстве" else "Ожидает сеть")
            }
            else {
                val file=File(dir,"$week.fsb")
                val same=prefs.getString("owner_$week",null)==config
                val intact=if(same) {
                    val code=unwrap(requireNotNull(prefs.getString(SECRET,null)))
                    try {verifiedFile(file,code);true} catch(_:InvalidArchive) {false}
                } else try {readForExport(file);true}
                    catch(_:ImportIssue) {false}
                    catch(_:java.io.FileNotFoundException) {false}
                if(!intact && config==prefs.getString("config",null)) {
                    val edit=prefs.edit().putString(STATUS,"Копия этой недели отсутствует или повреждена. Сохраните новую полную копию отдельно.")
                    if(prefs.getString(slot,null)=="queue:"+config) edit.putString(slot,"damaged")
                    check(edit.commit())
                }
            }
            if(recipient.isNotBlank() && prefs.all.any {(k,v)->k.startsWith("copy_") && v=="queue:"+config}) requestSend()
        } finally {mutex.unlock()}
    }
    suspend fun deliver():Boolean=deliverUsing {app.connectMail(it)}

    internal suspend fun deliverUsing(connect:(String)->MailSession?):Boolean {
        mutex.lock()
        try {
            val config=prefs.getString("config",null) ?: return false
            fun current()=active && config==prefs.getString("config",null)
            val address=recipient
            val account=sender
            if(!current() || address.isBlank()) return false
            val pending=prefs.all.entries.mapNotNull { (k,v)->
                if(k.startsWith("copy_") && v=="queue:"+config &&
                    k.removePrefix("copy_").matches(Regex("""\d{4}-\d{2}-\d{2}""")))
                    File(dir,k.removePrefix("copy_")+".fsb") else null
            }.sortedByDescending {it.name}
            if(pending.isEmpty()) return false
            val session=try {connect(account)} catch(_:java.io.IOException) {
                if(!current()) return false
                saveStatus("Нет соединения. Ожидается повтор.")
                return true
            }
            if(!current()) return false
            if(session==null) {
                val edit=prefs.edit().putString(STATUS,"Нет доступа Gmail. Подключите прежний аккаунт и подтвердите повтор.")
                for(file in pending) {
                    val week=file.nameWithoutExtension
                    edit.putString(name(week),"denied").putString("owner_$week",config).putString("attempt_$week",uid())
                }
                check(edit.commit())
                return false
            }
            val code=unwrap(requireNotNull(prefs.getString(SECRET,null)))
            var unreadable=false
            for(file in pending) {
                val week=file.nameWithoutExtension
                val slot=name(week)
                if(!current()) return false
                val bytes=try {verifiedFile(file,code)}
                    catch(_:java.io.IOException) {unreadable=true;continue}
                    catch(_:InvalidArchive) {
                        if(!current()) return false
                        check(prefs.edit().putString(slot,"damaged").putString(STATUS,mailLabel("damaged",config)).commit())
                        continue
                    }
                val body=emailPayload(address,week,bytes)
                if(!current()) return false
                val job=currentCoroutineContext()
                try {
                    val (status,id)=session.post(body) {
                        job.ensureActive()
                        if(!current()) throw ScheduleChanged()
                        check(prefs.edit().putString(slot,"uncertain").putString("owner_$week",config)
                            .putString("attempt_$week",uid()).putString(STATUS,"Результат не подтверждён. Перед повтором проверьте почту.").commit())
                        job.ensureActive()
                        if(!current()) throw ScheduleChanged()
                    }
                    val result=mailOutcome(status,id,config)
                    val edit=prefs.edit().putString(slot,result)
                    // A reply belongs to this file even if the user switched
                    // schedules while the request was already in flight.
                    if(acceptedByGmail(result)) edit.putString("acceptedAt_$week",weeklyTimestamp())
                    if(current()) {
                        if(result=="denied") {
                            // Save the rejection and remaining holds together.
                            // Retrying one week must never release another week.
                            val pause=weeksToPause(pending.map {it.nameWithoutExtension},week,config) {
                                prefs.getString(name(it),null)
                            }
                            for(other in pause) {
                                edit.putString(name(other),"paused").putString("owner_$other",config)
                                    .putString("attempt_$other",uid())
                            }
                        }
                        val label=if(status==429) "Ограничение Gmail, повтор позднее" else mailLabel(result,config)
                        edit.putString(STATUS,"Неделя с "+dateLabel(week)+" · "+label)
                    }
                    check(edit.commit())
                    if(status==401) runCatching {session.invalidate()}
                    // A per-file size rejection or an ambiguous reply must not
                    // strand unrelated backups. Never resubmit that file.
                    if(!current()) return false
                    if(result=="queue:"+config) return true
                    if(result=="denied") return false
                } catch(_:ScheduleChanged) {return false}
                  catch(_:java.io.IOException) {
                    if(!current()) return false
                    if(prefs.getString(slot,"")=="uncertain") continue
                    saveStatus("Нет соединения. Ожидается повтор.")
                    return true
                }
            }
            if(unreadable && current()) {
                saveStatus("Файл временно недоступен. Чтение будет повторено.")
                return true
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
                catch(e:Exception){getSharedPreferences("schedule",MODE_PRIVATE).edit().putString(STATUS,e.storageMessage("Ошибка копии. Проверьте место и доступ.")).apply();false}
            withContext(Dispatchers.Main) {pending.remove(params.jobId);jobFinished(params,again)}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean {pending.remove(params.jobId)?.cancel();return true}
}
