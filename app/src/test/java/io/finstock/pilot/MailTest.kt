package io.finstock.pilot

import org.junit.Test
import java.time.LocalDate
import java.util.Base64
class MailTest {
    @Test fun responseMustConfirmAcceptanceBeforeShowingSuccess() {
        check(mailOutcome(200,"m1","c")=="sent:m1")
        for(status in listOf(200,204,302,400,408,500,502,503)) {
            check(mailOutcome(status,null,"c")=="uncertain")
            check(mailOutcome(status,"  ","c")=="uncertain")
        }
        check(mailOutcome(500,"m1","c")=="uncertain")
        check(mailOutcome(401,null,"c")=="denied")
        check(mailOutcome(403,null,"c")=="denied")
        check(mailOutcome(413,null,"c")=="tooLarge")
        check(mailOutcome(429,null,"c")=="queue:c")
    }
    @Test fun formerQueueIsNeverDisplayedAsActive() {
        check(mailLabel("queue:a","a").contains("В очереди"))
        for(config in listOf("b",null)) {
            check(mailLabel("queue:a",config).contains("отключена"))
            check(mailLabel("local",config).contains("Только"))
            check(mailLabel("sent:1",config).contains("Принято"))
            check(mailLabel("uncertain",config).contains("повтора не будет"))
            check(!mailLabel("sent:",config).contains("Принято"))
        }
    }
    @Test fun mondayKeyAndOnlyEncryptedFile() {
        check(weekOf(LocalDate.parse("2027-01-03"))=="2026-12-28")
        check(weekOf(LocalDate.parse("2027-01-04"))=="2027-01-04")
        check(!validMail("demo@sample.invalid\r\nBcc: other@sample.invalid"))
        val content=ByteArray(140) {it.toByte()}
        val payload=emailPayload("test@example.invalid","2027-01-04",content).decodeToString()
        val mime=Base64.getUrlDecoder().decode(payload.substringAfter("\":\"").substringBefore("\"")).decodeToString()
        check(mime.contains("Content-Disposition: attachment") && mime.contains("2027-01-04.fsb"))
        check(Base64.getMimeDecoder().decode(mime.substringAfter("\r\n\r\n")).contentEquals(content))
    }

    @Test fun explicitRetryBelongsToOneScheduleAndOneAttempt() {
        for(state in listOf("denied","uncertain","paused")) {
            check(retryAllowed(state,"first","first","a"))
            check(!retryAllowed(state,"first","second","a"))
            check(!retryAllowed(state,"first",null,"a"))
            check(!retryAllowed(state,null,"first","a"))
            check(!retryAllowed(state,"first","first",""))
            check(!retryAllowed(state,"first","first",null))
        }
        for(state in listOf("sent:x","sent:","queue:first","local","damaged","tooLarge",null))
            check(!retryAllowed(state,"first","first","a"))
        check(mailLabel("damaged","first").contains("Отправка остановлена"))
    }

    @Test fun accessRejectionPausesOnlyUnsentWeeksOfTheSameSchedule() {
        val states=mapOf("accepted" to "sent:receipt","unknown" to "uncertain",
            "tried" to "queue:c","first" to "queue:c","prior" to "queue:old",
            "local" to "local","broken" to "damaged","second" to "queue:c","held" to "paused")
        for(status in listOf(401,403)) {
            check(mailOutcome(status,null,"c")=="denied")
            check(weeksToPause(states.keys,"tried","c",states::get)==listOf("first","second"))
        }
        check("отдельно" in mailLabel("paused","c"))
        check(weeksToPause(listOf("gone","tried"),"tried","c",states::get).isEmpty())
    }
}
