package io.finstock.pilot

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Base64

internal enum class LocalCopy(val detail:String,val usable:Boolean=false) {
    MISSING("Файл отсутствует на устройстве."),
    INVALID_SIZE("Файл пуст или превышает допустимый размер."),
    UNREADABLE("Не удалось прочитать файл."),
    BAD_REFERENCE("Повреждена сохранённая контрольная сумма. Сверьте оригинал на другом носителе."),
    CHANGED("Файл изменился с момента создания. SHA-256 не совпадает."),
    LEGACY("Исходная сумма неизвестна. Проверьте восстановление с ключом.",true),
    PRESENT("Файл на устройстве. SHA-256 ещё не проверена.",true),
    VERIFIED("SHA-256 совпадает с исходной. Проверьте восстановление с ключом.",true)
}

internal data class WeeklyRecord(val file:File,val delivery:String,val local:LocalCopy,
                                 val size:Long,val digest:String?,
                                 val createdAt:OffsetDateTime?,val acceptedAt:OffsetDateTime?,
                                 val accepted:Boolean,val previousSchedule:Boolean) {
    fun creationLine()=createdAt?.let {"Создана · "+eventLabel.format(it)}
        ?: "Дата создания не сохранена"
    fun acceptanceLine()=when {
        !accepted->null
        acceptedAt==null->"Время приёма Gmail не сохранено"
        else->"Gmail принял · "+eventLabel.format(acceptedAt)
    }
}

private val eventLabel=DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm:ss 'UTC'xxx",Locale.ROOT)

// Keep the original device offset. File modification time and global
// timestamps from older versions cannot be reliably assigned to a week.
internal fun weeklyTimestamp()=OffsetDateTime.now().withNano(0).toString()

private fun eventTime(value:Any?):OffsetDateTime? {
    if(value !is String || value.length !in 17..28) return null
    val stamp=runCatching {OffsetDateTime.parse(value)}.getOrNull() ?: return null
    return stamp.takeIf {it.year in 1..9999 && it.nano==0 && it.toString()==value}
}

internal fun acceptedByGmail(slot:String?)=
    slot!=null && slot.startsWith("sent:") && slot.substringAfter(':').isNotBlank()

// Only keys derived from a Monday are meaningful. Never construct paths
// from an unchecked preference, a recipient, or a Gmail response.
private fun validWeek(value:String):Boolean {
    if(value.length!=10) return false
    val day=runCatching { LocalDate.parse(value) }.getOrNull() ?: return false
    return day.dayOfWeek==DayOfWeek.MONDAY && day.toString()==value
}

private fun originalDigest(value:Any?):String? {
    if(value !is String || value.length!=44) return null
    val hash=runCatching {Base64.getDecoder().decode(value)}.getOrNull() ?: return null
    if(hash.size!=32 || Base64.getEncoder().encodeToString(hash)!=value) return null
    return digestHex(hash)
}

// Read one chunk at a time even if an entire year's copies are checked.
private fun verifyLocal(file:File,size:Long,expected:String):LocalCopy {
    val hash=MessageDigest.getInstance("SHA-256")
    var count=0L
    file.inputStream().buffered().use {input->
        val chunk=ByteArray(16384)
        while(true) {
            val n=input.read(chunk)
            if(n<0) break
            count+=n
            if(count>size) return LocalCopy.CHANGED
            hash.update(chunk,0,n)
        }
    }
    return if(count==size && digestHex(hash.digest())==expected) LocalCopy.VERIFIED else LocalCopy.CHANGED
}

private fun deliveryLabel(week:String,settings:Map<String,*>,usable:Boolean):String {
    val slot=settings["copy_"+week] as? String
    val config=if(settings["enabled"]==true) settings["config"] as? String else null
    if(slot=="paused" && (config==null || settings["owner_"+week]!=config))
        return "Прежняя очередь отключена. Файл не будет отправлен."
    if(usable || slot=="uncertain" || acceptedByGmail(slot))
        return mailLabel(slot,config)
    return when(slot) {
        "local" -> "Копия создавалась без отправки."
        "denied","paused" -> "Доступ Gmail отклонён. Отправка не подтверждена."
        "tooLarge" -> "Копия превышала лимит Gmail."
        else -> "Отправка не подтверждена. Проверьте наличие вложения в почте."
    }
}

internal fun weeklyHistory(dir:File,settings:Map<String,*>,verify:Boolean):List<WeeklyRecord> {
    val weeks=mutableSetOf<String>()
    for(key in settings.keys) {
        if(key.startsWith("copy_") || key.startsWith("digest_")) {
            val week=key.substringAfter('_')
            if(validWeek(week)) weeks.add(week)
        }
    }
    val entries=dir.listFiles()
    if(entries==null && dir.exists()) throw IOException("Weekly folder unavailable")
    for(file in entries.orEmpty()) {
        if(file.isFile && file.extension=="fsb" && validWeek(file.nameWithoutExtension))
            weeks.add(file.nameWithoutExtension)
    }
    return weeks.sortedDescending().map {week->
        val file=File(dir,"$week.fsb")
        val key="digest_"+week
        val digest=originalDigest(settings[key])
        val size=file.length()
        val local=try {
            when {
                !file.exists() -> LocalCopy.MISSING
                !file.isFile || !file.canRead() -> LocalCopy.UNREADABLE
                size !in 1L..MAX_FILE.toLong() -> LocalCopy.INVALID_SIZE
                digest==null && settings.containsKey(key) -> LocalCopy.BAD_REFERENCE
                digest==null -> LocalCopy.LEGACY
                !verify -> LocalCopy.PRESENT
                else -> verifyLocal(file,size,digest)
            }
        } catch(_:IOException) {LocalCopy.UNREADABLE}
          catch(_:SecurityException) {LocalCopy.UNREADABLE}
        val accepted=acceptedByGmail(settings["copy_$week"] as? String)
        val owner=settings["owner_$week"] as? String
        val previous=!owner.isNullOrBlank() && (settings["enabled"]!=true || settings["config"]!=owner)
        WeeklyRecord(file,deliveryLabel(week,settings,local.usable),local,size,digest,
            eventTime(settings["createdAt_$week"]),
            if(accepted) eventTime(settings["acceptedAt_$week"]) else null,accepted,previous)
    }
}
