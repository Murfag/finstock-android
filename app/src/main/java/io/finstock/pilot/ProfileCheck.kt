package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// This result deliberately contains no account names, document IDs, money or key.
internal data class ProfileCheck(
    val rows:Int,val cells:Int,val bytes:Int,val operations:Int,val detailRows:Int,
    val loadMs:Long,val fullMs:Long,val changeMs:Long,val detailMs:Long,
    val backupMs:Long,val recoveryMs:Long,val alternativesMs:Map<String,Long>,val business:BusinessPeriodCheck
) {
    fun summary(first:String,last:String,method:String)=listOf(
        "Пробное восстановление прошло",
        dateLabel(first)+" — "+dateLabel(last)+" · "+method,
        "Совпали все таблицы, остатки и расчёты за период и последний день.",
        "Операций в журнале · "+operations+" · строк в расшифровке · "+detailRows,
        "Строк в копии · "+rows+" · ячеек · "+cells+" из "+MAX_CELLS,
        "Размер защищённой копии · "+bytes+" байт из "+MAX_FILE,
        "Чтение базы · "+loadMs+" мс",
        "Отчёт за период · "+fullMs+" мс",
        alternativesMs.entries.joinToString("\n") { (name,ms)->"Смена оценки · "+name+" · "+ms+" мс" },
        "Сверены все три метода оценки, прибыль по месяцам и расчёты с контрагентами и по налогам ИП.",
        "Переход к последнему дню · "+changeMs+" мс",
        "Расшифровка счетов · "+detailMs+" мс",
        "Создание копии в памяти · "+backupMs+" мс",
        "Восстановление и сверка · "+recoveryMs+" мс",
        business.summary(),
        "Копия не сохранена. Для переноса на другое устройство сохраните файл и ключ отдельно."
    ).joinToString("\n")
}

private fun since(start:Long)=(System.nanoTime()-start)/1000000L

internal suspend fun PilotDb.checkProfile(context:Context,first:String,last:String,method:String):ProfileCheck =
    withContext(Dispatchers.IO) {
        require(first<=last && method in methods)
        val start=System.nanoTime()
        val (source,loadMs,snapshot)=withTransaction {
            val model=analytics()
            Triple(model,since(start),exportAll())
        }
        ensureActive()
        val periodStart=System.nanoTime()
        val period=source.report(first,last,method)
        val fullMs=since(periodStart)
        val timings=linkedMapOf<String,Long>()
        val alternatives=methods.filterNot {it==method}.associateWith {other->
            ensureActive()
            val begin=System.nanoTime()
            source.report(first,last,other).also {timings[other]=since(begin)}
        }
        val lastStart=System.nanoTime()
        val day=source.report(last,last,method)
        val changeMs=since(lastStart)
        val detailStart=System.nanoTime()
        val accounts=source.book.walletPeriods(first..last)
        val count=accounts.sumOf {it.explain(first).size}
        val detailMs=since(detailStart)
        ensureActive()
        val packStart=System.nanoTime()
        val code=JournalBackup.recoveryCode()
        val backup=FullBackup.seal(snapshot,code)
        val backupMs=since(packStart)
        ensureActive()
        val restoreStart=System.nanoTime()
        val opened=FullBackup.open(backup,code)
        if(opened!=snapshot) throw ImportIssue("Содержимое копии изменилось при чтении. Текущий профиль сохранён.")
        val scratch=Room.inMemoryDatabaseBuilder(context.applicationContext,PilotDb::class.java).build()
        val recoveryMs:Long
        val business:BusinessPeriodCheck
        try {
            scratch.replace(scratch.inspect(opened))
            if(scratch.exportAll().sheets!=snapshot.sheets)
                throw ImportIssue("Таблицы после восстановления отличаются. Текущий профиль сохранён.")
            ensureActive()
            val fresh=scratch.analytics()
            if(fresh.book.balances!=source.book.balances || fresh.report(last,last,method)!=day ||
                fresh.report(first,last,method)!=period || fresh.book.walletPeriods(first..last)!=accounts)
                throw ImportIssue("Есть расхождение в отчётах или остатках. Текущий профиль сохранён.")
            for((name,expected) in alternatives+(method to period)) {
                ensureActive()
                val actual=fresh.report(first,last,name)
                if(actual!=expected || actual.monthlyExport(last,false)!=expected.monthlyExport(last,false))
                    throw ImportIssue("Расхождение при оценке «"+name+"». Текущий профиль сохранён.")
            }
            if(source.tax.positions(first,last)!=fresh.tax.positions(first,last) ||
                source.supplierDues!=fresh.supplierDues || source.carrierDues!=fresh.carrierDues ||
                source.buyerAdvances!=fresh.buyerAdvances || source.supplierAdvances!=fresh.supplierAdvances ||
                source.results.mapValues {it.value.due}!=fresh.results.mapValues {it.value.due})
                throw ImportIssue("Расхождение в обязательствах или авансах. Текущий профиль сохранён.")
            recoveryMs=since(restoreStart)
            business=source.checkBusinessPeriods(fresh,first,last,method)
        } finally {scratch.close()}
        if(exportAll().sheets!=snapshot.sheets)
            throw ImportIssue("Профиль изменился во время проверки. Повторите сверку для новых данных.")
        ProfileCheck(snapshot.size(),snapshot.sheets.sumOf {it.columns.size*it.rows.size},backup.size,
            source.book.live.size,count,loadMs,fullMs,changeMs,detailMs,backupMs,recoveryMs,timings,business)
    }
