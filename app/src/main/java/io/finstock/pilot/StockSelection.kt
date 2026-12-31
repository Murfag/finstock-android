package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CancellationException

internal data class StockSelection(
    val type:String="",val filters:Map<String,String> = emptyMap(),val sort:String="",
    val low:String="",val high:String="",val descending:Boolean=false
) {
    private fun bound(text:String)=text.takeIf {it.isNotBlank()}?.let {
        number(it,12).also {value->require(value.signum()>=0)}
    }
    fun groups(book:Stock,available:List<OnHand>,query:String):List<Pair<Variant,List<OnHand>>> {
        val min=bound(low)
        val max=bound(high)
        require(min==null || max==null || min<=max)
        val byVariant=available.filter {(min==null || it.quantity>=min) && (max==null || it.quantity<=max)}
            .groupBy {it.item.variant}
        val catalog=book.catalog
        val variants=if(type.isEmpty()) {
            val byId=catalog.variants.associateBy {it.id}
            byVariant.keys.map {byId.getValue(it)}
        } else catalog.search(type,"",filters,sort,archived=null)
        val term=query.trim()
        val result=variants.mapNotNull {v->
            val rows=byVariant[v.id] ?: return@mapNotNull null
            if(term.isNotEmpty() && !(book.label(v)+" "+v.name+" "+
                    catalog.values[v.id].orEmpty().values.joinToString()).contains(term,true)) return@mapNotNull null
            v to rows
        }
        return if(descending) result.asReversed() else result
    }
}

@Composable
internal fun StockFilters(catalog:Catalog,selection:StockSelection,change:(StockSelection)->Unit) {
    var open by remember {mutableStateOf(false)}
    val active=selection!=StockSelection()
    TextButton({open=!open}) {Text("Свойства и остаток"+if(active) " · отбор включён" else "")}
    if(!open && !active) return
    if(open) {
        val types=catalog.latest
        val selected=types.find {it.id==selection.type}
        Choice("Тип позиции",selection.type,listOf("")+types.map {it.id},
            {id->types.find {it.id==id}?.name ?: "Все"}) {change(StockSelection(type=it))}
        if(selected!=null) {
            val fields=catalog.template(selected).fields.filterNot {it.hidden}
            Choice("Сортировать по",selection.sort,listOf("")+fields.map {it.key},
                {key->fields.find {it.key==key}?.name ?: "Название"}) {change(selection.copy(sort=it))}
            ToggleLabel("По убыванию",selection.descending) {change(selection.copy(descending=it))}
            for(f in fields) {
                val value=selection.filters[f.key].orEmpty()
                val options=when(f.format) {
                    "Выбор"->f.options()
                    "Признак"->listOf("Да","Нет")
                    else->emptyList()
                }
                val update:(String)->Unit={text->change(selection.copy(filters=selection.filters+(f.key to text)))}
                if(options.isEmpty()) Field(value,f.name+" "+f.unit,update)
                else Choice(f.name,value,listOf("")+options,{it.ifBlank {"Все"}},update)
            }
        }
        Text("Диапазон проверяется отдельно для каждого экземпляра или партии в единицах позиции.")
        Field(selection.low,"Остаток от") {change(selection.copy(low=it))}
        Field(selection.high,"Остаток до") {change(selection.copy(high=it))}
    }
    if(active) TextButton({change(StockSelection())}) {Text("Сбросить свойства и остаток")}
}

internal fun Stock.clientQuote(product:Variant,rows:List<OnHand>,price:PersonalPrice?):Pair<String,Long?> {
    if(price==null) return quote(product,rows)
    // Sold.price is always per stock unit, even if the catalogue price is per box.
    val unit=catalog.typeOf(product).unit
    return quote(product.copy(priceUnit=unit),rows,price.amount)
}

@Composable
internal fun StockOffer(db:PilotDb,book:Stock,product:Variant,rows:List<OnHand>,day:String) {
    val clipboard=LocalClipboardManager.current
    var client by remember {mutableStateOf("")}
    val clients by produceState<List<Party>?>(null,db) {
        try {value=db.tradeDao().parties().filter {it.customer}}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {value=emptyList()}
    }
    val choices=clients.orEmpty()
    if(choices.isNotEmpty()) Choice("Цена для клиента",client,listOf("")+choices.map {it.id},{id->
        choices.find {it.id==id}?.let {it.name+" · "+it.id.take(8)} ?: "Из каталога"
    }) {client=it}
    key(client,product,day) {
        var price by remember {mutableStateOf<PersonalPrice?>(null)}
        var ready by remember {mutableStateOf(client.isBlank())}
        var failed by remember {mutableStateOf(false)}
        if(client.isNotBlank()) LaunchedEffect(Unit) {
            try {
                price=db.salesDao().stockPrice(client,product.id,book.catalog.typeOf(product).unit,day)
                ready=true
            } catch(e:CancellationException) {throw e}
              catch(_:Exception) {failed=true}
        }
        if(!ready) {
            Text(if(failed) "Не удалось проверить цену клиента." else "Проверяем цену…")
        } else {
            if(client.isNotBlank()) Text(price?.let {"Цена сделки от "+dateLabel(it.day)}
                ?: "Нет цены в сделках на выбранную дату. Используется цена каталога.")
            val quote=runCatching {book.clientQuote(product,rows,price)}.getOrNull()
            if(quote==null) Text("Не удалось рассчитать предложение. Проверьте количество и цену.")
            else {
                Text(quote.first)
                TextButton({clipboard.setText(AnnotatedString(quote.first))}) {Text("Скопировать наличие")}
            }
        }
    }
}
