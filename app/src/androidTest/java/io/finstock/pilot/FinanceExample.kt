package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import java.io.File

// Recreate the offline one-expense fixture documented in M00 without shipping
// a third-party export. No changes to the installed profile or source file.
internal suspend fun verifyFinanceExample(context:Context) {
    val raw=File(context.cacheDir,"finance413.data").inputStream().use {it.bounded(65536)}.decodeToString()
    val rows=readPm(raw)
    check(rows.count {it.section=="accounts"}==1 && rows.count {it.section=="transactions"}==1)
    val tx=rows.single {it.section=="transactions"}
    check(tx.kind()==0 && tx.minor("sum")==12300L && tx["available"]=="1")
    val date=tx.time().atZone(java.time.ZoneId.of("Europe/Moscow")).toLocalDate()
    val opts=Cutover(date.toString(),date.year,"Склад","Europe/Moscow",emptyMap())
    Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
        val empty=db.exportAll()
        val preview=db.migrate(context,raw,true,opts)
        val account=preview.statements.single()
        check(account.posted==1 && account.skipped.isEmpty() && account.currency=="RUB")
        check(account.opening==0L && account.matches("−123,00"))
        check(empty==db.exportAll())
        db.replace(preview.trial)
        val actual=db.journal().ledger()
        check(actual.balances==mapOf("pm-"+tx["accountId"] to -12300L))
        check(actual.live.single().revision.day==date.toString())
        check(Directory(actual.categories).path("pm-"+tx["categoryId"])=="Другое")
        val copy=db.exportAll()
        check(Exchange.read(Exchange.write(copy))==copy)
        val comparison=compareFinanceSource(db.sourceDao().rows(),raw)
        check(comparison.matched==rows.size && comparison.changed.isEmpty())
        check(db.migrate(context,raw,true,opts).trial.same && db.exportAll()==copy)
        db.replace(db.inspect(empty))
        check(db.exportAll()==empty)
    }
}
