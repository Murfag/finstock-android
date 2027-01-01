package io.finstock.pilot

import android.content.Context
import androidx.room.Room

// Shared by Robolectric and the Android instrumentation APK. No working profile.
internal suspend fun trialSheets(context:Context):Map<String,Snapshot> {
    val db=Room.inMemoryDatabaseBuilder(context,PilotDb::class.java).build()
    try {
        val options=Cutover("2026-12-30",2026,"Склад","Europe/Moscow",emptyMap())
        val initial=db.exportAll()
        val preview=db.migrate(context,financeLoanSample,true,options)
        val choices=preview.archive.filter {it.type==LOAN_REVIEW}.map {it.line}.toSet()
        val finance=db.migrate(context,financeLoanSample,true,options.copy(loans=choices))
        val accounts=MigrationForm().apply {
            pm=true
            result=finance
            compareBalance("11","9699,75")
            checkLoan("loan-out","300")
        }.trialReport()
        check(db.exportAll().sheets==initial.sheets)
        db.journal().setup(Profile(),legacyWallets[0])
        val before=db.exportAll()
        val source="ПНД Белая\n13см45мк 300р/кг 4кг(190м);4кг(185,5м);3,25кг"+
            "\n31.12.2025\n13см45мк 2,75кг (12шт.25см;8шт.30см)\n1.1.2026\n13см45мк 1кг (10шт.25см)"+
            "\n0,25кг+0,25кг\n31.12.2026\n13см45мк 1кг (10шт.25см)"
        val proposal=db.migrate(context,source,false,options)
        check(proposal.massChoices==setOf(7))
        val routes=MigrationForm().apply {raw=source;day=dateLabel(options.day);year="2026";result=proposal}
        routes.setRollPlace(2,1,"Дом")
        routes.edits=mapOf(1 to "ПВД Белая")
        val moved=db.migrate(context,source,false,routes.options())
        routes.result=moved
        routes.retry=false
        check(routes.changedPlacements.keys==setOf(2) && !routes.canApprove())
        check(moved.counts.getValue(2).rollWarehouses==listOf("Склад","Дом","Склад"))
        routes.keepPlacement(moved,2)
        check(routes.changedPlacements.isEmpty() && !routes.approved)
        check(db.exportAll().sheets==before.sheets)
        val approved=options.copy(confirmedMass=proposal.massReadings)
        val changed=db.migrate(context,source,false,approved.copy(edits=mapOf(6 to "13см50мк 1кг (10шт.25см)")))
        check(changed.archive.single {it.line==7}.type==REVIEW && changed.massReadings.getValue(7).gauge=="50")
        check(changed.archive.none {it.type==MASS_ARCHIVE})
        val notebook=db.migrate(context,source,false,approved)
        check(notebook.archive.single {it.type==MASS_ARCHIVE}.line==7)
        val rolls=MigrationForm().apply {
            result=notebook
            countLine(2,notebook.counts.getValue(2),"4;4;3,25")
        }.trialReport()
        val stock=rolls.table("Наличие")
        check(stock.rows.single().subList(4,6)==listOf("300.00","кг"))
        check(Exchange.reportNumber(stock,4,"300.00")=="300.00")
        check(Exchange.reportNumber(stock,3,"300.00")==null)
        val usage=rolls.table(FILM_USAGE)
        check(usage.rows.map {it[0]}==listOf("2025-12","2026-01"))
        check(usage.rows.all {it[1]=="13" && it[2]=="45"})
        val january=usage.rows.last()
        check(january.drop(3).map {requireNotNull(it).toBigDecimal().stripTrailingZeros().toPlainString()}==
            listOf("1.5","1","0.5","2","10","2.5"))
        check(rolls.table("Выпуск неизвестен").rows.all {it.takeLast(2)==listOf("13","45")})
        Exchange.checkReport(Exchange.write(rolls,true),rolls)
        check(db.exportAll().sheets==before.sheets)
        return mapOf("trial-accounts.xlsx" to accounts,"trial-rolls.xlsx" to rolls)
    } finally {
        db.close()
    }
}

internal val financeLoanSample="""{"version":2,
            "accounts":[{"id":11,"name":"Дом","active":1,"currencyId":1,"balance":"10000.0"}],
            "currencies":[{"id":1,"shortName":"руб.","point":0}],
            "categories":[],"transfers":[],
            "arrears":[{"id":"out","available":1,"accountId":11,"name":"Выданный"},
                {"id":"in","available":1,"accountId":11,"name":"Полученный"}],
            "transactions":[
                {"id":"a","available":1,"source":2,"type":2,"sum":"500","date":"1704067200000","accountId":11},
                {"id":"b","available":1,"source":3,"type":1,"sum":"200","date":"1704067300000","accountId":11},
                {"id":"c","available":1,"source":2,"type":1,"sum":"700","date":"1704067400000","accountId":11},
                {"id":"d","available":1,"source":3,"type":2,"sum":"700","date":"1704153900000","accountId":11}],
            "arrear_transaction_relations":[
                {"id":1,"arrearId":"out","transactionId":"a"},
                {"id":2,"arrearId":"out","transactionId":"b"},
                {"id":3,"arrearId":"in","transactionId":"c"},
                {"id":4,"arrearId":"in","transactionId":"d"}]}"""
