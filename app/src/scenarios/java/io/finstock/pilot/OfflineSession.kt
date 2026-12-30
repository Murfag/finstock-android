package io.finstock.pilot

import android.content.Context
import androidx.room.Room

// Four separate instrumentation processes on an offline emulator. Use business
// dates rather than changing the OS clock, credentials or scheduler state.
internal suspend fun offlineSession(ctx:Context,token:String,step:String) {
    require(token.matches(Regex("[a-f0-9]{32}")))
    val dbName="offline-test-"+token+".db"
    check(ctx.getDatabasePath(dbName).exists()==(step!="dayStart"))
    val day="2026-03-31"
    val next="2026-04-01"
    val transfer=Draft(action="trial-transfer",day=day,kind=2,wallet="card",target="cash",
        business=true,amount="1000",fee="5")
    val expense=Draft(action="trial-cost",day=day,kind=0,wallet="cash",business=true,
        amount="125,50",label="Расходники",title="Лента")
    val income=Draft(action="trial-income",day=day,kind=1,wallet="card",amount="2000",label="Доход")
    val later=Draft(action="trial-next",day=next,kind=0,wallet="card",amount="150",label="Покупка")
    Room.databaseBuilder(ctx,PilotDb::class.java,dbName).build().withDatabase { db->
        val journal=db.journal()
        when(step) {
            "dayStart"->{
                journal.setup(Profile(),Wallet("card","Карта","RUB",1000000L,day),Wallet("cash","Наличные","RUB",10000L,day))
                check(journal.commit(transfer))
                journal.saveDraft(expense)
            }
            "dayClose"->{
                check(journal.draft()==expense && !journal.commit(transfer))
                check(journal.ledger().balances==mapOf("card" to 899500L,"cash" to 110000L))
                check(journal.commit(expense) && journal.draft()==null)
                check(journal.commit(income))
                val a=db.analytics()
                check(a.book.balances==mapOf("card" to 1099500L,"cash" to 97450L))
                val period=a.report(day,day,methods.first())
                check(period.net== -13050L && period.personal==186950L)
                journal.saveDraft(later)
            }
            "dayCorrect"->{
                check(journal.draft()==later && journal.commit(later))
                val original=journal.history(expense.document).single()
                check(journal.commit(original.edit().copy(amount="120,50",note="Уточнение чека")))
            }
            "dayCheck"->{
                val a=db.analytics()
                check(a.book.draft==null && a.book.live.size==4)
                check(journal.history(expense.document).map {it.amount}==listOf(-12050L,-12550L))
                val march=a.report(day,day,methods.first())
                check(march.net== -12550L && march.personal==187450L)
                val april=a.report(next,next,methods.first())
                check(april.net==0L && april.personal==0L)
                check(a.book.balances==mapOf("card" to 1084500L,"cash" to 97950L))
                val balances=a.book.walletPeriods(next..next).associateBy {it.wallet.id}
                check(balances.getValue("cash").start.quantity==97950L)
                check(balances.getValue("card").start.quantity==1099500L)
                check(balances.getValue("card").changes().single().value== -15000L)
                check(Exchange.read(Exchange.write(db.exportAll())).sheets==db.exportAll().sheets)
            }
            else->error("Unexpected offline session")
        }
    }
    if(step=="dayCheck") check(ctx.deleteDatabase(dbName))
}
