package io.finstock.pilot

// Keep different grains in different sheets. A recorded run consumes its
// material once, even when several lengths of finished goods share that input.
internal fun notebookOutputSheets(archive:List<SourceRow>):List<TableData> {
    val dated=archive.filter {it.source.startsWith("note-") && (it.type==ARCHIVE || it.type==MASS_ARCHIVE)}
        .sortedWith(compareBy<SourceRow> {it.day}.thenBy {it.line})
    if(dated.isEmpty()) return emptyList()
    val runs=mutableListOf<List<String?>>()
    val lengths=mutableListOf<List<String?>>()
    val unknown=mutableListOf<List<String?>>()
    val months=linkedMapOf<String,MutableList<PastRun>>()
    for(row in dated) {
        val key=listOf(row.day,row.line.toString())
        val measures=row.reviewedFilmSize().measurements()
        if(row.type==MASS_ARCHIVE) {
            val weights=archiveWeights(row.note.substringAfter(" · Исправлено на ",row.raw))
            if(weights.isEmpty()) throw ImportIssue("Проверьте расход в строке "+row.line)
            weights.forEachIndexed {i,kg->unknown.add(key+listOf((i+1).toString(),kg.toPlainString())+measures)}
            continue
        }
        val batch=recordedRun(row) ?: throw ImportIssue("Проверьте выпуск в строке "+row.line)
        months.getOrPut(row.day.take(7)) {mutableListOf()}.add(batch)
        runs.add(key+listOf(batch.kg.toPlainString(),batch.pieces.toString(),batch.metres.toPlainString())+measures)
        for(size in batch.sizes) {
            val metres=(size.cm*size.pieces.toBigDecimal()).movePointLeft(2)
            lengths.add(key+listOf(size.cm.toPlainString(),size.pieces.toString(),metres.toPlainString())+measures)
        }
    }
    return buildList {
        if(runs.isNotEmpty()) {
            val totals=months.map {(month,batches)->
                listOf(month,batches.size.toString(),batches.sumOf {it.kg}.toPlainString(),
                    batches.sumOf {it.pieces}.toString(),batches.sumOf {it.metres}.toPlainString())
            }
            val values=listOf("Расход, кг","Выпуск, шт","Без припусков, м")
            add(TableData("Выпуск по месяцам",listOf("Месяц","Записей")+values,totals))
            add(TableData("Выпуск по строкам",listOf("Дата","Строка")+values+filmColumns,runs))
            add(TableData("Изделия по размерам",listOf("Дата","Строка","Длина, см","Выпуск, шт","Без припусков, м")+filmColumns,lengths))
        }
        if(unknown.isNotEmpty())
            add(TableData("Выпуск неизвестен",listOf("Дата","Строка","Экземпляр","Расход, кг")+filmColumns,unknown))
        add(filmUsageTable(dated))
    }
}
