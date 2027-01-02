package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class MigrationCheck(val before:Int,val after:Int,val tables:Int,val archived:Int) {
    fun summary()=listOf(
        "Повтор и возврат проверены",
        "Строк в таблицах · до "+before+" · после "+after+" · после возврата "+before,
        "В архиве источника · "+archived+" · таблиц проверено "+tables,
        "Повтор того же файла не изменил данные. Исходные таблицы и итоги восстановлены.",
        "Защищённая копия после переноса восстановлена в пустой базе. Таблицы и итоги совпали.",
        "Проверка выполнена в памяти. Файл копии не сохранялся. Сверьте остатки отдельно."
    ).joinToString("\n")
}

// Commit the restore on a clean database. A successful decrypt alone cannot
// establish that the rows can be loaded and used to compute the reports.
internal suspend fun restoreInMemory(context:Context,snapshot:Snapshot,identify:Boolean=false):List<String> {
    val target=Room.inMemoryDatabaseBuilder(context.applicationContext,PilotDb::class.java).build()
    try {
        target.replace(target.inspect(snapshot))
        if(target.exportAll().sheets!=snapshot.sheets)
            throw ImportIssue("После восстановления не совпали таблицы копии.")
        return target.controlTotals(identify)
    } finally {target.close()}
}

// Only the two read-only comparisons access the live database.
internal suspend fun PilotDb.checkMigration(context:Context,migration:MigrationTrial,
    raw:String,finance:Boolean,options:Cutover):MigrationCheck=withContext(Dispatchers.IO) {
    val live=this@checkMigration
    val trial=migration.trial
    val original=trial.original
    val proposed=trial.next
    fun verify(ok:Boolean,message:String) {
        if(!ok) throw ImportIssue(message+" Загрузка не выполнена.")
    }
    suspend fun unchanged() {
        verify(live.exportAll().sheets==original.sheets,"Журнал изменился. Откройте файл заново.")
    }
    verify(!trial.same && migration.cutoff==options.day,"Проверьте файл и дату среза заново.")
    if(!finance) verify(migration.counts.all {(line,row)->
        if(options.placementProducts[line]?.let {it!=row.placementProduct()}==true)
            throw ImportIssue("Строка "+line+" · изменился товар. Подтвердите склад заново.")
        val distribution=options.rollPlaces[line]
        row.amounts.indices.all {i->
            row.site(i).equals(distribution?.sites?.get(i)?.trim() ?: options.destination(line),ignoreCase=true)
        } && (distribution==null || distribution.sequence==row.sequence() &&
            distribution.sites.keys.all {it in row.amounts.indices})
    },"Склад изменился. Пересчитайте пробу.")
    unchanged()
    ensureActive()
    val code=JournalBackup.recoveryCode()
    val backup=FullBackup.seal(original,code)
    val sandbox=Room.inMemoryDatabaseBuilder(context.applicationContext,PilotDb::class.java).build()
    try {
        sandbox.replace(sandbox.inspect(original))
        val before=sandbox.controlTotals()
        ensureActive()
        sandbox.replace(trial)
        verify(sandbox.exportAll().sheets==proposed.sheets,"Не совпали таблицы после пробного переноса.")
        val after=sandbox.controlTotals()
        verify(migration.totals==listOf("До переноса")+before+"После переноса"+after,
            "Итоги отличаются от предварительной ведомости.")
        ensureActive()
        // Reselect the original file without re-entering any optional overrides.
        // Accepted edits, exclusions and currency valuations must be preserved.
        val fresh=Cutover(options.day,options.year,options.place,options.zone,options.currencies)
        val repeat=sandbox.migrate(context,raw,finance,fresh)
        verify(repeat.trial.same && repeat.changes.isEmpty() && repeat.trial.next.sheets==proposed.sheets,
            "Повторная загрузка меняет журнал.")
        sandbox.replace(repeat.trial)
        verify(sandbox.exportAll().sheets==proposed.sheets && sandbox.controlTotals()==after,
            "После повтора изменились таблицы или итоги.")
        ensureActive()
        val recovered=FullBackup.open(backup,code)
        verify(recovered==original,"Копия исходного журнала отличается от оригинала.")
        sandbox.replace(sandbox.inspect(recovered))
        verify(sandbox.exportAll().sheets==original.sheets && sandbox.controlTotals()==before,
            "После возврата изменились таблицы или итоги.")
        ensureActive()
        val next=FullBackup.open(FullBackup.seal(proposed,code),code)
        verify(next==proposed && restoreInMemory(context,next)==after,
            "Не удалось воспроизвести итог переноса из защищённой копии.")
        unchanged()
        MigrationCheck(original.size(),proposed.size(),original.sheets.size,migration.archive.size)
    } finally {sandbox.close()}
}
