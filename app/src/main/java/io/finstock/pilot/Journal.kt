package io.finstock.pilot

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity
data class Entry(
    @PrimaryKey val id: String,
    val day: String, val category: String,
    val rub: Long, val usd: Long, val kind: Int
) {
    init {
        require(category.isNotBlank())
        require(when(kind) {
            0 -> rub < 0 && usd == 0L
            1 -> rub > 0 && usd == 0L
            2 -> rub < 0 && usd > 0
            else -> false
        })
    }
}

@Dao
interface Journal {
    @Query("SELECT * FROM Entry ORDER BY day DESC, rowid DESC")
    fun observe(): Flow<List<Entry>>
    @Query("SELECT * FROM Entry ORDER BY rowid ASC LIMIT 25001")
    suspend fun snapshot(): List<Entry>

    @Insert suspend fun insertAll(rows: List<Entry>)

    @Transaction
    suspend fun restoreEmpty(rows: List<Entry>): Boolean {
        val existing = snapshot()
        if (existing == rows) return false
        check(existing.isEmpty()) { "Journal not empty" }
        insertAll(rows)
        check(snapshot() == rows) { "Restore mismatch" }
        return true
    }

    @Insert suspend fun post(entry: Entry)
    @Delete suspend fun remove(entry: Entry)
}

@Database(entities = [Entry::class], version = 1, exportSchema = false)
abstract class PilotDb : RoomDatabase() {
    abstract fun journal(): Journal
}
