package io.finstock.pilot

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Exercise the platform's SQLITE_FULL path. The file is private to this test.
 * Only SQLite's page limit changes. Never fill the device or touch the live db.
 */
internal suspend fun quotaRecovery(context:Context) = withContext(Dispatchers.IO) {
    val name="quota-"+uid()+".db"
    fun open()=Room.databaseBuilder(context,PilotDb::class.java,name).build()
    val from=Wallet("card","Карта","RUB",100000L,"2026-03-01")
    val to=Wallet("cash","Наличные","RUB",5000L,"2026-03-01")
    val row=Draft(kind=2,wallet=from.id,target=to.id,amount="175,25",fee="4,75",day="2026-03-02")
    val initial=mapOf("card" to 100000L,"cash" to 5000L)
    val expected=mapOf("card" to 82000L,"cash" to 22525L)
    try {
        val db=open()
        val before:Snapshot
        try {
            val journal=db.journal()
            journal.setup(Profile(),from,to)
            journal.saveDraft(row)
            before=db.exportAll()
            var exhausted=false
            val attempt=runCatching {
                db.withTransaction {
                    val sql=db.openHelper.writableDatabase
                    fun pragma(command:String)=sql.query("PRAGMA "+command).use {cursor->
                        check(cursor.moveToFirst())
                        cursor.getLong(0)
                    }
                    val page=pragma("page_size")
                    val limit=pragma("page_count")+8
                    check(page in 512L..65536L && pragma("max_page_count="+limit)==limit)
                    check(journal.commit(row))
                    val staged=journal.ledger()
                    check(staged.draft==null && staged.balances==expected)
                    // Stage the entire transfer first, then fail its enclosing transaction.
                    sql.execSQL("CREATE TABLE quota_probe (data BLOB)")
                    try {
                        sql.execSQL("INSERT INTO quota_probe VALUES (zeroblob("+(page*64)+"))")
                    } catch(e:SQLiteFullException) {
                        exhausted=true
                        throw e
                    }
                }
            }
            check(exhausted && attempt.isFailure) {"Expected SQLITE_FULL, got "+attempt.exceptionOrNull()}
        } finally {db.close()}

        open().withDatabase {reopened->
            val journal=reopened.journal()
            reopened.openHelper.writableDatabase.query("PRAGMA quick_check").use {
                check(it.moveToFirst() && it.getString(0)=="ok" && !it.moveToNext())
            }
            check(reopened.exportAll().sheets==before.sheets)
            check(journal.ledger().balances==initial && journal.draft()==row && journal.history(row.document).isEmpty())
            check(journal.commit(row))
        }
        open().withDatabase {verified->
            val journal=verified.journal()
            check(!journal.commit(row))
            check(journal.draft()==null && journal.ledger().balances==expected)
            check(journal.history(row.document).single().fee==475L)
            check(verified.exportAll().table("Movement").rows.size==3)
        }
    } finally {context.deleteDatabase(name)}
    Unit
}
