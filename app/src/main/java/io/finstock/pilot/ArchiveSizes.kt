package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SizeRun(val source:SourceRow,val run:PastRun)
internal data class BagLength(val cm:BigDecimal,val count:Long,val rows:List<SourceRow>) {
    val metres get()=(cm*count.toBigDecimal()).movePointLeft(2)
}
internal data class SizeGroup(val month:String,val size:MaterialSize,val runs:List<SizeRun>) {
    val kg=runs.fold(BigDecimal.ZERO) {sum,r->sum+r.run.kg}
    val pieces=runs.sumOf {it.run.pieces}
    val metres=runs.fold(BigDecimal.ZERO) {sum,r->sum+r.run.metres}
    val lengths=run {
        // One source row can name the same length twice. Keep both counts
        // but offer the source row only once when drilling into that length.
        val counts=sortedMapOf<BigDecimal,Long>()
        val sources=sortedMapOf<BigDecimal,MutableList<SourceRow>>()
        for((row,run) in runs) {
            for(part in run.sizes) {
                counts[part.cm]=Math.addExact(counts[part.cm] ?: 0L,part.pieces.toLong())
                val list=sources.getOrPut(part.cm) {mutableListOf()}
                if(list.lastOrNull()!=row) list.add(row)
            }
        }
        counts.map { (cm,total)->BagLength(cm,total,sources.getValue(cm)) }
    }
}

internal data class ArchiveSizes(val groups:List<SizeGroup>,val omitted:Int)
internal fun archiveSizes(rows:List<SourceRow>):ArchiveSizes {
    val buckets=mutableMapOf<Pair<String,MaterialSize>,MutableList<SizeRun>>()
    var omitted=0
    for(row in rows) {
        if(row.type!=ARCHIVE || !row.source.startsWith("note-")) continue
        // The archive note stores the effective dimensions even when the
        // original line inherited its size from a heading on the same day.
        val size=row.reviewedFilmSize()
        val run=recordedRun(row)
        if(size==null || run==null) {omitted++;continue}
        buckets.getOrPut(row.day.take(7) to size) {mutableListOf()}.add(SizeRun(row,run))
    }
    val groups=buckets.map { (key,runs)->SizeGroup(key.first,key.second,runs) }
        .sortedWith(compareByDescending<SizeGroup> {it.month}
            .thenBy {number(it.size.width)}.thenBy {number(it.size.gauge)})
    return ArchiveSizes(groups,omitted)
}

@Composable
internal fun ProductionSizes(rows:List<SourceRow>) {
    var show by remember(rows) {mutableStateOf(false)}
    OutlinedButton({show=!show}) {Text(if(show) "Свернуть размеры" else "Выпуск по размерам")}
    if(!show) return
    val state by rememberLoad<Result<ArchiveSizes>>(rows) {
        withContext(Dispatchers.Default) {runCatching {archiveSizes(rows)}}
    }
    if(state==null) {LinearProgressIndicator();return}
    val details=state?.getOrNull()
    if(details==null) {Text("Не удалось прочитать размеры. Проверьте строки архива.");return}
    Text("Все месяцы архива. Учитываются ширина и толщина плёнки. Масса указана для всей группы, метры изделий даны без припусков.")
    if(details.omitted>0) Text("Не удалось сгруппировать строк · "+details.omitted)
    var active by remember(details) {mutableStateOf<SizeGroup?>(null)}
    ReportPage(details.groups) {g->
        val title=g.month+" · "+g.size.width+" см · "+g.size.gauge+" мкм"
        TextButton({active=if(active===g) null else g}) {
            Text(title+" · "+g.pieces+" шт · "+g.kg.label()+" кг · "+g.metres.label()+" м")
        }
        if(active===g) key(g.month,g.size) {
            Text("Длина пакета · количество · метраж")
            var selected by remember {mutableStateOf<BagLength?>(null)}
            ReportPage(g.lengths) {part->
                TextButton({selected=if(selected===part) null else part}) {
                    Text(part.cm.label()+" см · "+part.count+" шт · "+part.metres.label()+" м")
                }
                if(selected===part) key(part.cm) {
                    Text("Строки с этим размером. В одной строке могут быть и другие размеры.")
                    ReportPage(part.rows) {row->
                        Text(dateLabel(row.day)+" · № "+row.line+" · "+row.raw)
                        Text(row.note)
                    }
                }
            }
        }
    }
}

@Composable
internal fun FilmUsageReview(rows:List<SourceRow>) {
    var show by remember(rows) {mutableStateOf(false)}
    OutlinedButton({show=!show}) {Text(if(show) "Свернуть расход" else "Расход плёнки по размерам")}
    if(!show) return
    val state by rememberLoad<Result<List<FilmUsage>>>(rows) {
        withContext(Dispatchers.Default) {runCatching {filmUsage(rows)}}
    }
    if(state==null) {LinearProgressIndicator();return}
    val groups=state?.getOrNull()
    if(groups==null) {Text("Не удалось сверить расход. Проверьте записи архива.");return}
    Text("Весь архив по месяцам, ширине и толщине. Разные марки плёнки одного размера могут попасть в одну группу.")
    Text("Общий расход включает подтверждённую массу без данных о выпуске. Количество и длина изделий относятся только к известному выпуску.")
    var selected by remember(groups) {mutableStateOf<FilmUsage?>(null)}
    ReportPage(groups) {g->
        val size=g.size?.let {it.width+" см · "+it.gauge+" мкм"} ?: "Размер неизвестен"
        TextButton({selected=if(selected===g) null else g}) {
            Text(g.month+" · "+size+" · всего "+g.total.label()+" кг")
        }
        if(selected===g) key(g.month,g.size) {
            if(g.pieces!=null) Text("С выпуском · "+g.knownKg.label()+" кг · "+g.pieces+" шт · "+
                requireNotNull(g.metres).label()+" м без припусков")
            else Text("Количество изделий неизвестно")
            if(g.missingRolls>0) Text("Без данных о выпуске · "+g.unknownKg.label()+" кг · рулонов "+g.missingRolls)
            ReportPage(g.rows) {row->
                Text(dateLabel(row.day)+" · № "+row.line+" · "+row.raw)
                Text(row.note)
            }
        }
    }
}
