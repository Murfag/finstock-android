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
    @Insert suspend fun post(entry: Entry)
    @Delete suspend fun remove(entry: Entry)
}

@Database(entities = [Entry::class], version = 1, exportSchema = false)
abstract class PilotDb : RoomDatabase() {
    abstract fun journal(): Journal
}
