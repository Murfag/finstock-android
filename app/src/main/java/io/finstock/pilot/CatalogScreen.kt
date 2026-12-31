package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.rememberSaveableStateHolder

@Composable
private fun CatalogPage(page:String,content:@Composable ()->Unit) {
    val holder=rememberSaveableStateHolder()
    if(page=="list") holder.SaveableStateProvider("catalog-list") {content()}
    else key(page) {content()}
}

@Composable
fun CatalogScreen(db:PilotDb,close:()->Unit) {
    val dao=db.catalogDao()
    val scope=journalScope()
    var state by remember { mutableStateOf<Catalog?>(null) }
    var selected by remember { mutableStateOf("") }
    var page by remember { mutableStateOf("list") }
    var template by remember { mutableStateOf<Template?>(null) }
    var base by remember { mutableStateOf<Variant?>(null) }
    var problem by remember { mutableStateOf("") }
    var duplicate by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var archived by remember { mutableStateOf(false) }
    var query by remember(selected) { mutableStateOf("") }
    var filters by remember(selected) { mutableStateOf(emptyMap<String,String>()) }
    var sort by remember(selected) { mutableStateOf("") }
    var withFilters by remember(selected) { mutableStateOf(false) }
    var old by remember(selected,archived) {mutableStateOf(false)}
    DisposableEffect(refresh) {
        val job=scope.launch {
            try {
                dao.seed()
                state=dao.catalog()
            } catch (e:kotlinx.coroutines.CancellationException) {throw e}
            catch (_:Exception) {problem="Не удалось загрузить каталог."}
        }
        onDispose {job.cancel()}
    }
    fun back() {
        if(saving) return
        problem="";duplicate=false
        if(page=="list") close() else page="list"
    }
    fun write(action:suspend ()->Unit) {
        if(saving) return
        saving=true
        scope.launch {
            try {
                action()
                state=dao.catalog()
                duplicate=false;problem="";page="list"
            } catch (_:MatchingVariant) {duplicate=true}
            catch (_:Exception) {problem="Проверьте обязательные поля, допустимые значения и точность. Запись не сохранена."}
            finally {saving=false}
        }
    }
    BackHandler {back()}
    // Retain the last list during a detail visit, including the selected archive.
    // A new filter has its own state so obsolete results cannot be opened.
    val snapshot=state
    val types=snapshot?.latest.orEmpty().filter {it.archived==archived}
    val active=types.find {it.id==selected} ?: types.firstOrNull()
    val request=active?.id
    val text=query
    val filter=filters
    val order=sort
    val includeArchived=old
    val results=key(request,text,filter,order,includeArchived) {
        var matches by remember(snapshot) {mutableStateOf<List<Variant>?>(null)}
        LaunchedEffect(snapshot) {
            if(snapshot!=null && request!=null) matches=withContext(Dispatchers.Default) {
                snapshot.search(request,text,filter,order,includeArchived)
            }
        }
        matches
    }
    CatalogPage(page) {
        Sheet {
            if(page!="template") TextButton({back()}) {Text("Назад")}
            if(problem.isNotBlank()) Text(problem,color=MaterialTheme.colorScheme.error)
            val book=state
            if(book==null) {
                if(problem.isBlank()) Text("Загружаем каталог…") else Button({refresh++;problem=""}) {Text("Повторить")}
                return@Sheet
            }
            when(page) {
                "template" -> TemplateScreen(requireNotNull(template),book.units,{back()}) {t->
                    write {dao.saveTemplate(t);selected=t.type.id;archived=false;filters=emptyMap();sort=""}
                }
                "unit" -> UnitEditor(book.units) {write { dao.addUnit(it) }}
                "variant" -> {
                    val current=requireNotNull(active)
                    val t=book.template(current)
                    val source=base
                    val original=remember(book,source,current) {
                        source?.let {CatalogFields(book,current.id).similar(it)}
                    }
                    var name by remember { mutableStateOf(source?.name ?: current.name) }
                    var price by remember { mutableStateOf(source?.price.orEmpty()) }
                    var unit by remember { mutableStateOf(source?.priceUnit ?: current.unit) }
                    val id=remember { uid() }
                    var data by remember { mutableStateOf(original?.data.orEmpty()) }
                    Text(current.name+" · версия "+current.version,style=MaterialTheme.typography.titleLarge)
                    Field(name,"Название позиции") {name=it}
                    original?.notices?.forEach {Text(it,color=MaterialTheme.colorScheme.primary)}
                    ValueFields(t,book.units,data) {data=it;duplicate=false}
                    Field(price,"Цена продажи, ₽ · необязательно") {price=it}
                    Choice("За единицу",unit,book.units.map { it.symbol },{it}) {unit=it}
                    if(duplicate) Text("Есть позиция с такими свойствами. Сохранить ещё одну?",color=MaterialTheme.colorScheme.error)
                    Button({write {
                        dao.createVariant(Variant(id,current.id,current.version,name.trim(),price.trim(),unit),data,duplicate)
                        selected=current.id;query="";filters=emptyMap();old=false
                    }},enabled=!saving) {Text(if(duplicate) "Создать ещё одну" else "Сохранить позицию")}
                }
                "details" -> {
                    val row=requireNotNull(base)
                    val type=book.typeOf(row)
                    Text(row.name,style=MaterialTheme.typography.headlineSmall)
                    Text(type.name+" · версия "+type.version+" · "+type.role)
                    Text("Учёт в "+type.unit+if(type.individual) " · по экземплярам" else " · по количеству")
                    for(f in book.template(type).fields.filterNot { it.hidden }) {
                        val value=book.values[row.id]?.get(f.key)
                        if(!value.isNullOrBlank()) Text(f.name+" · "+value+" "+f.unit)
                    }
                    if(row.price.isNotEmpty()) Text("Продажа · "+row.price+" ₽/"+row.priceUnit)
                    if(!archived) OutlinedButton({page="variant"}) {Text("Создать похожую")}
                    TextButton({write {dao.archiveVariant(row.id,!row.archived)}}) {
                        Text(if(row.archived) "Вернуть позицию" else "В архив")
                    }
                }
                else -> {
                    Text("Каталог",style=MaterialTheme.typography.headlineSmall)
                    Row {
                        TextButton({template=Template(ItemType(uid(),1,"","шт"),emptyList());page="template"}) {Text("+ Тип")}
                        TextButton({page="unit"}) {Text("+ Единица")}
                        TextButton({archived=!archived;selected="";query="";filters=emptyMap();sort=""}) {Text(if(archived) "Активные" else "Архив типов")}
                    }
                    if(active==null) { Text("Нет типов");return@Sheet }
                    Choice("Тип",active,types,{it.name}) {selected=it.id}
                    val t=book.template(active)
                    val fields=t.fields.filterNot { it.hidden }
                    fun change(copy:Boolean) {
                        val type=if(copy) active.copy(id=uid(),version=1,name=active.name+" · копия",archived=false)
                            else active.copy(version=active.version+1)
                        template=Template(type,t.fields)
                        page="template"
                    }
                    if(!archived) Button({base=null;page="variant"}) {Text("Новая позиция")}
                    Row {
                        if(!archived) TextButton({change(false)}) {Text("Настроить")}
                        TextButton({change(true)}) {Text("Копия")}
                        TextButton({write {
                            val v=active.version+1
                            dao.saveTemplate(Template(active.copy(version=v,archived=!archived),t.fields.map {it.copy(version=v)}))
                            selected="";filters=emptyMap();query="";sort=""
                        }}) {Text(if(archived) "Вернуть тип" else "Скрыть тип")}
                    }
                    Field(query,"Поиск по названию и свойствам") {query=it}
                    TextButton({withFilters=!withFilters}) {Text("Свойства и порядок · "+filters.count { it.value.isNotBlank() })}
                    if(withFilters) {
                        Choice("Порядок",sort,listOf("")+fields.map {it.key},{key->fields.find {it.key==key}?.name ?: "Название"}) {sort=it}
                        for(f in fields) {
                            val options=when(f.format) {
                                "Признак" -> listOf("Да","Нет")
                                "Выбор" -> f.options()
                                else -> emptyList()
                            }
                            val value=filters[f.key].orEmpty()
                            if(options.isNotEmpty()) Choice(f.name,value,listOf("")+options,{it.ifBlank {"Все"}}) {filters=filters+(f.key to it)}
                            else Field(value,f.name+" "+f.unit) {filters=filters+(f.key to it)}
                        }
                        TextButton({query="";filters=emptyMap();sort=""}) {Text("Сбросить")}
                    }
                    ToggleLabel("Архивные позиции",old) {old=it}
                    if(results==null) {LinearProgressIndicator();return@Sheet}
                    Text("Найдено · "+results.size)
                    key(request,text,filter,order,includeArchived) {
                        ReportPage(results) {row->
                            val attrs=book.values[row.id].orEmpty()
                            HorizontalDivider()
                            TextButton({base=row;page="details"}) {Text(row.name)}
                            val original=remember(book,row.version) {book.template(book.typeOf(row))}
                            Text(original.fields.filterNot { it.hidden }.mapNotNull { f ->
                                attrs[f.key]?.takeIf { it.isNotBlank() }?.let { it+" "+f.unit }
                            }.joinToString(" · "))
                        }
                    }
                }
            }
        }
    }
}
