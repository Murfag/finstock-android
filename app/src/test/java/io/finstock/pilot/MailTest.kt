package io.finstock.pilot

import org.junit.Test
import java.time.LocalDate
import java.util.Base64
class MailTest {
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
}
