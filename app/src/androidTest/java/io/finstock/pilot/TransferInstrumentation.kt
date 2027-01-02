package io.finstock.pilot

import android.app.Activity
import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.runBlocking
import java.io.File

/** Supply fake mail transport only inside this instrumentation process. */
class QueueProbeApplication : PilotApplication() {
    @Volatile internal var transport:MailSession?=null
    internal override fun connectMail(sender:String):MailSession {
        check(sender=="user@example.invalid")
        check(getSystemService(android.net.ConnectivityManager::class.java).activeNetwork!=null)
        return checkNotNull(transport)
    }
}

/** Only in the test APK. Never open or clear a user's existing journal. */
class TransferInstrumentation : Instrumentation() {
    override fun newApplication(cl:ClassLoader,name:String,context:android.content.Context):android.app.Application =
        Instrumentation.newApplication(QueueProbeApplication::class.java,context)

    private var route=""
    private var dayToken=""
    private var volume=false
    private var stageCrash = false
    private var noticeTest = false
    private var denied = false
    override fun onCreate(arguments: Bundle?) {
        route=arguments?.getString("mode").orEmpty()
        dayToken=arguments?.getString("dayToken").orEmpty()
        volume=route=="volume"
        denied = arguments?.getString("mode") == "denied"
        noticeTest = arguments?.getString("mode") == "notice"
        stageCrash = arguments?.getString("mode") == "interrupt"
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val success = runCatching {
            val ctx = targetContext
            check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk", true)
                    || Build.PRODUCT.contains("sdk"))
            val db = (ctx.applicationContext as PilotApplication).db
            val dao = db.journal()
            val file = File(ctx.filesDir, "transfer.fsb")
            val keyFile = File(ctx.filesDir, "test-recovery.txt")
            val example = listOf(
                Entry("expense", "2026-12-29", "Пример", -12550, 0, 0),
                Entry("income", "2026-12-30", "Доход", 50000, 0, 1),
                Entry("exchange", "2026-12-30", "Карта → Наличные", -83000, 1000, 2)
            )
            runBlocking {
                if(route=="weeklyReplace") {
                    val trial=File(ctx.cacheDir,uid())
                    check(trial.mkdir())
                    val weekly=File(trial,"weekly.fsb")
                    try {
                        val original=byteArrayOf(1,2,3)
                        val next=byteArrayOf(4,5,6)
                        saveWeekly(weekly,original)
                        check(runCatching {saveWeekly(weekly,next) {out,_->out.write(byteArrayOf(9,9,9))}}.isFailure)
                        check(weekly.readBytes().contentEquals(original))
                        saveWeekly(weekly,next)
                        check(weekly.readBytes().contentEquals(next) && trial.listFiles()!!.size==1)
                        result.putString("weeklyReplace","verified")
                    } finally {
                        weekly.delete()
                        trial.delete()
                    }
                    return@runBlocking
                }
                if(route=="financeIncrease") {
                    verifyIncreasedLoan(ctx)
                    result.putString("financeIncrease","verified")
                    return@runBlocking
                }
                if(route=="financeTransfer") {
                    verifyFinanceTransfer(ctx)
                    result.putString("financeTransfer","verified")
                    return@runBlocking
                }
                if(route=="finance413") {
                    verifyFinanceExample(ctx)
                    result.putString("finance413","verified")
                    return@runBlocking
                }
                if(route=="editorCopy") {
                    verifyEditorCopy(ctx)
                    result.putString("editorCopy","verified")
                    return@runBlocking
                }
                if(route=="monthlyProfit") {
                    monthlyProfitExample(ctx)
                    result.putString("monthlyProfit","verified")
                    return@runBlocking
                }
                if(route in listOf("dayStart","dayClose","dayCorrect","dayCheck")) {
                    val network=ctx.getSystemService(android.net.ConnectivityManager::class.java)
                    check(network.activeNetwork==null)
                    offlineSession(ctx,dayToken,route)
                    check(network.activeNetwork==null)
                    result.putString("offline",route)
                    return@runBlocking
                }
                if(route=="beforeNotebook" || route=="afterNotebook") {
                    check(Build.VERSION.SDK_INT==34)
                    check(db.workshopDao().finished().any {it.batch=="extra1"})
                    check(db.sourceDao().rows().isEmpty())
                    val snapshot=db.exportAll()
                    // Test APK only. Compare every table across process termination.
                    val sample=File(ctx.cacheDir,"qa-notebook-before.xlsx")
                    if(route=="beforeNotebook") {
                        sample.writeBytes(Exchange.write(snapshot))
                    } else {
                        check(Exchange.read(sample.readBytes()).sheets==snapshot.sheets)
                        check(sample.delete())
                    }
                    result.putString("inventory",route)
                    return@runBlocking
                }
                if(route=="prepareWorkshop" || route=="verifyWorkshop") {
                    check(Build.VERSION.SDK_INT==34 && db.salesDao().deals().isNotEmpty())
                    val cat=db.catalogDao()
                    val stock=db.stockDao()
                    val day=java.time.LocalDate.now().toString()
                    if(route=="prepareWorkshop") {
                        db.withTransaction {
                            for(id in listOf("qa-part","qa-made"))
                                cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
                            stock.savePlace(Place("qa-floor","Дополнительный цех"))
                            stock.receive("qa-base","qa-part","qa-floor",day,"",START_STOCK,listOf(Intake("2",1000)))
                            val rules=listOf(Rule(role=STAGE,name="Сборка"),
                                Rule(role=INPUT,name="Сырьё",unit="шт",variant="qa-part",formula="2"),
                                Rule(role=OUTPUT,name="Изделие",unit="шт",variant="qa-made",formula="1"))
                            db.recipeDao().save(ProcessPlan(Recipe("qa-plan",0,"Проверка доплаты"),rules),
                                stock.snapshot(cat.catalog()),"qa-floor","1",false)
                            Workshop(db).start(Production("extra1","qa-plan",1,"1","qa-floor","qa-floor"))
                        }
                    } else {
                        val finished=db.workshopDao().finished().single {it.batch=="extra1"}
                        check(!finished.totalLoss && finished.direct==0L)
                        val output=stock.snapshot(cat.catalog()).active().single {it.item.place=="qa-floor"}
                        check(output.item.variant=="qa-made" && output.remainingCost==1750L)
                        check(db.workshopDao().data().outputs.single {it.action==finished.id}.direct==750L)
                    }
                    return@runBlocking
                }
                if(route=="prepareOrder" || route=="verifyOrder") {
                    check(Build.VERSION.SDK_INT==34 && dao.snapshot()==example)
                    val day=java.time.LocalDate.now().toString()
                    val stock=db.stockDao()
                    if(route=="prepareOrder") {
                        check(stock.items().isEmpty() && db.tradeDao().parties().isEmpty())
                        db.withTransaction {
                            seedOrder(db,day)
                        }
                        result.putString("routeDay",dateLabel(day))
                    } else {
                        val state=db.salesState()
                        val b=state.shop.batches.single()
                        check(b.orderRef==state.data.orders.single().id && b.qty=="16" && b.state==PAUSED)
                        check(state.shop.plans.single {it.role==INPUT}.need=="32")
                        check(state.stock.active().map {it.quantity.label()}==listOf("4","50"))
                        val recipes=db.recipeDao().versions()
                        val copy=recipes.single {it.draft}
                        check(recipes.single {!it.draft}.id==b.recipe && b.version==1)
                        check(copy.id!=b.recipe && copy.name=="Сборка набора · копия")
                        check(db.recipeDao().rules(copy.id,0).size==3)
                        finishOrder(db,b,state.data.orders.single().day)
                    }
                    return@runBlocking
                }
                if(volume) {
                    result.putString("dealWindows",dealPeriodProbe())
                    result.putString("volume",volumeProbe(ctx) {result.putString("shortWindows",it)})
                    result.putString("extended",volumeProbe(ctx,1800) {result.putString("longWindows",it)})
                    return@runBlocking
                }
                if(denied) {
                    result.putString("phase","journal")
                    check(Build.VERSION.SDK_INT==36 && dao.snapshot()==example)
                    result.putString("phase","permission")
                    check(ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_DENIED)
                    result.putString("phase","future")
                    val rows=db.salesDao().notices().filterNot {it.closed}
                    check(rows.single {it.deal=="qa-next"}.epoch()>System.currentTimeMillis())
                    result.putString("phase","past")
                    check(rows.single {it.deal=="qa-due"}.epoch()<System.currentTimeMillis())
                    result.putString("phase","tray")
                    check(ctx.getSystemService(android.app.NotificationManager::class.java).activeNotifications.isEmpty())
                    result.putString("phase","deals")
                    check(db.salesState().data.deals.map {it.id}.toSet()==setOf("qa-next","qa-due"))
                    return@runBlocking
                }
                if(noticeTest) {
                    check(Build.VERSION.SDK_INT==36 && dao.snapshot()==example && db.salesDao().deals().isEmpty())
                    val service=Sales(db)
                    val day=java.time.LocalDate.now().toString()
                    db.tradeDao().saveParty(Party("qa-client","Тестовый клиент",customer=true))
                    service.create(Deal("qa-due","qa-client",day,note="Проверка уведомления",service="Проверка"),
                        listOf(Sold("qa-due","work","1","1234","услуга")))
                    val n=DueNotice("qa-due",java.time.LocalDateTime.now().minusMinutes(1).toString(),"Только после PIN")
                    service.setNotice(n)
                    schedule(ctx,n)
                    val manager=ctx.getSystemService(android.app.NotificationManager::class.java)
                    val posted=kotlinx.coroutines.withTimeout(35000) {
                        var active=manager.activeNotifications.firstOrNull {it.tag==n.deal}
                        while(active==null) {
                            kotlinx.coroutines.delay(500)
                            active=manager.activeNotifications.firstOrNull {it.tag==n.deal}
                        }
                        requireNotNull(active).notification
                    }
                    check(posted.visibility==android.app.Notification.VISIBILITY_SECRET)
                    check(posted.contentIntent?.creatorPackage==ctx.packageName && posted.contentIntent.isImmutable)
                    check(posted.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()==
                        "Откройте приложение, чтобы проверить напоминание")
                    service.create(Deal("qa-next","qa-client",day,service="После перезапуска"),
                        listOf(Sold("qa-next","work","1","1200","услуга")))
                    val later=DueNotice("qa-next",java.time.LocalDateTime.now().plusDays(1).toString(),"После перезапуска")
                    service.setNotice(later)
                    schedule(ctx,later)
                    check(dao.snapshot()==example)
                    return@runBlocking
                }
                if (!stageCrash) {
                    quotaRecovery(ctx)
                    result.putString("quota","reopened-once")
                    acceptance(ctx,true)
                    for((name,book) in trialSheets(ctx)) {
                        val bytes=Exchange.write(book,true)
                        Exchange.checkReport(bytes,book)
                        File(ctx.cacheDir,name).writeBytes(bytes)
                    }
                    result.putString("trialBooks","verified")
                    val isolated=Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build()
                    try {
                        val journal=isolated.journal()
                        journal.setup(Profile(),legacyWallets[0].copy(opening=2000000),legacyWallets[1])
                        journal.commit(Draft(kind=0,wallet="card",amount="6000",label="Материалы",business=true))
                        journal.commit(Draft(kind=0,wallet="card",amount="800",label="Продукты",tags="Дом,Семья"))
                        val ledger=journal.ledger()
                        check(ledger.balances["card"]==1320000L && ledger.categories.size==2)
                        check(totals(ledger.wallets,MoneyFilter(business=false,tags="Дом,Семья").select(ledger))["RUB"]==CashSummary(0,80000))
                        val fx=Draft(kind=2,wallet="card",target="cash",amount="8300",rate="83",fee="15")
                        check(journal.commit(fx) && !journal.commit(fx))
                        val spend=Draft(kind=0,wallet="cash",amount="10",label="Билет")
                        journal.commit(spend)
                        check(journal.ledger().valuation.costs[spend.document]?.rub==83000L)
                        check(journal.ledger().balances["card"]==488500L)
                        check(journal.ledger().impact(journal.history(fx.document).first().edit(),true).size==1)
                        val catalog=isolated.catalogDao()
                        catalog.seed()
                        catalog.seed()
                        val products=catalog.catalog()
                        check(products.latest.size==9)
                        val film=products.latest.first { it.id=="film" }
                        val draft=products.template(film).resolve(mapOf("material" to "ПВД","width" to "23,5","gauge" to "80"),products.units)
                        check(draft["width"]=="23,5")
                        val foil=Variant("v","film",1,"Полимер","295","кг")
                        catalog.createVariant(foil,draft)
                        val stock=isolated.stockDao()
                        stock.savePlace(Place("store","Склад"))
                        val weights=listOf("5","5","5","5","5.2","4.6").map { Intake(it) }
                        val rolls=stock.receive("rolls",foil.id,"store",fx.day,"",START_STOCK,weights)
                        val known=stock.snapshot(catalog.catalog())
                        check(rolls.distinct().size==6 && known.quote(foil,known.active()).second==879100L)
                        stock.issue("dispatch","store",fx.day,SHIP,mapOf(rolls.first() to "5"))
                        check(stock.snapshot(catalog.catalog()).active().size==5)
                        val goal=Goal("g","Цель",fx.day.take(7),"USD",20000)
                        journal.saveGoal(goal)
                        journal.contribute("entry",goal.id,"",0,fx.document)
                        val saved=journal.ledger()
                        check(saved.plans.progress(goal,saved).single().second==10000L && saved.live.size==4)
                        val full=isolated.exportAll()
                        val workbook=Exchange.write(full)
                        check(Exchange.read(workbook)==full)
                        val key=JournalBackup.recoveryCode()
                        val copy=FullBackup.seal(full,key)
                        val clean=Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build()
                        try {
                            val preview=clean.inspectFile(ctx,FullBackup.open(copy,key))
                            check(clean.journal().profile()==null)
                            check(clean.restoreAfterCheck(preview,null,{error("Empty installation")},{false}) {}==0)
                            check(clean.exportAll().sheets==full.sheets)
                            check(clean.journal().commit(Draft(kind=0,wallet="card",amount="2",label="Проверка возврата")))
                            val trial=clean.inspectFile(ctx,full)
                            val before=trial.original
                            val safety=FullBackup.seal(before,key)
                            val file=File.createTempFile("rollback-",".fsb",ctx.cacheDir)
                            try {
                                val uri=android.net.Uri.fromFile(file)
                                fun readFile(target:android.net.Uri)=requireNotNull(ctx.contentResolver.openInputStream(target)).use {it.bounded()}
                                file.writeBytes(safety)
                                val receipt=SafetyCopy(uri,before,backupDigest(readFile(uri)))
                                file.writeBytes(copy)
                                val rejected=runCatching {
                                    clean.restoreAfterCheck(trial,receipt,::readFile,{false}) {}
                                }.exceptionOrNull()
                                check(rejected is SafetyCopyUnavailable && clean.exportAll().sheets==before.sheets)
                                file.writeBytes(safety)
                                check(clean.restoreAfterCheck(trial,receipt,::readFile,{false}) {}==0)
                                check(clean.exportAll().sheets==full.sheets && FullBackup.open(readFile(uri),key)==before)
                            } finally {file.delete()}
                            val export=statementRows(clean.analytics(),fx.day,fx.day,methods.first())
                            check(printReport(export).take(4).toByteArray().decodeToString()=="%PDF")
                            check(Exchange.write(export,true).size>500)
                        } finally {clean.close()}
                    } finally { isolated.close() }
                }
                if (dao.profile()==null) dao.setup(Profile(),legacyWallets.first(),legacyWallets.last())
                check(dao.snapshot().isEmpty())
                if (Build.VERSION.SDK_INT == 34) {
                    val marker = File(ctx.filesDir,"uncommitted")
                    val input = Draft(action="interrupt",kind=2,wallet="card",target="cash",amount="8300",received="100")
                    if (stageCrash) {
                        check(!marker.exists() && dao.draft()==null)
                        dao.saveDraft(input)
                        db.withTransaction {
                            check(dao.commit(input) && dao.draft()==null)
                            check(dao.snapshot().single().usd==10000L)
                            marker.writeText("ready")
                            kotlinx.coroutines.delay(60000)
                            error("Runner did not interrupt the transaction")
                        }
                    }
                    check(marker.readText()=="ready")
                    check(dao.draft()?.action==input.action && dao.history(input.document).isEmpty())
                    check(dao.ledger().balances == mapOf("card" to 1000000L,"cash" to 0L))
                    check(marker.delete())
                    dao.discard(input.action)
                    example.forEach { dao.post(it) }
                    val code = JournalBackup.recoveryCode()
                    val rows = dao.snapshot()
                    file.writeBytes(JournalBackup.seal(rows, code))
                    check(JournalBackup.open(file.readBytes(), code) == example)
                    keyFile.writeText(code)
                    val plan=MailPlan(ctx.applicationContext as PilotApplication)
                    check(!plan.active && plan.files().isEmpty())
                    val scheduleKey=JournalBackup.recoveryCode()
                    val original=db.exportAll()
                    plan.enable(scheduleKey,"","")
                    try {
                        plan.create()
                        check(plan.label(plan.files().single())=="Только на устройстве")
                        val localRecord=plan.inventory().single()
                        check(localRecord.createdAt!=null && localRecord.acceptedAt==null && !localRecord.previousSchedule)
                        val weekly=plan.files().single().readBytes()
                        check(plan.readForExport(plan.files().single()).first.contentEquals(weekly))
                        check(FullBackup.open(weekly,scheduleKey).sheets==original.sheets)
                        val copy=plan.files().single()
                        val status=plan.summary
                        check("Таблицы совпадают" in plan.rehearse(copy,""))
                        check(runCatching {plan.rehearse(copy,JournalBackup.recoveryCode())}.isFailure)
                        check(plan.summary==status && db.exportAll().sheets==original.sheets)
                        plan.create()
                        check(plan.files().single().readBytes().contentEquals(weekly))
                        plan.disable()
                        plan.enable(JournalBackup.recoveryCode(),"","")
                        plan.create()
                        check(plan.currentWeekExists && plan.files().single().readBytes().contentEquals(weekly))
                        val previous=plan.inventory().single()
                        check(previous.previousSchedule && previous.createdAt==localRecord.createdAt && previous.acceptedAt==null)
                        val oldFile=plan.files().single()
                        check(plan.readForExport(oldFile).first.contentEquals(weekly))
                        check(runCatching {plan.rehearse(oldFile,"")}.exceptionOrNull() is ImportIssue)
                        check("введённый ключ" in plan.rehearse(oldFile,scheduleKey))
                        oldFile.writeBytes(weekly.copyOf().also {it[it.lastIndex]=(it.last()+1).toByte()})
                        check(runCatching {plan.rehearse(oldFile,scheduleKey)}.exceptionOrNull() is ImportIssue)
                        check(runCatching {plan.readForExport(oldFile)}.exceptionOrNull() is ImportIssue)
                        plan.create()
                        check("повреждена" in plan.summary)
                        oldFile.writeBytes(weekly)
                        check(FullBackup.open(plan.files().single().readBytes(),scheduleKey).sheets==original.sheets)
                    } finally {plan.disable()}
                    check(!plan.active && !plan.deliver() && db.exportAll().sheets==original.sheets)
                } else {
                    check(Build.VERSION.SDK_INT == 36)
                    val code = keyFile.readText()
                    val bytes = file.inputStream().use { JournalBackup.readBounded(it) }
                    check(runCatching { JournalBackup.open(bytes, JournalBackup.recoveryCode()) }.isFailure)
                    check(runCatching { JournalBackup.open(bytes.copyOf(bytes.size - 1), code) }.isFailure)
                    check(dao.snapshot().isEmpty())
                    val fresh = JournalBackup.open(bytes, code)
                    check(fresh == example && dao.restoreEmpty(fresh))
                    check(!dao.restoreEmpty(fresh))
                    check(runCatching { dao.restoreEmpty(fresh.drop(1)) }.isFailure)
                    check(dao.snapshot() == example)
                    offlineQueue(ctx.applicationContext as PilotApplication)
                    result.putString("dispatch","network-restored")
                    check(dao.snapshot()==example)
                    check(file.delete() && keyFile.delete())
                    db.close()
                    val reopened = Room.databaseBuilder(ctx, PilotDb::class.java, "pilot.db").build()
                    try {
                        check(reopened.journal().snapshot() == example)
                    } finally {
                        reopened.close()
                    }
                }
            }
        }
        result.putString("result", success.exceptionOrNull()?.let { "FAIL " + it.javaClass.name } ?: "PASS-TRANSFER")
        success.exceptionOrNull()?.let { android.util.Log.e("FinStockTest", "Synthetic transfer failed", it) }
        finish(if (success.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }
}

// Disposable offline emulator. Use the Android queue and keystore, but never
// request a Google token or use the network for this synthetic profile.
private suspend fun offlineQueue(app:PilotApplication) {
    check(app.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork==null)
    val db=app.db
    val plan=MailPlan(app)
    val code=JournalBackup.recoveryCode()
    val destination="copy@example.invalid"
    val sender="user@example.invalid"
    check(!plan.active && plan.files().isEmpty())
    val initial=db.exportAll()
    plan.enable(code,destination,sender)
    try {
        plan.create()
        val file=plan.files().single()
        val prior=file.readBytes()
        val creation=requireNotNull(plan.inventory().single().createdAt)
        check(plan.label(file)=="В очереди на отправку")
        check(FullBackup.open(prior,code).sheets==initial.sheets)
        val scheduled=app.getSystemService(android.app.job.JobScheduler::class.java).allPendingJobs
        check(scheduled.any {it.service.className==BackupJob::class.java.name && it.requiredNetwork!=null})
        val journal=db.journal()
        val expense=Draft(kind=0,wallet="card",amount="5",label="В пути",day="2026-12-30")
        check(journal.commit(expense))
        val catalog=db.catalogDao()
        catalog.seed()
        val products=catalog.catalog()
        val film=products.latest.first {it.id=="film"}
        val values=products.template(film).resolve(mapOf("material" to "ПВД","width" to "15","gauge" to "80"),products.units)
        catalog.createVariant(Variant("queue-film","film",film.version,"Плёнка","295","кг"),values)
        val stock=db.stockDao()
        stock.savePlace(Place("queue-store","Тестовый склад"))
        stock.receive("queue-qty","queue-film","queue-store",expense.day,"",START_STOCK,listOf(Intake("5,73")))
        val after=db.exportAll()
        check(after.sheets!=initial.sheets)
        check("Таблицы отличаются" in plan.rehearse(file,code))
        check(plan.label(file)=="В очереди на отправку" && file.readBytes().contentEquals(prior))
        check(db.exportAll().sheets==after.sheets)
        check(plan.deliverUsing {throw java.io.IOException()})
        check(plan.label(file)=="В очереди на отправку")
        // No real Google account or network. A lost token and an ambiguous
        // response must both survive a fresh MailPlan without auto-sending.
        check(!plan.deliverUsing {null})
        val denied=requireNotNull(plan.retryTicket(file))
        check(denied.state=="denied")
        check(!MailPlan(app).deliverUsing {error("Access has not been restored")})
        plan.retry(denied)
        check(runCatching {plan.retry(denied)}.isFailure)
        // Three weeks waiting when access is revoked. No real sender is
        // connected and the emulator stays offline throughout this check.
        val holdPrefs=app.getSharedPreferences("schedule",android.content.Context.MODE_PRIVATE)
        val earlier=(1L..2L).map {offset->
            val date=java.time.LocalDate.parse(file.nameWithoutExtension).minusWeeks(offset).toString()
            File(file.parentFile,"$date.fsb").also {other->
                check(!other.exists())
                other.writeBytes(prior)
                check(holdPrefs.edit().putString("copy_$date","queue:"+denied.config)
                    .putString("owner_$date",denied.config)
                    .putString("digest_$date",holdPrefs.getString("digest_"+denied.week,null)).commit())
            }
        }
        var invalidated=0
        var rejectionStatus=401
        var rejectedAttempts=0
        val rejection=object:MailSession {
            override fun invalidate() {invalidated++}
            override suspend fun post(body:ByteArray,beforeWrite:()->Unit):Pair<Int,String?> {
                beforeWrite()
                rejectedAttempts++
                return rejectionStatus to null
            }
        }
        check(!plan.deliverUsing {rejection} && invalidated==1)
        val rejected=requireNotNull(plan.retryTicket(file))
        check(rejected.state=="denied" && rejected!=denied)
        check(runCatching {plan.retry(denied)}.isFailure)
        val firstHold=requireNotNull(MailPlan(app).retryTicket(earlier.first()))
        val secondHold=requireNotNull(plan.retryTicket(earlier.last()))
        check(firstHold.state=="paused" && secondHold.state=="paused" && firstHold.attempt!=secondHold.attempt)
        check(rejectedAttempts==1 && !MailPlan(app).deliverUsing {error("Held weeks must not start the connection")})
        plan.retry(firstHold)
        check(runCatching {plan.retry(firstHold)}.isFailure)
        rejectionStatus=403
        check(!plan.deliverUsing {rejection} && invalidated==1 && rejectedAttempts==2)
        val refused=requireNotNull(plan.retryTicket(earlier.first()))
        check(refused.state=="denied" && plan.retryTicket(file)==rejected)
        check(plan.retryTicket(earlier.last())==secondHold)
        check(!plan.deliverUsing {error("403 must not release other weeks")})
        plan.retry(rejected)
        var uncertainWrites=0
        val interrupted=object:MailSession {
            override fun invalidate() {error("Not an authentication error")}
            override suspend fun post(body:ByteArray,beforeWrite:()->Unit):Pair<Int,String?> {
                beforeWrite()
                uncertainWrites++
                throw java.io.IOException()
            }
        }
        check(!plan.deliverUsing {interrupted})
        val uncertain=requireNotNull(MailPlan(app).retryTicket(file))
        check(uncertain.state=="uncertain")
        check(!plan.deliverUsing {error("Unconfirmed delivery must not repeat")})
        check(uncertainWrites==1)
        // Another valid copy made with the same key is still the wrong file.
        file.writeBytes(FullBackup.seal(after,code))
        check(runCatching {plan.retry(uncertain)}.exceptionOrNull() is ImportIssue)
        check(plan.retryTicket(file)==uncertain)
        file.writeBytes(prior)
        plan.retry(uncertain)
        check(runCatching {plan.retry(uncertain)}.isFailure)
        // A separate broken slot may not block the valid one. Only the test
        // APK constructs this extra week on the disposable offline emulator.
        val fakeWeek="2099-01-05"
        val damaged=File(file.parentFile,"$fakeWeek.fsb")
        check(!damaged.exists())
        damaged.writeBytes(prior.copyOf(12))
        val schedule=app.getSharedPreferences("schedule",android.content.Context.MODE_PRIVATE)
        check(schedule.edit().putString("copy_$fakeWeek","queue:"+uncertain.config).commit())
        // These fixtures sort before the current week. Neither a rejected
        // attachment nor a lost reply may strand a different pending week.
        val extra=listOf("2099-01-19","2099-01-12").map {date->
            File(file.parentFile,"$date.fsb").also {other->
                check(!other.exists())
                other.writeBytes(prior)
                check(schedule.edit().putString("copy_$date","queue:"+uncertain.config).commit())
            }
        }
        var rejectedWrites=0
        var requests=0
        val remote=object:MailSession {
            override fun invalidate() {error("Unexpected authentication failure")}
            override suspend fun post(body:ByteArray,beforeWrite:()->Unit):Pair<Int,String?> {
                beforeWrite()
                val raw=org.json.JSONObject(body.decodeToString()).getString("raw")
                val mime=java.util.Base64.getUrlDecoder().decode(raw).decodeToString()
                check(mime.startsWith("To: "+destination+"\r\n") && !mime.contains(code))
                val bytes=java.util.Base64.getMimeDecoder().decode(mime.substringAfter("\r\n\r\n"))
                check(bytes.contentEquals(prior))
                if("Subject: FinStock 2099-01-19" in mime) {
                    check(++rejectedWrites==1)
                    return 413 to null
                }
                if("Subject: FinStock 2099-01-12" in mime) {
                    check(++rejectedWrites==2)
                    throw java.io.IOException()
                }
                return when(++requests) {
                    1->429 to null
                    2->200 to "receipt"
                    else->error("Duplicate delivery")
                }
            }
        }
        check(plan.deliverUsing {check(it==sender);remote})
        check(plan.label(file)=="В очереди на отправку")
        check(plan.label(damaged).contains("не прошёл проверку"))
        check("лимит" in plan.label(extra[0]) && "не подтверждена" in plan.label(extra[1]))
        check(plan.retryTicket(extra[0])==null && plan.retryTicket(extra[1])?.state=="uncertain")
        check(plan.retryTicket(damaged)==null)
        val restart=MailPlan(app)
        check(restart.inventory().all {it.acceptedAt==null && !it.accepted})
        check(restart.inventory().single {it.file==file}.createdAt==creation)
        check(app is QueueProbeApplication)
        val network=app.getSystemService(android.net.ConnectivityManager::class.java)
        check(network.activeNetwork==null)
        app.transport=remote
        // The separate host harness restores the emulator network only after
        // the fake transport is bound. Never call deliver() to drive the retry.
        val ready=File(app.cacheDir,"waiting-for-network")
        check(!ready.exists())
        ready.writeText("network-ready")
        try {
            kotlinx.coroutines.withTimeout(90000L) {
                while(network.activeNetwork==null || !restart.label(file).startsWith("Принято сервером")) {
                    kotlinx.coroutines.delay(300)
                }
            }
        } finally {
            ready.delete()
            app.transport=null
        }
        check(!restart.deliverUsing {error("Already accepted")})
        check(requests==2 && restart.label(file).startsWith("Принято сервером"))
        val receipt=MailPlan(app).inventory().single {it.accepted}
        check(receipt.file==file && receipt.acceptedAt!=null && receipt.createdAt==creation)
        check(!receipt.previousSchedule && restart.inventory().filter {it.file!=file}.all {it.acceptedAt==null})
        check(rejectedWrites==2)
        check(restart.retryTicket(earlier.first())==refused && restart.retryTicket(earlier.last())==secondHold)
        check(earlier.all {it.readBytes().contentEquals(prior)})
        check(restart.retryTicket(file)==null)
        check(runCatching {restart.retry(uncertain)}.isFailure)
        check(file.delete())
        val savedHistory=holdPrefs.all.toMap()
        val missing=MailPlan(app).inventory(true).single {it.file==file}
        check(missing.local==LocalCopy.MISSING && !missing.local.usable)
        check(missing.acceptedAt==receipt.acceptedAt && missing.createdAt==creation)
        check(missing.digest==backupDigest(prior) && "Принято сервером" in missing.delivery)
        val downloaded=restart.reviewAttachment(prior,code,requireNotNull(missing.digest))
        check(downloaded.digest==missing.digest && !file.exists())
        check(db.exportAll().sheets==after.sheets && holdPrefs.all==savedHistory)
        file.writeBytes(prior.clone().also {it[0]=(it[0].toInt() xor 1).toByte()})
        val altered=restart.inventory(true).single {it.file==file}
        check(altered.local==LocalCopy.CHANGED && altered.digest==missing.digest)
        check(holdPrefs.all==savedHistory && requests==2 && file.delete())
        restart.create()
        check(!file.exists() && "отсутствует" in restart.summary)
        check(!restart.deliverUsing {error("Missing accepted copy must not be sent twice")})
        file.writeBytes(prior)
        check(restart.inventory(true).single {it.file==file}.local==LocalCopy.VERIFIED)
        check(FullBackup.open(file.readBytes(),code).sheets==initial.sheets)
        check(db.exportAll().sheets==after.sheets)
        check(stock.snapshot(catalog.catalog()).active().single().quantity.label()=="5,73")
        check(journal.commit(journal.history(expense.document).first().edit(),cancel=true))
        plan.disable()
        check(plan.retryTicket(earlier.last())==null && "отключена" in plan.label(earlier.last()))
        val disabled=MailPlan(app).inventory().single {it.file==file}
        check(disabled.previousSchedule && disabled.acceptedAt==receipt.acceptedAt && disabled.createdAt==creation)
        check(runCatching {plan.retry(secondHold)}.isFailure)
    } finally {if(plan.active) plan.disable()}
}
