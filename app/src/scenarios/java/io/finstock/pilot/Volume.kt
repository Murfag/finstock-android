package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import java.time.LocalDate
import java.util.UUID

/** Test APK and Robolectric only. Generate a private, disposable journal over 600 or 1800 days. */
suspend fun volumeProbe(ctx:Context,days:Int=600,windows:(String)->Unit={}):String {
    require(days==600 || days==1800)
    val balance=1000000L+days*250L
    val name="bench-"+UUID.randomUUID()+".db"
    fun open()=Room.databaseBuilder(ctx,PilotDb::class.java,name).build()
    val start=LocalDate.of(2025,1,1)
    val end=start.plusDays(days-1L)
    val first=start.toString()
    val last=end.toString()
    val recent=end.minusDays(29).toString()
    val timing=mutableListOf<Long>()
    var mark=0L
    fun lap() {
        val now=System.nanoTime()
        timing+=(now-mark)/1000000L
        mark=now
    }
    try {
        open().withDatabase { db->
            db.journal().setup(Profile(),Wallet("card","Тест","RUB",1000000L,first,true))
            db.withTransaction {
                val sql=db.openHelper.writableDatabase
                // Each day has six different 1.25 RUB costs and one 10 RUB receipt.
                sql.execSQL("""WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM n WHERE i<${days*7-1})
                    INSERT INTO Document(id,profile) SELECT 'd'||i,1 FROM n""")
                sql.execSQL("""INSERT INTO Revision(action,document,version,day,kind,label,business,voided,source,recorded)
                    SELECT id,id,1,date('2025-01-01','+'||((rowid-1)/7)||' days'),
                        CASE WHEN rowid%7=0 THEN 1 ELSE 0 END,'Категория '||(rowid%7),1,0,'Тест',rowid
                    FROM Document ORDER BY rowid""")
                sql.execSQL("""INSERT INTO Movement(action,leg,wallet,amount)
                    SELECT action,0,'card',CASE WHEN kind=1 THEN 1000 ELSE -125 END FROM Revision""")
            }
        }
        mark=System.nanoTime()
        val snapshot=open().withDatabase {db->
            val model=db.analytics()
            lap()
            val full=model.comparison(first,last,methods.first()).chosen
            check(full.common.size==days*6 && full.common.sumKnown()==days*750L)
            check(model.book.balances.getValue("card")==balance)
            lap()
            val period=model.comparison(recent,last,methods.first()).chosen
            check(period.common.size==180 && period.common.sumKnown()==22500L)
            val one=model.book.walletPeriods(recent..last).single()
            check(one.start.quantity==balance-7500L && one.end.quantity==balance)
            lap()
            val grouped=groupCash(listOf(one),"День")
            check(grouped.getValue(0).size==30 && grouped.getValue(1).size==30)
            val day=grouped.getValue(0).single {it.first==last}.second
            check(day.size==6 && day.sumKnown()==750L)
            check(day.all {it.document in model.sales.cash})
            lap()
            val file=db.exportAll()
            if(days==1800) check(file.sheets.sumOf {it.columns.size*it.rows.size}>250000)
            val bytes=Exchange.write(file)
            check(Exchange.read(bytes)==file)
            lap()
            windows(compareBoundaries(model.book,start,days))
            val audit=model.book.checkPeriods(first,last)
            check(audit.windows==12 && audit.total==days*7 && audit.sampled==588 && audit.detailRows==588)
            file
        }
        open().withDatabase {db->
            val check=db.analytics()
            check(check.report(recent,last,methods.first()).common.sumKnown()==22500L)
            check(db.exportAll().sheets==snapshot.sheets)
            if(days==600) {
                val local=db.checkProfile(ctx,first,last,methods.first())
                check(local.operations==4200 && local.detailRows==4201)
                check(local.rows==snapshot.size() && local.cells==snapshot.sheets.sumOf {it.columns.size*it.rows.size})
                check(db.exportAll().sheets==snapshot.sheets)
            }
        }
        return timing.joinToString(",")
    } finally {
        ctx.deleteDatabase(name)
    }
}

// Preserve the original strategy as an independent test-only reference.
internal fun Ledger.replayedPeriods(range:ClosedRange<String>,lines:List<CashLine>):List<WalletPeriod> {
    val before=Valuation(wallets,live.filter {it.revision.day<range.start}).state
    val after=if(live.none {it.revision.day>range.endInclusive}) valuation.state
        else Valuation(wallets,live.filter {it.revision.day<=range.endInclusive}).state
    val byId=lines.groupBy {it.wallet.id}
    return wallets.filter {it.since<=range.endInclusive}.map {w->
        WalletPeriod(w,range.endInclusive,before.getValue(w.id),after.getValue(w.id),byId[w.id].orEmpty())
    }
}

// Both paths start with a loaded ledger and identical display rows. Alternate
// execution order and compare every period, including the opening RUB basis.
private fun compareBoundaries(book:Ledger,start:LocalDate,days:Int):String {
    var full=0L
    var indexed=0L
    check(book.orderedDays)
    for(i in 1..12) {
        val last=start.plusDays((i*days/13).toLong())
        val range=last.minusDays(6).toString()..last.toString()
        val lines=book.cashLines(range)
        check(lines.size==49 && book.inPeriod(range)==book.live.filter {it.revision.day in range})
        fun replay():List<WalletPeriod> {
            val begin=System.nanoTime()
            val result=book.replayedPeriods(range,lines)
            full+=System.nanoTime()-begin
            return result
        }
        fun lookUp():List<WalletPeriod> {
            val begin=System.nanoTime()
            val result=book.walletPeriods(range,lines)
            indexed+=System.nanoTime()-begin
            return result
        }
        if(i%2==0) check(replay()==lookUp()) else check(lookUp()==replay())
    }
    return (full/1000).toString()+","+(indexed/1000)
}
