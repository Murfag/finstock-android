package io.finstock.pilot

import java.math.BigDecimal

// Read the dimensions applied during review, including a heading inherited
// within a day. Never try to infer them from a neighbouring row or the raw
// text after a correction. Older records may not contain a usable size.
internal fun SourceRow.reviewedFilmSize():MaterialSize? {
    if(!source.startsWith("note-")) return null
    val fields=note.split(" · ",limit=3)
    return when(type) {
        ARCHIVE->materialSize(fields.first())
        MASS_ARCHIVE->if(fields.first() in setOf("Не указан фактический выпуск","Отдельные рулоны"))
            fields.getOrNull(1)?.let(::materialSize) else null
        else->null
    }
}

internal data class FilmUsage(
    val month:String,val size:MaterialSize?,val rows:List<SourceRow>,
    val knownKg:BigDecimal,val unknownKg:BigDecimal,val pieces:Long?,val metres:BigDecimal?,
    val missingRolls:Int
) {
    val total get()=knownKg+unknownKg
}

internal fun filmUsage(rows:List<SourceRow>):List<FilmUsage> {
    val groups=rows.filter {it.source.startsWith("note-") && (it.type==ARCHIVE || it.type==MASS_ARCHIVE)}
        .groupBy {it.day.take(7) to it.reviewedFilmSize()}
    return groups.map { (key,entries)->
        var known=BigDecimal.ZERO
        var unknown=BigDecimal.ZERO
        var pieces:Long?=null
        var metres:BigDecimal?=null
        var count=0
        for(row in entries) {
            if(row.type==ARCHIVE) {
                val run=recordedRun(row) ?: throw ImportIssue("Проверьте выпуск в строке "+row.line)
                known+=run.kg
                pieces=Math.addExact(pieces ?: 0L,run.pieces)
                metres=(metres ?: BigDecimal.ZERO)+run.metres
            } else {
                val mass=archiveWeights(row.note.substringAfter(" · Исправлено на ",row.raw))
                if(mass.isEmpty()) throw ImportIssue("Проверьте расход в строке "+row.line)
                count=Math.addExact(count,mass.size)
                for(kg in mass) unknown+=kg
            }
        }
        FilmUsage(key.first,key.second,entries,known,unknown,pieces,metres,count)
    }.sortedWith(compareBy<FilmUsage> {it.month}.thenBy {it.size==null}
        .thenBy {it.size?.let {s->number(s.width)}}.thenBy {it.size?.let {s->number(s.gauge)}})
}

internal const val FILM_USAGE="Расход по размерам"
internal val filmColumns=listOf("Ширина, см","Толщина, мкм")

internal fun MaterialSize?.measurements()=listOf(this?.width,this?.gauge).map {
    it?.replace(',','.')
}

internal fun filmUsageTable(rows:List<SourceRow>)=TableData(FILM_USAGE,
    listOf("Месяц")+filmColumns+listOf("Всего, кг","С выпуском, кг","Без данных о выпуске, кг",
        "Рулонов без выпуска в записи","Выпуск, шт","Без припусков, м"),
    filmUsage(rows).map {g->
        listOf(g.month)+g.size.measurements()+listOf(g.total.toPlainString(),g.knownKg.toPlainString(),
            g.unknownKg.toPlainString(),g.missingRolls.toString(),g.pieces?.toString(),g.metres?.toPlainString())
    })
