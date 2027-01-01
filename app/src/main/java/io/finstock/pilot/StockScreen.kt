package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.time.LocalDate
import kotlinx.coroutines.launch

@Composable
fun StockScreen(db:PilotDb,close:()->Unit) {
    val directory=androidx.compose.ui.platform.LocalContext.current.noBackupFilesDir
    val drafts=remember(directory) {IssueDraftFile(directory)}
    var saved by remember {mutableStateOf<IssueDraft?>(null)}
    var damaged by remember {mutableStateOf(false)}
    var issue by remember {mutableStateOf<IssueDraft?>(null)}
    val dao=db.stockDao()
    val scope=journalScope()
    var state by remember { mutableStateOf<Stock?>(null) }
    var mode by remember { mutableStateOf("list") }
    var problem by remember { mutableStateOf("") }
    var placeId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var selection by remember { mutableStateOf(setOf<String>()) }
    var focus by remember { mutableStateOf("") }
    var day by remember { mutableStateOf(dateLabel(LocalDate.now().toString())) }
    var busy by remember { mutableStateOf(false) }
    var descending by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf<StockDocument?>(null) }
    var zero by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    var criteria by remember {mutableStateOf(StockSelection())}
    suspend fun reload() {
        val catalog=db.catalogDao().catalog()
        try {
            saved=drafts.load()
            damaged=false
        } catch(e:kotlinx.coroutines.CancellationException) {throw e}
        catch(_:Exception) {saved=null;damaged=true}
        state=dao.snapshot(catalog)
    }
    DisposableEffect(Unit) {
        val job=scope.launch {
            try {
                db.catalogDao().seed()
                val default=db.journal().profile()?.location.orEmpty()
                if(default.isNotBlank() && dao.places().isEmpty()) dao.savePlace(Place(uid(),default))
                reload()
            } catch (_:Exception) { problem="Не удалось загрузить остатки." }
        }
        onDispose {job.cancel()}
    }
    fun write(action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {
                action()
                reload()
                mode="list";selection=emptySet();problem=""
            } catch (e:RelocationChanged) {
                mode="list";focus="";selection=emptySet()
                problem=e.message.orEmpty()
                runCatching {reload()}.onFailure {state=null;problem="Не удалось загрузить остатки."}
            } catch (e:ReversalConflict) {
                mode="list";focus="";selection=emptySet()
                problem=e.message.orEmpty()
                runCatching {reload()}.onFailure {state=null;problem="Не удалось загрузить остатки."}
            } catch (_:Exception) {
                problem="Изменения не сохранены. Проверьте склад, дату, количество и актуальный остаток."
            } finally {busy=false}
        }
    }
    fun changeDraft(action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {
                action()
                issue=null
                mode="list";focus="";selection=emptySet()
                problem=""
            } catch(e:kotlinx.coroutines.CancellationException) {throw e}
            catch(_:Exception) {
                problem="Не удалось изменить черновик. Проверьте свободное место или откройте склад заново."
            } finally {busy=false}
        }
    }
    fun submitDraft(row:IssueDraft,approved:Boolean) {
        if(busy) return
        busy=true
        scope.launch {
            try {
                dao.issueReviewed(row,approved)
                issue=null
                selection=emptySet()
                mode="list";day=row.day;focus=""
                placeId=row.place;all=false
                problem=""
                val previous=saved
                if(previous!=null && previous.action==row.action) {
                    try {drafts.clear(previous)}
                    catch(e:kotlinx.coroutines.CancellationException) {throw e}
                    catch(_:Exception) {problem="Выбытие проведено. Черновик не удалён."}
                }
                try {reload()}
                catch(e:kotlinx.coroutines.CancellationException) {throw e}
                catch(_:Exception) {state=null;problem="Выбытие проведено. Откройте склад заново."}
            } catch(e:kotlinx.coroutines.CancellationException) {throw e}
            catch(e:StaleIssue) {
                problem=e.message.orEmpty()
                runCatching {reload()}.onFailure {problem="Откройте склад заново и сверьте остатки."}
            } catch(_:Exception) {
                problem="Выбытие не записано. Проверьте дату, количество и место на устройстве."
            } finally {busy=false}
        }
    }
    fun back() {
        if(busy) return
        problem=""
        when {
            issue!=null -> issue=null
            mode!="list" -> mode="list"
            focus.isNotEmpty() -> {focus="";selection=emptySet()}
            else -> close()
        }
    }
    val source=opened
    if(source!=null) {
        fun returnToHistory() {
            opened=null
            busy=true
            selection=emptySet()
            scope.launch {
                try {reload();problem=""}
                catch(_:Exception) {state=null;problem="Не удалось обновить остатки. Откройте склад заново."}
                finally {busy=false}
            }
        }
        when {
            source.bill!=null -> TradeScreen(db,initialBill=source.bill) {returnToHistory()}
            source.production!=null -> WorkshopScreen(db,source.production) {returnToHistory()}
            source.sale!=null -> SalesScreen(db,source.sale) {returnToHistory()}
        }
        return
    }
    BackHandler {back()}
    key(mode,focus,issue?.action) {
        Sheet {
            TextButton({back()}) {Text("Назад")}
            Text("Склад",style=MaterialTheme.typography.headlineSmall)
            if(problem.isNotBlank()) Text(problem,color=MaterialTheme.colorScheme.error)
            val book=state ?: return@Sheet
            val form=issue
            if(form!=null) {
                if(book.moves.any {it.action==form.action}) {
                    Text("Это выбытие уже записано. Вернитесь к списку.")
                    return@Sheet
                }
                val previous=saved
                IssueEditor(book,form,busy,!damaged && (previous==null || previous.action==form.action),
                    edit={if(!busy) {issue=it;problem=""}},
                    save={changeDraft {drafts.save(previous,form);saved=form}},
                    post={approve->submitDraft(form,approve)})
                return@Sheet
            }
            if(mode=="list" && focus.isEmpty()) {
                IssueResume(saved,damaged,book,busy,{issue=it;problem=""}) {
                    val previous=saved
                    changeDraft {drafts.clear(previous);saved=null;damaged=false}
                }
            }
            val sites=book.places.filterNot { it.archived }
            val site=sites.find { it.id==placeId } ?: sites.firstOrNull()
            val catalog=book.catalog
            if(mode=="places" || site==null) {
                var name by remember { mutableStateOf("") }
                Field(name,"Название места") {name=it}
                Button({write {
                    val id=uid()
                    dao.savePlace(Place(id,name));placeId=id;all=false
                }},enabled=name.isNotBlank()) {Text("Создать склад")}
                for(p in book.places) {
                    HorizontalDivider()
                    Text(p.name+if(p.archived) " · в архиве" else if(p.primary) " · основной" else "")
                    Row {
                        if(!p.archived && !p.primary) TextButton({write {dao.savePlace(p.copy(primary=true));placeId=p.id}}) {Text("Основной")}
                        TextButton({write {dao.savePlace(p.copy(archived=!p.archived));placeId=null}}) {Text(if(p.archived) "Вернуть" else "Скрыть")}
                    }
                }
                return@Sheet
            }
            if(mode=="intake") {
                ReceiveForm(book,site) { action,v,date,batch,kind,lines->
                    write {dao.receive(action,v.id,site.id,date,batch,kind,lines);day=dateLabel(date)}
                }
                return@Sheet
            }
            val date=runCatching { parseDate(day) }.getOrNull()
            if(mode=="history") {
                val row=book.items.first { it.id==history }
                Text("№ "+row.id)
                Text(book.moves.firstOrNull {it.item==row.id}?.rollLabel() ?: ("Партия · "+row.batch.ifBlank {"не указана"}))
                Text("Начальное количество · "+row.original)
                Text("Стоимость · "+(row.cost?.let {display(it)+" ₽"} ?: "неизвестна"))
                if(row.source==START_STOCK && row.cost==null) {
                    val group=remember(book,row.id) {book.openingGroup(row.id)}
                    if(group!=null) {
                        var together by remember {mutableStateOf(false)}
                        OutlinedButton({together=!together},enabled=!busy) {
                            Text(if(together) "К одному экземпляру" else "Стоимость всей партии · "+group.rows.size+" экз.")
                        }
                        if(together) {
                            val variant=catalog.variants.single {it.id==row.variant}
                            Text(if(group.rollSites.isEmpty()) variant.name+" · "+book.places.single {it.id==row.place}.name
                                else variant.name+" · складов "+group.rollSites.distinct().size)
                            OpeningGroupForm(group,catalog.typeOf(variant).unit,busy) {total,proof->
                                write {db.completeOpeningGroup(group,total,proof)}
                            }
                            return@Sheet
                        }
                    }
                    var value by remember {mutableStateOf("")}
                    var reason by remember {mutableStateOf("")}
                    var confirmed by remember {mutableStateOf(false)}
                    Text("Укажите фактическую стоимость за всё исходное количество. Зависимые выпуски и прибыль будут пересчитаны, деньги на счетах не изменятся.")
                    Field(value,"Начальная стоимость целиком, ₽") {value=it;confirmed=false}
                    Field(reason,"Источник или основание") {reason=it;confirmed=false}
                    ToggleLabel("Проверил сумму и основание",confirmed) {confirmed=it}
                    Button({write {db.completeOpeningCost(row.id,minor(value),reason)}},
                        enabled=!busy && confirmed && reason.isNotBlank() && runCatching {minor(value)>0}.getOrDefault(false)) {
                        Text("Внести стоимость")
                    }
                }
                if(row.measured.isNotEmpty()) Text("Измерено · "+row.measured+" м")
                if(row.estimated.isNotEmpty()) Text(row.method+" · "+row.estimated+" м")
                if(row.measured.isNotEmpty() && row.estimated.isNotEmpty()) {
                    val delta=row.measured.replace(',','.').toBigDecimalOrNull()?.let {m->row.estimated.replace(',','.').toBigDecimalOrNull()?.let {m-it}}
                    if(delta!=null) Text("Измерение минус оценка · "+delta.label()+" м")
                }
                if(row.parameters.isNotEmpty()) Text(row.parameters)
                if(row.note.isNotEmpty()) Text(row.note)
                var links by remember(history,book) {mutableStateOf(emptyMap<String,StockDocument>())}
                LaunchedEffect(history,book) {
                    try {links=dao.documents(history).associateBy {it.movement}}
                    catch(_:kotlinx.coroutines.CancellationException) {return@LaunchedEffect}
                    catch(_:Exception) {problem="Не удалось открыть список документов"}
                }
                val events=book.moves.filter {it.item==history && (date==null || it.day<=date)}.asReversed()
                val latest=events.firstOrNull()
                if(latest!=null && latest.standaloneIssue) {
                    var confirm by remember(latest.id) {mutableStateOf(false)}
                    TextButton({confirm=true},enabled=!busy) {Text("Отменить последнее выбытие")}
                    if(confirm) StockReversalDialog(book,latest,{confirm=false}) {reviewed->
                        confirm=false
                        write {dao.reverseIssue(latest.action,reviewed.size,reviewed)}
                    }
                }
                for(m in events) {
                    HorizontalDivider()
                    Text(dateLabel(m.day)+" · "+m.reasonLabel)
                    if(m.reason==RELOCATE) {
                        val from=book.places.first {it.id==m.fromPlace}
                        val to=book.places.first {it.id==m.place}
                        Text(from.name+" → "+to.name+" · "+m.after+" "+catalog.typeOf(catalog.variants.first {it.id==row.variant}).unit)
                        Text("Стоимость при перемещении · "+rubles(row.costBetween(number(m.after),java.math.BigDecimal.ZERO)))
                        Text(m.action,style=MaterialTheme.typography.bodySmall)
                    } else {
                        Text(m.before+" → "+m.after+" · "+(m.amount?.let { display(it)+" ₽" } ?: "Стоимость неизвестна"))
                        Text(m.reference.ifBlank { m.action },style=MaterialTheme.typography.bodySmall)
                    }
                    links[m.id]?.let {link->
                        TextButton({opened=link},enabled=!busy) {Text(link.caption)}
                    }
                }
                return@Sheet
            }
            if(mode=="list") {
                Choice("Место",if(all) "" else site.id,listOf("")+sites.map { it.id },
                    {id->sites.find { it.id==id }?.name ?: "Все склады"}) {
                    all=it.isBlank();placeId=it;selection=emptySet()
                }
                Row {
                    if(!all) Button({mode="intake"}) {Text("Приход")}
                    TextButton({mode="places"}) {Text("Места хранения")}
                }
                Field(day,"На дату") {day=it;selection=emptySet()}
                ToggleLabel("Показывать выбывшие",zero) {zero=it}
            }
            if(date==null) {Text("Введите дату в формате ДД.ММ.ГГГГ");return@Sheet}
            val available=remember(book,date,all,site.id,zero) {
                book.on(date).filter { (all || it.item.place==site.id) && (zero || it.quantity.signum()>0) }
            }
            val product=catalog.variants.find { it.id==focus }
            if(product==null) {
                Field(query,"Поиск по названию и свойствам") {query=it}
                StockFilters(catalog,criteria) {criteria=it;selection=emptySet()}
            }
            val groups=remember(book,available,criteria,query) {
                try {criteria.groups(book,available,query)} catch(_:IllegalArgumentException) {null}
            }
            if(groups==null) {Text("Проверьте границы остатка. Укажите неотрицательные числа от меньшего к большему.");return@Sheet}
            if(product==null) {
                if(available.isEmpty()) Text("На эту дату остатков нет")
                else if(groups.isEmpty()) Text("Нет совпадений по заданным условиям")
                for((variant,group) in groups) {
                    val label=book.label(variant)
                    val type=catalog.typeOf(variant)
                    val sum=group.fold(java.math.BigDecimal.ZERO) { a,item->a+item.quantity }
                    HorizontalDivider()
                    TextButton({focus=variant.id;selection=emptySet()}) {Text(variant.name)}
                    Text(label)
                    Text((if(type.individual) group.count { it.quantity.signum()>0 }.toString()+" экз. · " else "")+sum.label()+" "+type.unit)
                }
                return@Sheet
            }
            val type=catalog.typeOf(product)
            val rows=groups.firstOrNull {it.first.id==product.id}?.second.orEmpty()
                .sortedBy { it.quantity }.let { if(descending) it.asReversed() else it }
            if(criteria!=StockSelection()) Text("Показаны только остатки по отбору · "+rows.size)
            val chosen=rows.filter { it.item.id in selection && it.quantity.signum()>0 }
            Text(book.label(product),style=MaterialTheme.typography.titleMedium)
            if(mode=="move") {
                val destinations=sites.filter {it.id!=site.id}
                if(chosen.isEmpty() || destinations.isEmpty() || all) Text("Выберите экземпляры и другой действующий склад.")
                else if(chosen.any {unit->book.moves.lastOrNull {it.item==unit.item.id}!=unit.events.last()})
                    Text("После даты отбора есть другие движения. Вернитесь к списку и выберите дату последнего движения или позже.")
                else RelocationForm(site,destinations,chosen,type.unit,date,busy) {request->
                    write {
                        dao.relocate(request)
                        placeId=request.destination.id
                        focus=""
                        all=false
                        day=dateLabel(request.day)
                    }
                }
                return@Sheet
            }
            ToggleLabel("Сначала большие",descending) {descending=it}
            if(chosen.isNotEmpty()) {
                StockOffer(db,book,product,chosen,date)
                if(!all) Button({issue=IssueDraft.start(site.id,product.id,day,chosen);problem=""},enabled=!busy) {Text("Оформить выбытие")}
                else Text("Для выбытия или перемещения выберите один склад.")
                if(!all && sites.size>1) OutlinedButton({mode="move";problem=""},enabled=!busy) {
                    Text("Переместить на другой склад")
                }
            }
            Row {
                TextButton({ selection=rows.filter { it.quantity.signum()>0 }.map { it.item.id }.toSet() }) {Text("Выбрать все")}
                TextButton({selection=emptySet()}) {Text("Снять выбор")}
            }
            for(row in rows) {
                val item=row.item
                val name=book.places.first { it.id==item.place }.name
                HorizontalDivider()
                if(row.quantity.signum()>0) ToggleLabel(row.quantity.label()+" "+type.unit+" · "+name,item.id in selection) {
                    selection=if(it) selection+item.id else selection-item.id
                } else Text("Выбыл · "+name)
                row.events.first().rollLabel()?.let {Text(it)}
                Text(dateLabel(row.events.first().day)+" · "+(row.remainingCost?.let {display(it)+" ₽"} ?: "Стоимость неизвестна"))
                if(item.measured.isNotBlank() || item.estimated.isNotBlank()) Text("При поступлении "+item.measured.ifBlank { "≈ "+item.estimated }+" м")
                TextButton({history=item.id;mode="history"}) {Text("История · "+item.id.take(8))}
            }
        }
    }
}

@Composable
private fun RelocationForm(from:Place,destinations:List<Place>,chosen:List<OnHand>,unit:String,
                           date:String,busy:Boolean,submit:(Relocation)->Unit) {
    var destination by remember {mutableStateOf(destinations.first())}
    var raw by remember {mutableStateOf(dateLabel(date))}
    var confirm by remember(destination,raw,chosen) {mutableStateOf(false)}
    val token=remember {uid()}
    Text("Перемещение со склада «"+from.name+"»",style=MaterialTheme.typography.titleLarge)
    Choice("Куда",destination,destinations,{it.name}) {destination=it}
    Field(raw,"Дата перемещения") {raw=it}
    val day=runCatching {parseDate(raw)}.getOrNull()
    val first=chosen.maxOf {it.events.last().day}
    if(day==null || day<first) Text("Укажите дату с "+dateLabel(first)+".",color=MaterialTheme.colorScheme.error)
    Text("Переходит весь остаток каждого выбранного экземпляра. Номер, количество и себестоимость сохраняются. Счета не меняются.")
    Text("Экземпляров · "+chosen.size+" · всего "+chosen.sumOf {it.quantity}.label()+" "+unit)
    ReportPage(chosen) {row->
        Text(row.item.id.take(8)+" · "+row.quantity.label()+" "+unit+" · "+rubles(row.remainingCost))
    }
    ToggleLabel("Подтверждаю перемещение в «"+destination.name+"»",confirm) {confirm=it}
    Button({submit(Relocation(token,from,destination,requireNotNull(day),chosen))},
        enabled=!busy && confirm && day!=null && day>=first) {Text("Записать перемещение")}
}

@Composable
private fun OpeningGroupForm(group:OpeningGroup,unit:String,busy:Boolean,save:(Long,String)->Unit) {
    var value by remember(group) {mutableStateOf("")}
    var reason by remember(group) {mutableStateOf("")}
    var approved by remember(group,value,reason) {mutableStateOf(false)}
    Text("Исходное количество · "+group.initial.label()+" "+unit)
    if(group.rows.any {row->row.events.any {it.reason==RELOCATE}})
        Text("Склады указаны на дату поступления. Перемещение сохраняет долю экземпляра в общей стоимости.")
    if(group.rollSites.isEmpty())
        Text("Включены все экземпляры одного поступления, даже выбывшие и скрытые отбором. Остатки показаны после всех движений.")
    else Text("Сумма относится ко всей строке блокнота на всех складах. Включены и выбывшие рулоны. Проверьте, что документ охватывает всю строку.")
    Text("Распределение пропорционально исходному количеству. Используйте его только при общей цене за единицу. Если цены различаются, введите сумму каждого экземпляра отдельно.")
    Field(value,"Стоимость всей партии, ₽") {value=it}
    Field(reason,"Документ или основание") {reason=it}
    val preview=remember(group,value) {
        runCatching {val total=minor(value);total to group.portions(total)}.getOrNull()
    }
    if(value.isNotBlank() && preview==null) Text("Проверьте итог. На каждый экземпляр должно приходиться не меньше копейки.",
        color=MaterialTheme.colorScheme.error)
    for((i,row) in group.rows.withIndex()) {
        HorizontalDivider()
        if(group.rollSites.isNotEmpty()) Text(group.rollSites[i]+
            if(row.item.measured.isBlank()) "" else " · "+row.item.measured+" м")
        Text("№ "+(i+1)+" · "+row.item.id.take(8)+" · "+row.item.initial+" "+unit+" · осталось "+row.quantity.label()+" "+unit)
        if(preview!=null) {
            val cost=preview.second[i]
            val priced=row.item.copy(cost=cost)
            val left=priced.costBetween(row.quantity,java.math.BigDecimal.ZERO)
            Text("Стоимость · "+rubles(cost)+" · в остатке "+rubles(requireNotNull(left)))
        }
    }
    if(preview!=null) {
        Text("По документу · "+rubles(preview.first))
        Text("После записи изменятся затраты и зависимые расчёты. Счета останутся прежними. Повторный ввод для этой партии закроется.")
        ToggleLabel("Проверил все экземпляры и распределение",approved) {approved=it}
        Button({save(preview.first,reason)},enabled=!busy && approved && reason.isNotBlank()) {
            Text("Записать стоимость партии")
        }
    }
}
