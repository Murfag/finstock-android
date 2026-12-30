package io.finstock.pilot

import androidx.room.Room
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TransferDbTest {
    @Test fun transferAllAndRollback()=runBlocking {
        fun open()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        val db=open()
        val target=open()
        try {
            val j=db.journal()
            j.setup(Profile(),legacyWallets[0],legacyWallets[1])
            db.catalogDao().seed()
            db.tradeDao().saveParty(Party("client","=1+2",note="Тест & <кириллица>\n00045",customer=true))
            val d=Deal("d","client","2026-03-01",service="Работа")
            val sales=Sales(db)
            sales.create(d,listOf(Sold("d","service","1","2500","услуга")))
            sales.deliver(Handover("done","d",d.day),emptyMap())
            sales.receipt("client",SettlementInput("",d.day,250000,"card"),mapOf("d" to 250000L))
            val snapshot=db.exportAll()
            val bytes=Exchange.write(snapshot)
            System.getenv("FINSTOCK_TEST_XLSX")?.let {java.io.File(it).writeBytes(bytes)}
            check(Exchange.read(bytes)==snapshot)
            val code=JournalBackup.recoveryCode()
            val cipher=FullBackup.seal(snapshot,code)
            check(runCatching {FullBackup.open(cipher,JournalBackup.recoveryCode())}.isFailure)
            val restored=FullBackup.open(cipher,code)
            cipher[cipher.lastIndex]=(cipher.last()+1).toByte()
            check(runCatching {FullBackup.open(cipher,code)}.isFailure)
            val empty=target.exportAll()
            val trial=target.inspect(restored)
            check(!trial.same && target.exportAll()==empty)
            target.replace(trial)
            check(target.exportAll()==snapshot)
            check(target.analytics().report(d.day,d.day,methods.first()).net==250000L)
            val twice=target.inspect(restored)
            check(twice.same)
            target.replace(twice)
            check(target.exportAll()==snapshot)
            val broken=snapshot.copy(sheets=snapshot.sheets.map {if(it.name=="Wallet") it.copy(rows=emptyList()) else it})
            check(runCatching {target.inspect(broken)}.isFailure)
            check(target.exportAll()==snapshot)
            target.tradeDao().saveParty(Party("other","Новый"))
            check(runCatching {target.replace(twice)}.isFailure)
        } finally {db.close();target.close()}
    }
    @Test fun brokenTransferAndCrossSheetConflicts()=runBlocking {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build().withDatabase { db->
            val journal=db.journal()
            journal.setup(Profile(),Wallet("one","Один","RUB",100000L,"2026-01-01"),Wallet("two","Два","RUB",0,"2026-01-01"))
            journal.commit(Draft(wallet="one",target="two",amount="100",day="2026-03-01",kind=2))
            val original=db.exportAll()
            val invalid=original.copy(sheets=original.sheets.map {sheet->
                if(sheet.name!="Movement") sheet else sheet.copy(rows=sheet.rows.map {row->
                    if(row[sheet.columns.indexOf("leg")]!="1") row else row.toMutableList().apply {set(sheet.columns.indexOf("amount"),"9900")}
                })
            })
            check(runCatching {db.inspect(invalid)}.exceptionOrNull() is ImportIssue)
            check(original==db.exportAll())
            journal.changeWallet("two","Второй",false)
            check(db.inspect(original).differences.any {"Второй → Два" in it})
        }
    }
}
