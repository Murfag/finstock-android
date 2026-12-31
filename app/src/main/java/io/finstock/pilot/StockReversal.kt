package io.finstock.pilot

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal

internal data class ReversalLine(val move:StockMove,val variant:String,val unit:String,val blocked:Boolean)
internal data class ReversalReview(
    val rows:List<ReversalLine>,val place:String,val quantities:Map<String,BigDecimal>,
    val cost:Long?,val blocked:Int
) {
    val movements get()=rows.map {it.move}
}

internal fun Stock.reviewReversal(selected:StockMove):ReversalReview {
    if(!selected.standaloneIssue) throw ReversalConflict()
    val rows=moves.filter {it.action==selected.action}
    val site=places.singleOrNull {it.id==selected.place && !it.archived}
    if(site==null || selected !in rows || rows.any {!it.sameIssueAs(selected)}) throw ReversalConflict()
    val wanted=rows.mapTo(mutableSetOf()) {it.item}
    val last=moves.asSequence().filter {it.item in wanted}.associateBy {it.item}
    val original=items.asSequence().filter {it.id in wanted}.associateBy {it.id}
    val variants=catalog.variants.associateBy {it.id}
    val quantities=linkedMapOf<String,BigDecimal>()
    val lines=rows.map {move->
        val v=variants.getValue(original.getValue(move.item).variant)
        val unit=catalog.typeOf(v).unit
        quantities[unit]=(quantities[unit] ?: BigDecimal.ZERO)+(number(move.before)-number(move.after))
        ReversalLine(move,v.name,unit,last[move.item]!=move)
    }
    val cost=if(rows.any {it.amount==null}) null else
        runCatching {rows.fold(0L) {total,m->Math.addExact(total,requireNotNull(m.amount))}}.getOrNull()
    return ReversalReview(lines,site.name,quantities,cost,lines.count {it.blocked})
}

@Composable
internal fun StockReversalDialog(book:Stock,selected:StockMove,dismiss:()->Unit,apply:(List<StockMove>)->Unit) {
    val result by rememberLoad<Result<ReversalReview>>(book,selected) {
        withContext(Dispatchers.Default) {runCatching {book.reviewReversal(selected)}}
    }
    val loaded=result
    val review=loaded?.getOrNull()
    AlertDialog(onDismissRequest=dismiss,
        title={Text("Вернуть все позиции документа?")},
        text={
            if(loaded==null) LinearProgressIndicator()
            else if(review==null) Text("Не удалось проверить документ. Обновите историю склада.")
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(dateLabel(selected.day)+" · "+review.place+" · "+selected.reasonLabel)
                Text("Основание · "+selected.reference.ifBlank {selected.action})
                Text("Строк в документе · "+review.rows.size)
                if(review.blocked>0) Text("Отмена недоступна. Есть последующие движения по позициям · "+review.blocked,
                    color=MaterialTheme.colorScheme.error)
                else {
                    Text("К возврату · "+review.quantities.entries.joinToString(" · ") {it.value.label()+" "+it.key})
                    Text("Стоимость по экземплярам · "+rubles(review.cost))
                    Text("Остатки изменятся с даты выбытия. Счета останутся без изменений.")
                }
                ReportPage(review.rows) {line->
                    val m=line.move
                    HorizontalDivider()
                    Text(line.variant+" · "+m.item.take(8))
                    Text(m.after+" → "+m.before+" "+line.unit+" · "+rubles(m.amount))
                    if(line.blocked) Text("После выбытия было другое движение",color=MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton={if(review!=null && review.blocked==0) TextButton({apply(review.movements)}) {Text("Вернуть")}},
        dismissButton={TextButton(dismiss) {Text("Закрыть")}})
}
