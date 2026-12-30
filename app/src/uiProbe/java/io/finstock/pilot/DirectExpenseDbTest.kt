package io.finstock.pilot

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DirectExpenseDbTest {
    @Test fun noDoubleDeductionAfterPaymentOrRestore()=runBlocking {
        fun fresh()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        fresh().withDatabase { db->
            val day="2026-07-14"
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0])
            db.tradeDao().saveParty(Party("client","Клиент",supplier=false,customer=true))
            db.tradeDao().saveParty(Party("supplier","Исполнитель"))
            val sales=Sales(db)
            val deal=Deal("d","client",day,service="Установка",direct=20000)
            sales.create(deal,listOf(Sold("d","work","1","1200","услуга")))
            sales.deliver(Handover("done","d",day),emptyMap())
            sales.receipt("client",SettlementInput("",day,120000,"card"),mapOf("d" to 120000L))
            val spend=Draft(kind=0,wallet="card",day=day,business=true,amount="200",label="Помощник")
            j.commit(spend)
            val row=j.ledger().live.single {it.amount<0}
            val target=db.salesState().costTargets().single()
            val before=db.exportAll()
            suspend fun net()=db.analytics().report(day,day,methods.first()).net
            check(net()==80000L)
            check(runCatching {db.reconcileExpense(target,row,"client",false)}.isFailure)
            check(runCatching {db.reconcileExpense(target,row.copy(amount=-10000),"supplier",false)}.isFailure)
            check(db.exportAll()==before)
            db.reconcileExpense(target,row,"supplier",false)
            check(net()==100000L && j.ledger().balances.getValue("card")==1100000L)
            check(runCatching {db.reconcileExpense(target,row,"supplier",false)}.isFailure)
            val fixed=db.exportAll()
            val invalid=fixed.copy(sheets=fixed.sheets.map {t->
                if(t.name!="Deal") t else t.copy(rows=t.rows.map {r->r.toMutableList().apply {set(t.columns.indexOf("direct"),"10000")}})
            })
            check(runCatching {db.inspect(invalid)}.exceptionOrNull() is ImportIssue)
            check(db.exportAll()==fixed)
            fresh().withDatabase {other->
                other.replace(other.inspect(Exchange.read(Exchange.write(fixed))))
                check(other.analytics().report(day,day,methods.first()).net==100000L)
            }
            db.reconcileExpense(db.salesState().costTargets().single(),row,"supplier",true)
            check(db.exportAll()==before && net()==80000L)
        }
    }
}
