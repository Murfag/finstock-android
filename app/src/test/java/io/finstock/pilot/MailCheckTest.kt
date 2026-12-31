package io.finstock.pilot

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.*
import org.junit.Test

class MailCheckTest {
    private val target=MailTarget("from@example.invalid","to+test@example.invalid")
    private class Fake(val result:Pair<Int,String?>,val loseReply:Boolean=false):MailSession {
        var writes=0
        var invalidations=0
        var body=""
        override fun invalidate() {invalidations++}
        override suspend fun post(body:ByteArray,beforeWrite:()->Unit):Pair<Int,String?> {
            beforeWrite()
            writes++
            this.body=Base64.getUrlDecoder().decode(body.decodeToString().substringAfter("\":\"").substringBefore("\"")).decodeToString()
            if(loseReply) throw IOException()
            return result
        }
    }

    @Test fun oneConfirmationSendsOnlyOnePlainMessage()=runBlocking {
        val transport=Fake(200 to "id")
        check(target.checkMail {check(it==target.account);transport}==CheckMail.ACCEPTED)
        check(transport.writes==1 && transport.invalidations==0)
        val mime=transport.body
        check(mime.startsWith("To: "+target.address+"\r\nSubject: FinStock test\r\n"))
        check("attachment" !in mime && "text/plain" in mime && ".fsb" !in mime && target.account !in mime)
        check(Base64.getMimeDecoder().decode(mime.substringAfter("\r\n\r\n").trim()).decodeToString()==TEST_TEXT)
    }

    @Test fun lostReplyNeverRetriesAndMissingIdIsNotSuccess()=runBlocking {
        for(fake in listOf(Fake(200 to null),Fake(200 to "ok",true),Fake(500 to null))) {
            check(target.checkMail {fake}==CheckMail.UNKNOWN && fake.writes==1)
        }
        check(target.checkMail {throw IOException()}==CheckMail.OFFLINE)
        check(target.checkMail {null}==CheckMail.DENIED)
        val denied=Fake(401 to null)
        check(target.checkMail {denied}==CheckMail.DENIED && denied.invalidations==1)
        val limited=Fake(429 to null)
        check(target.checkMail {limited}==CheckMail.LIMIT && limited.writes==1)
        check(runCatching {target.checkMail {throw CancellationException()}}.exceptionOrNull() is CancellationException)
    }

    @Test fun changedAddressOrAccountInvalidatesConfirmation() {
        check(target.matches(target.account,target.address,target.address))
        check(!target.matches("other@example.invalid",target.address,target.address))
        check(!target.matches(target.account,target.address,"changed@example.invalid"))
        check(!target.matches(target.account,"changed@example.invalid",target.address))
        for(value in listOf(".a@b.ru","a.@b.ru","a..x@b.ru","a@b..ru","a@-b.ru","a@b-.ru","a@b.ru\nCc:x@y.ru")) {
            check(!validMail(value))
            check(runCatching {MailTarget(target.account,value)}.isFailure)
        }
    }
}
