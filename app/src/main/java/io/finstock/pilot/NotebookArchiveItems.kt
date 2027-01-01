package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalFocusManager
import java.math.BigInteger
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException

data class NotebookItem(
    val receiptAction:String, val itemId:String, val site:String, val initial:String,
    val metres:String, val cost:Long?, val kind:String, val remaining:String,
    val siteId:String="", val later:Boolean=false
) {
    val position get()=receiptAction.substringAfter("@","").substringBefore("@").toIntOrNull()

    val unit get()=if(kind=="film") "кг" else "шт"
    val start get()=number(initial)
    val left get()=number(remaining)
    val value get()=if(left.signum()==0) 0L else cost?.let {residualStockCost(start,it,left)}
    val spent get()=if(start.compareTo(left)==0) 0L else cost?.let {it-requireNotNull(value)}

    fun description():String {
        val suffix=" "+unit
        val place=position?.let {"Рулон № "+it+" · "}.orEmpty()+site+" · "+itemId.take(8)
        val length=if(metres.isBlank()) "" else " · "+metres+" м"
        return place+"\nПоступило "+initial+suffix+length+" · осталось "+remaining+suffix+
            "\nНачальная стоимость · "+(cost?.let {display(it)+" ₽"} ?: "неизвестна")+
            "\nСтоимость остатка · "+(value?.let {display(it)+" ₽"} ?: "неизвестна")+
            (if(later) "\nЕсть движения после даты сверки." else "")
    }
}

internal suspend fun StockDao.notebookLine(row:SourceRow,through:String="9999-12-31"):List<NotebookItem> {
    require(row.type==PRESENT && row.source.startsWith("note-"))
    require(LocalDate.parse(through).toString()==through && through>=row.day)
    return notebookItems("note-"+row.source+"-"+row.line,through).sortedBy {it.position ?: 0}
}

// Unknown opening values contribute an unknown amount only on the side
// where there is quantity. A depleted item cannot hide a known closing value.
internal data class NotebookLineCost(val known:BigInteger,val missing:Int) {
    fun label():String {
        val sum=known.toBigDecimal(2).toPlainString().replace('.',',')+" ₽"
        return if(missing==0) sum else "учтено "+sum+" · без оценки "+missing
    }
}

internal class NotebookBalance(val items:List<NotebookItem>) {
    val unit=items.first().unit
    init { require(items.all {it.unit==unit && it.left.signum()>=0 && it.left<=it.start}) }
    private fun amounts(select:(NotebookItem)->Long?):NotebookLineCost {
        var known=BigInteger.ZERO
        var missing=0
        for(item in items) {
            val price=select(item)
            if(price==null) missing++ else known+=price.toBigInteger()
        }
        return NotebookLineCost(known,missing)
    }
    val opening=items.sumOf {it.start}
    val left=items.sumOf {it.left}
    val initialCost=amounts {it.cost}
    val issuedCost=amounts {it.spent}
    val residual=amounts {it.value}
    val active=items.count {it.left.signum()>0}
    val later=items.count {it.later}

    fun lines()=listOf(
        "Поступило · "+opening.label()+" "+unit+" · "+initialCost.label(),
        "Выбыло · "+(opening-left).label()+" "+unit+" · "+issuedCost.label(),
        "В наличии · "+left.label()+" "+unit+" · "+residual.label(),
        (if(items.first().kind=="film") "Рулонов в наличии" else "Партий в наличии")+" · "+active+" из "+items.size
    )
}

private class NotebookReview(items:List<NotebookItem>) {
    val total=NotebookBalance(items)
    val sites=items.groupBy {it.siteId}.values.map {NotebookBalance(it)}
}

@Composable
internal fun NotebookArchiveItems(db:PilotDb,row:SourceRow) {
    var expanded by remember(db,row) {mutableStateOf(false)}
    TextButton({expanded=!expanded}) {Text(if(expanded) "Скрыть поступления" else "Поступления по строке "+row.line)}
    if(!expanded) return
    val focus=LocalFocusManager.current
    var refresh by remember(db,row) {mutableIntStateOf(0)}
    var through by remember(db,row) {mutableStateOf<String?>(null)}
    var input by remember(db,row) {mutableStateOf("")}
    val parsed=runCatching {parseDate(input)}.getOrNull()
    val valid=parsed!=null && parsed>=row.day
    Field(input,"Остаток на дату · ДД.ММ.ГГГГ") {input=it}
    Button({focus.clearFocus();through=requireNotNull(parsed);input=dateLabel(requireNotNull(parsed));refresh++},enabled=valid) {
        Text("Сверить строку "+row.line)
    }
    TextButton({focus.clearFocus();input="";through=null;refresh++}) {Text("Все даты строки "+row.line)}
    if(input.isNotBlank() && !valid) Text("Укажите дату с "+dateLabel(row.day)+".",color=MaterialTheme.colorScheme.error)
    if((input.isNotBlank() && (!valid || parsed!=through)) || (input.isBlank() && through!=null)) return
    key(db,row,through,refresh) {
        var review by remember {mutableStateOf<NotebookReview?>(null)}
        var failed by remember {mutableStateOf(false)}
        val end=through
        LaunchedEffect(Unit) {
            try {
                review=withContext(Dispatchers.Default) {
                    NotebookReview(db.stockDao().notebookLine(row,end ?: "9999-12-31"))
                }
            } catch(e:CancellationException) {throw e}
            catch(_:Exception) {failed=true}
        }
        val data=review
        when {
            failed->Text("Не удалось прочитать поступления. Закройте список и повторите проверку.")
            data==null->LinearProgressIndicator()
            else->{
                val total=data.total
                Text(if(end==null) "Все движения, включая будущие" else "По "+dateLabel(end)+" включительно",
                    style=MaterialTheme.typography.titleMedium)
                Text("Строка "+row.line+" · складов "+data.sites.size)
                for(line in total.lines()) Text(line)
                if(total.later>0) Text("Есть более поздние движения у "+total.later+" из "+total.items.size+". Они исключены.")
                if(total.initialCost.missing>0) Text("Без оценки указано число позиций с неизвестной стоимостью. Цена продажи не используется.")
                Text("Место хранения указано на конец выбранного дня. Названия и стоимость приведены с последними уточнениями. Метраж указан при поступлении. Номер ищите в «Истории» склада.")
                if(data.sites.size>1) for(site in data.sites) {
                    Text(site.items.first().site,style=MaterialTheme.typography.titleSmall)
                    for(line in site.lines()) Text(line)
                }
                ReportPage(total.items) {item->Text(item.description())}
            }
        }
    }
}
