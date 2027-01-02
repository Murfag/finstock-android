package io.finstock.pilot

import android.net.Uri
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException

// The file identity is independent of the key, filename and current journal.
// A second export of identical sheets is a different encrypted file.
internal fun backupDigest(bytes:ByteArray)=digestHex(MessageDigest.getInstance("SHA-256").digest(bytes))

internal fun digestHex(hash:ByteArray):String {
    require(hash.size==32)
    val digits="0123456789abcdef"
    return buildString(64) {
        for(b in hash) {
            append(digits[(b.toInt() ushr 4) and 15])
            append(digits[b.toInt() and 15])
        }
    }
}

internal fun normalizedDigest(value:String):String? {
    val hex=value.filterNot {it.isWhitespace()}
    return if(hex.matches(Regex("[0-9a-fA-F]{64}"))) hex.lowercase() else null
}

internal data class OpenedBackup(val snapshot:Snapshot,val digest:String)
internal data class AttachmentReview(val message:String,val digest:String)

// Compare and decrypt one bounded read. No URI or plaintext is retained for a
// second read after the user leaves the preview.
internal fun openBackupFile(bytes:ByteArray,key:String,expected:String):OpenedBackup {
    if(key.trim().length!=43) throw ImportIssue("Введите исходный ключ копии и выберите файл заново.")
    if(bytes.size !in 1..MAX_FILE) throw ImportIssue("Проверьте размер файла FSB.")
    val actual=backupDigest(bytes)
    if(expected.isNotEmpty()) {
        val known=normalizedDigest(expected) ?: throw ImportIssue("Проверьте контрольную сумму SHA-256.")
        if(known!=actual) throw ImportIssue("Выбран другой файл. Контрольная сумма не совпадает. Журнал не изменён.")
    }
    val snapshot=try {
        FullBackup.open(bytes,key.trim())
    } catch(e:CancellationException) {throw e}
      catch(_:Exception) {throw ImportIssue("Не удалось открыть копию. Проверьте исходный ключ и файл FSB.")}
    return OpenedBackup(snapshot,actual)
}

// This receipt lives only in the open exchange screen. It stores neither
// the recovery key nor a persistent permission to the selected document.
internal class SafetyCopy(val uri:Uri,val saved:Snapshot,val digest:String)
internal class SafetyCopyUnavailable:Exception()

internal suspend fun PilotDb.restoreAfterCheck(
    trial:TransferPreview,copy:SafetyCopy?,read:(Uri)->ByteArray,
    scheduled:()->Boolean,notice:(DueNotice)->Unit
):Int {
    if(scheduled()) throw ImportIssue("Перед заменой отключите еженедельные копии")
    if(!trial.same && trial.needsBackup) {
        if(copy==null || copy.saved.sheets!=trial.original.sheets) throw SafetyCopyUnavailable()
        withContext(Dispatchers.IO) {
            val current=try {backupDigest(read(copy.uri))}
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {throw SafetyCopyUnavailable()}
            if(current!=copy.digest) throw SafetyCopyUnavailable()
        }
    }
    // A cloud document provider may take time. Recheck the schedule and
    // leave the live profile comparison inside the existing Room transaction.
    return withContext(Dispatchers.IO+NonCancellable) {
        if(scheduled()) throw ImportIssue("Перед заменой отключите еженедельные копии")
        restoreWithNotices(trial) {notice(it)}
    }
}
