package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import java.io.File

// Offline 4.1.3 export. Expense 123, borrow 500, increase by 100 and repay 200.
internal suspend fun verifyIncreasedLoan(context:Context) {
    val raw=File(context.cacheDir,"increase.data").inputStream().use {it.bounded(65536)}.decodeToString()
    val moves=readPm(raw).filter {it.section=="transactions"}
    check(moves.size==4 && moves.associate {it["source"] to it.minor("sum")}==
        mapOf("0" to 12300L,"2" to 50000L,"4" to 10000L,"3" to 20000L))
    val day=moves.maxOf {it.time()}.atZone(java.time.ZoneId.of("Europe/Moscow")).toLocalDate()
    val options=Cutover(day.toString(),day.year,"Склад","Europe/Moscow",emptyMap())
    Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
        val empty=db.exportAll()
        val preview=db.migrate(context,raw,true,options)
        check(preview.statements.single().closing==-12300L && preview.loans.isEmpty())
        val choice=options.copy(loans=setOf(preview.archive.single {it.type==LOAN_REVIEW}.line))
        val trial=db.migrate(context,raw,true,choice)
        check(trial.statements.single().closing==27700L && trial.loans.single().signed==-40000L)
        check(db.exportAll()==empty)
        db.replace(trial.trial)
        val copy=db.exportAll()
        check(db.migrate(context,raw,true,choice).trial.same && db.exportAll()==copy)
        db.replace(db.inspect(empty))
        check(db.exportAll()==empty)
        db.replace(db.inspect(Exchange.read(Exchange.write(copy))))
        val ledger=db.journal().ledger()
        check(ledger.balances.values.sorted()==listOf(-40000L,27700L) && db.exportAll()==copy)
        check(ledger.live.single {it.revision.kind!=2}.amount==-12300L)
    }
}

// M00, 4.1.3. Only the local synthetic export with two RUB wallets.
internal suspend fun verifyFinanceTransfer(context:Context) {
    val raw=File(context.cacheDir,"multi.data").inputStream().use {it.bounded(65536)}.decodeToString()
    val rows=readPm(raw)
    val moves=rows.filter {it.section=="transactions"}
    val link=rows.single {it.section=="transfers"}
    val debit=moves.single {it["id"]==link["transactionIdFrom"]}
    val credit=moves.single {it["id"]==link["transactionIdTo"]}
    check(debit.kind()==0 && credit.kind()==1 && debit["accountId"]!=credit["accountId"])
    check(moves.map {it.minor("sum")}.sorted()==listOf(3500L,3500L,15000L,50500L))
    val day=moves.map {it.time().atZone(java.time.ZoneId.of("Europe/Moscow")).toLocalDate()}.distinct().single()
    val opts=Cutover(day.toString(),day.year,"Склад","Europe/Moscow",emptyMap())
    Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build().withDatabase {db->
        val empty=db.exportAll()
        val preview=db.migrate(context,raw,true,opts)
        check(preview.statements.map {it.closing}.sorted()==listOf(3500L,32000L))
        check(preview.statements.all {it.skipped.isEmpty() && it.opening==0L && it.currency=="RUB"})
        check(empty==db.exportAll())
        db.replace(preview.trial)
        val expected=mapOf("pm-"+debit["accountId"] to 32000L,"pm-"+credit["accountId"] to 3500L)
        val ledger=db.journal().ledger()
        check(ledger.balances==expected)
        check(ledger.live.map {it.revision.kind}.sorted()==listOf(0,1,2))
        val snapshot=db.exportAll()
        check(db.migrate(context,raw,true,opts).trial.same && db.exportAll()==snapshot)
        db.replace(db.inspect(empty))
        check(db.exportAll()==empty)
        db.replace(db.inspect(Exchange.read(Exchange.write(snapshot))))
        check(db.journal().ledger().balances==expected && db.exportAll()==snapshot)
    }
}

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
