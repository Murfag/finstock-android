package io.finstock.pilot

import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.io.OutputStream

private class FullStorage:IOException()

internal fun Exception.storageMessage(fallback:String):String {
    val causes=generateSequence<Throwable>(this) {it.cause}.take(10)
    if(causes.any {error->
        error is FullStorage || error is SQLiteFullException ||
            (error is ErrnoException && error.errno in setOf(OsConstants.ENOSPC,OsConstants.EDQUOT)) ||
            (error is IOException && listOf("ENOSPC","EDQUOT","no space left on device").any {
                error.message?.contains(it,ignoreCase=true)==true
            })
    }) return "Недостаточно места. Освободите память или выберите другое хранилище и повторите."
    if(this is SecurityException) return "Нет доступа. Проверьте разрешение и выбранное хранилище."
    return fallback
}

// A weekly background task should not request eviction of other apps’ caches.
// If the volume cannot be measured, rely on the atomic write and read-back.
private fun availableBytes(target: File): Long = try {
    android.os.StatFs(requireNotNull(target.parent)).availableBytes
} catch (_: IllegalArgumentException) {
    0L
}

// Only for app-private files. Document providers need separate read-back validation.
internal fun saveWeekly(target:File,bytes:ByteArray,
                        available:Long=availableBytes(target),
                        write:(OutputStream,ByteArray)->Unit={stream,data->stream.write(data)}) {
    if(available>0 && available<bytes.size) throw FullStorage()
    val file=AtomicFile(target)
    val stream=file.startWrite()
    try {
        write(stream,bytes)
        stream.flush()
        stream.fd.sync()
        check(stream.channel.size()==bytes.size.toLong())
        file.finishWrite(stream)
    } catch(e:Exception) {
        file.failWrite(stream)
        throw e
    }
    check(file.readFully().contentEquals(bytes))
}
