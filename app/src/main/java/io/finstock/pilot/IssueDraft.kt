package io.finstock.pilot

import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// One local, unposted form. The movement token distinguishes even identical
// rolls and detects intervening issues followed by a reversal to the same weight.
data class IssueLine(val item:String,val movement:String,val available:String,val amount:String)

data class IssueDraft(val action:String,val place:String,val variant:String,val day:String,
                      val reason:String,val reference:String,val lines:List<IssueLine>) {
    init {
        require(action.isNotBlank() && '/' !in action && reason in listOf(SHIP,USE))
        require(lines.isNotEmpty() && lines.map {it.item}.toSet().size==lines.size)
    }
    companion object {
        fun start(place:String,variant:String,date:String,selected:List<OnHand>)=
            IssueDraft(uid(),place,variant,date,SHIP,"",selected.map {
                require(it.item.place==place && it.item.variant==variant && it.quantity.signum()>0)
                val q=it.quantity.label()
                IssueLine(it.item.id,it.events.last().id,q,q)
            })
    }
    fun latest(book:Stock):Map<String,StockMove> {
        val wanted=lines.map {it.item}.toSet()
        val matching=book.items.filter {it.id in wanted && it.place==place && it.variant==variant}
            .mapTo(hashSetOf()) {it.id}
        return book.moves.filter {it.item in matching && it.place==place}.associateBy {it.item}
    }
}

internal fun IssueLine.matches(row:StockMove?)=row!=null && row.id==movement &&
    number(row.after).compareTo(number(available))==0 && number(row.after).signum()>0

internal class StaleIssue:IllegalStateException("Остатки изменились. Сверьте выбранные позиции перед проведением.")

// Keep transient form input outside the full account exchange and Android backup.
// An old activity may finish saving after a new activity opens. Compare contents
// before replacing the slot, and never remove a newly saved form by mistake.
internal class IssueDraftFile(directory:File) {
    private val file=AtomicFile(File(directory,"stock-issue-v1"))
    private companion object {
        val lock=Mutex()
        const val FORMAT=1
        const val MAX_ROWS=50000
    }

    private fun read():IssueDraft? {
        val input=try {file.openRead()} catch(e:FileNotFoundException) {
            if(file.baseFile.exists()) throw e
            return null
        }
        return DataInputStream(input.buffered()).use {data->
            check(data.readInt()==FORMAT)
            val action=data.readUTF()
            val place=data.readUTF()
            val variant=data.readUTF()
            val day=data.readUTF()
            val reason=data.readUTF()
            val reference=data.readUTF()
            val size=data.readInt()
            check(size in 1..MAX_ROWS)
            val lines=List(size) {IssueLine(data.readUTF(),data.readUTF(),data.readUTF(),data.readUTF())}
            check(lines.all {it.item.isNotBlank() && it.movement.isNotBlank() && number(it.available).signum()>0})
            check(data.read()==-1)
            IssueDraft(action,place,variant,day,reason,reference,lines)
        }
    }
    suspend fun load()=withContext(Dispatchers.IO) {lock.withLock {read()}}

    suspend fun save(previous:IssueDraft?,next:IssueDraft)=withContext(Dispatchers.IO) {
        lock.withLock {
            check(previous==read() && (previous==null || previous.action==next.action))
            require(next.lines.size<=MAX_ROWS)
            val stream=file.startWrite()
            try {
                val out=DataOutputStream(stream.buffered())
                out.writeInt(FORMAT)
                for(value in listOf(next.action,next.place,next.variant,next.day,next.reason,next.reference))
                    out.writeUTF(value)
                out.writeInt(next.lines.size)
                for(line in next.lines) {
                    out.writeUTF(line.item)
                    out.writeUTF(line.movement)
                    out.writeUTF(line.available)
                    out.writeUTF(line.amount)
                }
                out.flush()
                file.finishWrite(stream)
            } catch(e:Exception) {
                file.failWrite(stream)
                throw e
            }
            check(read()==next)
        }
    }

    // Null is reserved for explicit removal of a damaged slot. A readable
    // replacement written by another activity must survive this request.
    suspend fun clear(previous:IssueDraft?)=withContext(Dispatchers.IO) {
        lock.withLock {
            if(previous==null) check(runCatching {read()}.isFailure)
            else check(read()==previous)
            file.delete()
            check(read()==null)
        }
    }
}
