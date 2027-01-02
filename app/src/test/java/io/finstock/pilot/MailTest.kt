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

    private fun historyFixture(block:(java.io.File)->Unit) {
        val dir=java.nio.file.Files.createTempDirectory("weekly").toFile()
        try {block(dir)} finally {dir.deleteRecursively()}
    }

    private fun recorded(bytes:ByteArray)=Base64.getEncoder().encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test fun acceptedWeekSurvivesFileLossWithoutExposingMailMetadata()=historyFixture {dir->
        val original=ByteArray(33001) {it.toByte()}
        val saved=mapOf("copy_2026-01-05" to "sent:hidden-id","digest_2026-01-05" to recorded(original),
            "sender" to "hidden-account","secret" to "hidden-key","copy_2025-12-22" to "local")
        val weeks=weeklyHistory(dir,saved,true)
        check(weeks.map {it.file.name}==listOf("2026-01-05.fsb","2025-12-22.fsb"))
        check(weeks.all {it.local==LocalCopy.MISSING && !it.local.usable})
        check(weeks.first().digest==backupDigest(original))
        check("Принято сервером" in weeks.first().delivery && "доставка не проверена" in weeks.first().delivery)
        check("Только на устройстве" !in weeks.last().delivery)
        check("hidden-" !in weeks.toString() && dir.listFiles()!!.isEmpty())
    }

    @Test fun historyUsesOnlyScheduledWeeksAndPreservesLegacyCopies()=historyFixture {dir->
        val old=dir.resolve("2025-12-29.fsb")
        old.writeText("legacy")
        dir.resolve("2025-12-30.fsb").writeText("Tuesday")
        dir.resolve("2025-12-22.fsb.tmp").writeText("incomplete")
        dir.resolve("2025-12-15.fsb").mkdir()
        val saved=mapOf("copy_../escape" to "local","copy_2025-02-31" to "local",
            "owner_2025-12-08" to "c","digest_2025-12-07" to "bad","digest_2026-01-05" to recorded(byteArrayOf(3)))
        val rows=weeklyHistory(dir,saved,true)
        check(rows.size==2 && rows.first().local==LocalCopy.MISSING)
        check(rows.last().file==old && rows.last().local==LocalCopy.LEGACY && rows.last().local.usable)
        check(rows.last().digest==null && old.readText()=="legacy")
    }

    @Test fun weeklyAuditSpotsSameSizeReplacementAndNeverRewritesFiles()=historyFixture {dir->
        val original=ByteArray(33001) {it.toByte()}
        val file=dir.resolve("2025-12-29.fsb")
        val saved=mapOf("copy_2025-12-29" to "queue:former","digest_2025-12-29" to recorded(original),
            "enabled" to true,"config" to "new")
        file.writeBytes(original)
        check(weeklyHistory(dir,saved,false).single().local==LocalCopy.PRESENT)
        val verified=weeklyHistory(dir,saved,true).single()
        check(verified.local==LocalCopy.VERIFIED && "отключена" in verified.delivery)
        val replacement=original.clone().also {it[it.lastIndex]=99}
        file.writeBytes(replacement)
        val row=weeklyHistory(dir,saved,true).single()
        check(row.local==LocalCopy.CHANGED && !row.local.usable && row.digest==backupDigest(original))
        check(file.readBytes().contentEquals(replacement))
        file.writeBytes(byteArrayOf())
        check(weeklyHistory(dir,saved,false).single().local==LocalCopy.INVALID_SIZE)
    }

    @Test fun damagedReferencesCannotBecomeVerifiedOrLeakSettings()=historyFixture {dir->
        dir.resolve("2026-01-05.fsb").writeText("data")
        for(bad in listOf("","not-a-reference","A".repeat(44),false)) {
            val row=weeklyHistory(dir,mapOf("digest_2026-01-05" to bad,"copy_2026-01-05" to "queue:c",
                "enabled" to true,"config" to "c"),true).single()
            check(row.local==LocalCopy.BAD_REFERENCE && !row.local.usable)
            check(row.digest==null && "В очереди" !in row.delivery && "not-a-reference" !in row.toString())
        }
    }

    @Test fun delayedMailKeepsSeparateCreationAndReceiptTimesPerWeek()=historyFixture {dir->
        val data=mapOf("enabled" to true,"config" to "new",
            "copy_2026-01-05" to "sent:receipt","owner_2026-01-05" to "new",
            "createdAt_2026-01-05" to "2026-01-06T08:02:03+03:00",
            "acceptedAt_2026-01-05" to "2026-01-14T18:05:06+07:00",
            "copy_2026-01-12" to "queue:new","owner_2026-01-12" to "new",
            "createdAt_2026-01-12" to "2026-01-12T12:14Z")
        val rows=weeklyHistory(dir,data,false)
        val old=rows.last()
        check(old.accepted && !old.previousSchedule && old.local==LocalCopy.MISSING)
        check(old.creationLine()=="Создана · 06.01.2026 08:02:03 UTC+03:00")
        check(old.acceptanceLine()=="Gmail принял · 14.01.2026 18:05:06 UTC+07:00")
        check(rows.first().creationLine()=="Создана · 12.01.2026 12:14:00 UTC+00:00")
        check(rows.first().acceptanceLine()==null && rows.first().acceptedAt==null)
    }

    @Test fun oldSummaryAndFileModificationNeverSupplyWeeklyDates()=historyFixture {dir->
        dir.resolve("2026-01-05.fsb").writeText("legacy")
        val data=mapOf("created" to "2026-01-05T14:32Z","accepted" to "2026-01-05T14:33Z",
            "copy_2026-01-05" to "sent:hidden","createdAt_2026-01-12" to "2026-01-12T09:31Z",
            "acceptedAt_2026-01-12" to "2026-01-12T09:32Z")
        val row=weeklyHistory(dir,data,true).single()
        check(row.accepted && row.createdAt==null && row.acceptedAt==null)
        check(row.creationLine()=="Дата создания не сохранена" && row.acceptanceLine()=="Время приёма Gmail не сохранено")
        check("hidden" !in row.toString())
    }

    @Test fun receiptTimeRequiresConfirmedAcceptanceAndNeverDisplaysArbitraryMetadata()=historyFixture {dir->
        val base=mapOf("createdAt_2026-01-05" to "hidden-address","acceptedAt_2026-01-05" to "2026-01-09T15:19Z")
        for(slot in listOf("uncertain","denied","paused","queue:c","sent:  ","tooLarge","damaged","local")) {
            val row=weeklyHistory(dir,base+("copy_2026-01-05" to slot),false).single()
            check(!row.accepted && row.acceptedAt==null && row.acceptanceLine()==null)
            check(row.createdAt==null && "hidden" !in row.toString())
        }
        for(bad in listOf("2026-02-30T12:00Z","2026-01-06T17:00","hidden-key",23)) {
            val row=weeklyHistory(dir,mapOf("copy_2026-01-05" to "sent:id","acceptedAt_2026-01-05" to bad),true).single()
            check(row.accepted && row.acceptedAt==null && "hidden" !in row.toString())
        }
    }

    @Test fun changedScheduleRetainsTheOldReceiptWithoutClaimingANewSend()=historyFixture {dir->
        val original=mapOf("owner_2026-01-05" to "first","enabled" to true,"config" to "first",
            "copy_2026-01-05" to "sent:hidden","acceptedAt_2026-01-05" to weeklyTimestamp())
        val first=weeklyHistory(dir,original,false).single()
        check(first.acceptedAt!=null && !first.previousSchedule)
        for(other in listOf(original+("config" to "second"),original+("enabled" to false))) {
            val saved=weeklyHistory(dir,other,true).single()
            check(saved==first.copy(previousSchedule=true))
        }
    }
}
