package io.finstock.pilot

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException

data class NotebookItem(
    val receiptAction:String, val itemId:String, val site:String, val initial:String,
    val metres:String, val cost:Long?, val kind:String, val remaining:String
) {
    val position get()=receiptAction.substringAfter("@","").substringBefore("@").toIntOrNull()

    fun description():String {
        val unit=if(kind=="film") " кг" else " шт"
        val place=position?.let {"Рулон № "+it+" · "}.orEmpty()+site+" · "+itemId.take(8)
        val length=if(metres.isBlank()) "" else " · "+metres+" м"
        return place+"\nПоступило "+initial+unit+length+" · осталось "+remaining+unit+
            "\nНачальная стоимость · "+(cost?.let {display(it)+" ₽"} ?: "неизвестна")
    }
}

internal suspend fun StockDao.notebookLine(row:SourceRow):List<NotebookItem> {
    require(row.type==PRESENT && row.source.startsWith("note-"))
    return notebookItems("note-"+row.source+"-"+row.line).sortedBy {it.position ?: 0}
}

@Composable
internal fun NotebookArchiveItems(db:PilotDb,row:SourceRow) {
    var expanded by remember(db,row) {mutableStateOf(false)}
    TextButton({expanded=!expanded}) {Text(if(expanded) "Скрыть поступления" else "Поступления по строке "+row.line)}
    if(!expanded) return
    var items by remember(db,row) {mutableStateOf<List<NotebookItem>?>(null)}
    LaunchedEffect(db,row) {
        items=try {db.stockDao().notebookLine(row)}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {emptyList()}
    }
    val batch=items
    when {
        batch==null->Text("Загрузка поступлений…")
        batch.isEmpty()->Text("Не удалось прочитать поступления. Закройте список и повторите проверку.")
        else->{
            Text("Остаток по каждому экземпляру после всех записанных движений, включая будущие. Склад указан под текущим названием. Для проверки откройте «Историю» по первым восьми знакам номера.")
            for(item in batch) Text(item.description())
        }
    }
}
