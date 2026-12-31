package io.finstock.pilot

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val TEST_TEXT="Это проверочное письмо FinStock. Данные учёта, ключи и вложения не отправлялись."

internal enum class CheckMail(val message:String) {
    ACCEPTED("Gmail принял тестовое письмо. Проверьте входящие и папку «Спам»."),
    DENIED("Нет доступа. Подключите Gmail заново."),
    LIMIT("Gmail ограничил частоту запросов. Повторите проверку позже."),
    OFFLINE("Нет соединения. Тестовое письмо не отправлено."),
    UNKNOWN("Отправка не подтверждена. Проверьте почту перед повтором.")
}

// A single explicit action. No schedule, backup, retry queue or database access.
internal data class MailTarget(val account:String,val address:String) {
    init { require(validMail(account) && validMail(address)) }
    fun matches(sender:String,to:String,repeat:String)=account==sender && address==to && to==repeat

    suspend fun checkMail(connect:(String)->MailSession?):CheckMail {
        var attempted=false
        try {
            val session=connect(account) ?: return CheckMail.DENIED
            val mime=listOf("To: "+address,"Subject: FinStock test","MIME-Version: 1.0",
                "Content-Type: text/plain; charset=UTF-8","Content-Transfer-Encoding: base64","",
                Base64.getMimeEncoder().encodeToString(TEST_TEXT.toByteArray()),"").joinToString("\r\n")
            val context=currentCoroutineContext()
            context.ensureActive()
            val (status,id)=session.post(rawMail(mime)) {
                context.ensureActive()
                attempted=true
            }
            if(status==401) runCatching {session.invalidate()}
            return when {
                status in 200..299 && !id.isNullOrBlank() -> CheckMail.ACCEPTED
                status==401 || status==403 -> CheckMail.DENIED
                status==429 -> CheckMail.LIMIT
                else -> CheckMail.UNKNOWN
            }
        } catch(e:CancellationException) {throw e}
          catch(_:IOException) {return if(attempted) CheckMail.UNKNOWN else CheckMail.OFFLINE}
          catch(_:Exception) {return CheckMail.UNKNOWN}
    }
}
