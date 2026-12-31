package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.time.LocalDate
import java.math.RoundingMode
import kotlinx.coroutines.launch

val activities=listOf("Производство","Услуга","Закупка","Дорога","Упаковка","Доставка","Консультация","Общение")
fun todayLabel()=dateLabel(LocalDate.now().toString())

@Composable
fun TimeForm(ref:String,logs:List<WorkLog>,save:(WorkLog)->Unit) {
    var day by remember {mutableStateOf(todayLabel())}
    var activity by remember {mutableStateOf(activities.first())}
    var hours by remember {mutableStateOf("")}
    var minutes by remember {mutableStateOf("")}
    var note by remember {mutableStateOf("")}
    var reference by remember {mutableStateOf(ref)}
    var error by remember {mutableStateOf(false)}
    if(ref.isBlank()) Field(reference,"Заказ, работа или документ") {reference=it}
    Field(day,"Дата работы") {day=it}
    Choice("Вид",activity,(activities+logs.map {it.activity}).distinct(),{it}) {activity=it}
    Field(activity,"Название работы") {activity=it}
    Field(hours,"Часы") {hours=it}
    Field(minutes,"Минуты") {minutes=it}
    Field(note,"Комментарий") {note=it}
    Button({
        try {
            val duration=if(hours.isBlank() && minutes.isBlank()) null else {
                val h=hours.ifBlank {"0"}.toInt()
                val m=minutes.ifBlank {"0"}.toInt()
                require(h in 0..24 && m in 0..59 && h*60+m in 1..1440)
                h*60+m
            }
            require(reference.isNotBlank() && activity.isNotBlank())
            save(WorkLog(uid(),reference,parseDate(day),activity,duration,note))
        } catch (_:Exception) {error=true}
    }) {Text("Записать работу")}
    if(error) Text("Укажите основание, дату, вид работы и корректное время или оставьте длительность пустой.")
}

private data class PendingStage(val record:Completion,val inputs:List<Usage>,val outputs:List<OutputPart>,val consumedOn:String)

@Composable
private fun CompletionForm(b:Production,targets:List<Target>,s:Stock,busy:Boolean,changed:(Boolean)->Unit,submit:(ProductionReview)->Unit) {
    val outputs=targets.filter {it.role==OUTPUT}
    val initial=remember {outputs.map {OutputPart(it.variant,it.base)}}
    var parts by remember {mutableStateOf(initial)}
    var extras by remember {mutableStateOf(List(outputs.size) {""})}
    val active=remember(s,b) {s.active().filter {it.item.place in listOf(b.fromSite,b.toSite)}}
    val planned=targets.filter {it.role==INPUT}.map {it.variant}
    var day by remember {mutableStateOf(todayLabel())}
    var consumed by remember {mutableStateOf(emptyMap<String,String>())}
    var destination by remember {mutableStateOf(emptyMap<String,Int>())}
    var span by remember {mutableStateOf("")}
    var direct by remember {mutableStateOf("")}
    var note by remember {mutableStateOf("")}
    var estimate by remember {mutableStateOf(false)}
    var fromRolls by remember {mutableStateOf(false)}
    var totalLoss by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    var consumedOn by remember {mutableStateOf("")}
    var pending by remember {mutableStateOf<PendingStage?>(null)}
    val initialDate=remember {day}
    val dirty=day!=initialDate || consumed.isNotEmpty() || parts!=initial || extras.any {it.isNotEmpty()} ||
        span.isNotEmpty() || direct.isNotEmpty() || note.isNotEmpty() || totalLoss || consumedOn.isNotEmpty()
    SideEffect {changed(dirty)}
    var search by remember {mutableStateOf("")}
    var showExtras by remember {mutableStateOf(false)}
    fun name(id:String)=s.catalog.variants.first {it.id==id}.name
    Text("Фактический расход",style=MaterialTheme.typography.titleLarge)
    Field(day,if(totalLoss) "Дата подтверждения потери" else "Дата этапа") {day=it}
    Field(search,"Поиск по названию или партии") {search=it}
    ToggleLabel("Показать дополнительные материалы",showExtras) {showExtras=it}
    val lines=active.filter {x->consumed.containsKey(x.item.id) || ((x.item.variant in planned || showExtras) &&
        (name(x.item.variant)+" "+x.item.batch).contains(search,true))}
    if(lines.isEmpty()) Text("Нет доступных материалов. Проверьте склад или оформите закупку.")
    for(x in lines) key(x.item.id) {
        val id=x.item.id
        val v=s.catalog.variants.first {it.id==x.item.variant}
        val unit=s.catalog.typeOf(v).unit
        Text(v.name+" · "+x.quantity.label()+" "+unit+" · "+x.item.batch+" · "+id.take(6))
        ToggleLabel("Использовать",id in consumed) {yes->
            consumed=if(yes) consumed+(id to x.quantity.label()) else consumed-id
            destination=destination-id
        }
        if(id in consumed) {
            var rest by remember {mutableStateOf(false)}
            val used=consumed.getValue(id)
            var raw by remember(rest) {mutableStateOf(if(rest) runCatching {(x.quantity-number(used)).label()}.getOrDefault("") else used)}
            ToggleLabel("Ввести остаток",rest) {rest=it}
            Field(raw,if(rest) "Осталось, "+unit else "Расход, "+unit) {value->
                raw=value
                consumed=consumed+(id to if(rest) runCatching {(x.quantity-number(value)).label()}.getOrDefault("") else value)
            }
            Text(runCatching {"Расход "+used+" · остаток "+(x.quantity-number(used)).label()+" "+unit}.getOrDefault("Проверьте количество"))
            if(parts.size>1 && !totalLoss) Choice("Отнести на",destination[id] ?: -1,listOf(-1)+parts.indices,
                {if(it<0) "Общие затраты" else name(parts[it].variant)}) {destination=destination+(id to it)}
        }
    }
    HorizontalDivider()
    Text("Результат",style=MaterialTheme.typography.titleLarge)
    ToggleLabel("Списать всё в потери без выпуска",totalLoss) {totalLoss=it}
    if(totalLoss) {
        Field(consumedOn,"Дата расхода сырья · если раньше") {consumedOn=it}
        Text("Оставьте поле пустым, если даты совпадают. Остатки уменьшатся в день расхода, прибыль — в день подтверждения.")
    }
    if(totalLoss && extras.any {it.isNotBlank()}) Text("Доплаты за отдельные изделия не войдут в потери. Если эти расходы уже понесены, укажите их один раз в затратах этапа.")
    if(!totalLoss) parts.forEachIndexed { i,p->
        fun edit(v:OutputPart) {parts=parts.toMutableList().apply { set(i,v) }}
        Text(name(p.variant)+" · план "+outputs[i].base+" "+outputs[i].baseUnit)
        Field(p.quantity,"Выпущено") {edit(p.copy(quantity=it))}
        Field(p.length,"Длина изделия, м · при нарезке") {edit(p.copy(length=it,allowance=if(it.isBlank()) "" else p.allowance))}
        if(p.length.isNotBlank()) Field(p.allowance,"Припуск, м") {edit(p.copy(allowance=it))}
        if(parts.size>1) {
            if(p.length.isBlank()) Field(p.weight,"База затрат · по умолчанию количество") {edit(p.copy(weight=it))}
            Field(p.timeShare,"Вес для распределения времени · по умолчанию как затраты") {edit(p.copy(timeShare=it))}
        }
        Field(extras[i],"Прямые затраты выхода, ₽") {value->
            extras=extras.toMutableList().apply {set(i,value)}
            edit(p.copy(direct=runCatching {moneyOrZero(value)}.getOrDefault(-1L)))
        }
    }
    val primary=targets.first {it.role==INPUT}
    val cutting=!totalLoss && parts.any {it.length.isNotBlank()}
    val candidate=if(cutting) mainSpan(primary,active,consumed) else null
    val automatic=primary.baseUnit=="м" || (primary.baseUnit=="кг" && fromRolls)
    if(cutting && primary.baseUnit!="м") {
        if(primary.baseUnit=="кг") {
            ToggleLabel("Оценить метраж по расходу каждого рулона",fromRolls) {fromRolls=it}
            if(fromRolls) Text(candidate?.let {"Расход ≈ "+it+" м. Расчёт пропорционален весу."}
                ?: "Проверьте расход и длину всех выбранных рулонов или введите метраж вручную.")
        }
        if(!automatic) {
            Field(span,"Израсходовано метров всего") {span=it}
            ToggleLabel("Метраж оценочный",estimate) {estimate=it}
        }
    }
    val actual=if(!cutting) "" else if(automatic) candidate.orEmpty() else span
    val approximate=actual.isNotEmpty() && if(automatic) primary.baseUnit=="кг" else estimate
    val summary=if(cutting) runCatching {summarizeCut(actual,parts)}.getOrNull() else null
    val invalid=cutting && (summary==null || (automatic && candidate==null))
    if(summary!=null) {
        Text("Изделия · "+summary.finished+" м · припуски · "+summary.allowance+" м")
        if(summary.waste.isNotBlank()) Text("Потери · "+(if(approximate) "≈ " else "")+summary.waste+" м")
        else Text("Без метража расхода потери не определены")
    } else if(cutting) Text("Проверьте длину, припуск, количество и общий расход",color=MaterialTheme.colorScheme.error)
    Field(direct,"Дополнительные затраты этапа, ₽") {direct=it}
    Field(note,"Фактические настройки или причина потерь") {note=it}
    Button({
        try {
            val c=Completion(uid(),b.id,b.stage,parseDate(day),moneyOrZero(direct),note,actual,approximate,totalLoss=totalLoss)
            val used=consumed.map { (id,q)->Usage(c.id,id,q,if(totalLoss) -1 else destination[id] ?: -1) }
            pending=PendingStage(c,used,if(totalLoss) emptyList() else parts,
                if(totalLoss && consumedOn.isNotBlank()) parseDate(consumedOn) else c.day)
            error=""
        } catch(_:Exception) {error="Проверьте дату и затраты"}
    },enabled=!busy && !invalid && consumed.isNotEmpty()) {Text("Проверить и провести")}
    pending?.let {request->key(request.record.id) {
        val result by rememberLoad<Result<ProductionReview>>(b,request.record.id) {
            withContext(Dispatchers.Default) {runCatching {reviewProduction(b,request.record,request.inputs,request.outputs,targets,s,request.consumedOn)}}
        }
        val checked=result?.getOrNull()
        val failure=result?.exceptionOrNull()
        AlertDialog(onDismissRequest={pending=null},title={Text(if(totalLoss) "Списать без выпуска?" else "Проверка выпуска")},
            text={
                when {
                    checked!=null -> ProductionSummary(checked)
                    failure is ProductionIssue -> Text(failure.message.orEmpty())
                    failure!=null -> Text("Проверьте расход, точность количества, длину, доли времени и суммы.")
                    else -> LinearProgressIndicator()
                }
            },
            confirmButton={if(checked!=null) TextButton({pending=null;submit(checked)},enabled=!busy) {Text("Провести")}},
            dismissButton={TextButton({pending=null}) {Text("Вернуться")}})
    }}
    if(error.isNotBlank()) Text(error)
}

@Composable
private fun ProductionSummary(r:ProductionReview) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val c=r.record
        Text(dateLabel(c.day)+" · этап "+c.stage)
        if(c.totalLoss) Text(lossDates(r.consumptionDay,c.day))
        Text("Цены по экземплярам. Денежного списания не будет.")
        HorizontalDivider()
        for(x in r.raw) {
            Text(x.name+" · "+x.site+" · "+x.item.id.take(8),style=MaterialTheme.typography.titleSmall)
            Text("Расход "+x.quantity+" "+x.unit+" · остаток "+x.left+" "+x.unit)
            Text((if(x.directTo<0) "Общие затраты" else "Выпуск № "+(x.directTo+1))+" · "+rubles(x.cost))
        }
        if(c.span.isNotBlank()) Text("Расход по длине · "+(if(c.estimated) "≈ " else "")+c.span+" м")
        if(c.loss.isNotBlank()) Text("Потери · "+(if(c.estimated) "≈ " else "")+c.loss+" м")
        if(c.note.isNotBlank()) Text(c.note)
        Text("Дополнительно на этап · "+rubles(c.direct))
        if(!c.totalLoss) {
            HorizontalDivider()
            Text("На склад · "+r.site,style=MaterialTheme.typography.titleMedium)
            for((i,out) in r.output.withIndex()) {
                val part=r.parts[i]
                Text("№ "+(i+1)+" · "+out.name+" · "+part.quantity+" "+out.unit)
                if(part.direct!=0L) Text("В том числе доплата · "+rubles(part.direct))
                Text("Себестоимость выпуска · "+rubles(out.cost))
            }
        }
        HorizontalDivider()
        Text((if(c.totalLoss) "Потери за этап" else "Итого за этап")+" · "+rubles(r.total),
            style=MaterialTheme.typography.titleMedium)
        if(c.hasCutBreakdown) Text(c.wasteLabel(r.includedWaste))
        if(r.total==null) Text("Стоимость части сырья неизвестна. Количество будет учтено без полной оценки стоимости.")
    }
}

@Composable
fun WorkshopScreen(db:PilotDb,initial:String,close:()->Unit) {
    val dao=db.workshopDao()
    val scope=journalScope()
    var data by remember { mutableStateOf<ShopData?>(null) }
    var stock by remember { mutableStateOf<Stock?>(null) }
    var recipes by remember { mutableStateOf(emptyList<Recipe>()) }
    var selected by remember {mutableStateOf(initial)}
    var page by remember {mutableStateOf("view")}
    var dirty by remember(selected,page) {mutableStateOf(false)}
    var discard by remember(selected,page) {mutableStateOf(false)}
    var busy by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    suspend fun reload() {
        recipes=db.recipeDao().versions()
        stock=db.stockDao().snapshot(db.catalogDao().catalog())
        data=dao.data()
    }
    DisposableEffect(Unit) {
        val job=scope.launch {try {reload()} catch(_:Exception){error="Не удалось загрузить этапы"}}
        onDispose {job.cancel()}
    }
    fun write(action:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {action();reload();page="view";error=""}
            catch(e:Exception) {
                error=if(e is StageIssue || e is ProductionIssue || e.message=="Проверьте отрез, выход и остаток") e.message.orEmpty()
                else "Проверьте дату, расход по каждому материалу, остатки, выход и суммы. При полной потере укажите причину."
            } finally {busy=false}
        }
    }
    fun back() {
        if(busy) return
        error=""
        if(page=="complete" && dirty) {discard=true;return}
        if(page!="view") page="view" else if(selected.isNotEmpty() && selected!=initial) selected="" else close()
    }
    BackHandler {back()}
    if(discard) AlertDialog(onDismissRequest={discard=false},title={Text("Выйти без проведения?")},
        text={Text("Введённые количества и затраты будут потеряны. Остатки на складе не изменятся.")},
        confirmButton={TextButton({discard=false;page="view"}) {Text("Выйти без сохранения")}},
        dismissButton={TextButton({discard=false}) {Text("Продолжить ввод")}})
    key(selected,page,data) {
        Sheet {
            TextButton({back()}) {Text("Назад")}
            if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            val s=stock ?: return@Sheet
            val d=data ?: return@Sheet
            val b=d.batches.find {it.id==selected}
            val targets=d.plans.filter {it.batch==selected && it.stage==b?.stage}
            fun name(v:String)=s.catalog.variants.first {it.id==v}.name
            fun title(x:Production)=recipes.find {it.version==x.version && it.id==x.recipe}?.name.orEmpty()+
                " · "+x.qty+" · "+x.id.take(6)
            if(page=="time") TimeForm(b?.ref().orEmpty(),d.times) {write {dao.record(it)}}
            else if(page=="correct" && b!=null) {
                val last=d.stages.last {it.batch==b.id}
                StageEditor(dao,s,d,last) {review->write {db.applyStageReview(review)}}
            }
            else if(page=="complete" && b!=null) CompletionForm(b,targets,s,busy,{dirty=it}) {review->
                write {Workshop(db).confirm(review)}
            } else if(b==null) {
                Text("Работы и выпуск",style=MaterialTheme.typography.headlineSmall)
                for(x in d.batches) TextButton({selected=x.id}) {Text(title(x)+" · "+x.state)}
                Button({page="time"}) {Text("Добавить работу")}
                var rate by remember {mutableStateOf(d.goal?.let {display(it)}.orEmpty())}
                Field(rate,"Цель, ₽/ч · пусто для выключения") {rate=it}
                OutlinedButton({write {dao.rate(HourGoal(rate=rate.takeIf {it.isNotBlank()}?.let {minor(it)}))}}) {Text("Сохранить ставку")}
                var filter by remember {mutableStateOf("")}
                Field(filter,"Период · ГГГГ-ММ или ГГГГ-ММ-ДД") {filter=it}
                val times=d.times.filter {it.day.startsWith(filter)}
                for((kind,lines) in times.groupBy {it.activity}) {
                    val m=lines.sumOf {it.minutes?.toLong() ?: 0L}
                    Text(kind+" · "+m/60+" ч "+m%60+" мин · без времени "+lines.count {it.minutes==null})
                }
                for(log in times) Text(dateLabel(log.day)+" · "+log.activity+" · "+(log.minutes?.let {"$it мин"} ?: "Нет данных")+" · "+log.note)
            } else {
                Text(title(b),style=MaterialTheme.typography.titleLarge)
                Text(b.state+" · Этап "+b.stage+" · Версия "+b.version)
                if(b.orderRef.isNotBlank()) Text("Заказ "+b.orderRef)
                for(t in targets) Text("План · "+t.role+" · "+name(t.variant)+" · "+t.need+" "+t.unit)
                if(b.state!=FINISHED) {
                    OutlinedButton({write {dao.pause(b)}}) {Text(if(b.state==PAUSED) "Продолжить" else "Пауза")}
                    if(b.state==RUNNING) Button({page="complete"}) {Text("Завершить этап")}
                }
                Button({page="time"}) {Text("Записать время")}
                val minutes=d.minutesByItem(s)
                val history=d.stages.filter {it.batch==b.id}
                if(history.isNotEmpty()) OutlinedButton({page="correct"},enabled=!busy) {
                    Text("Исправить последний проведённый этап")
                }
                for(c in history) {
                    HorizontalDivider()
                    Text(dateLabel(c.day)+" · Этап "+c.stage+" · "+c.note,style=MaterialTheme.typography.titleMedium)
                    val movements=s.moves.filter {it.reference==c.id && (it.stageDebit || it.reason=="Выпуск")}
                    if(c.totalLoss) {
                        Text("Полная потеря")
                        movements.firstOrNull {it.reason==USE}?.let {Text(lossDates(it.day,c.day))}
                    }
                    for(m in movements) {
                        val item=s.items.first { it.id==m.item }
                        val q=(number(m.before)-number(m.after)).abs()
                        val unit=s.catalog.typeOf(s.catalog.variants.first {it.id==item.variant}).unit
                        Text(m.reason+" · "+name(item.variant)+" · "+q.label()+" "+unit+" · "+(m.amount?.let { display(it)+" ₽" } ?: "Стоимость неизвестна"))
                        if(m.reason=="Выпуск") {
                            m.amount?.let {Text("За единицу "+it.toBigDecimal().movePointLeft(2).divide(q,4,RoundingMode.HALF_UP).label()+" ₽")}
                            minutes[item.id]?.takeIf {it.signum()>0}?.let {Text("Доля работы "+it.setScale(2,RoundingMode.HALF_UP).label()+" мин")}
                        }
                    }
                    if(c.span.isNotEmpty()) {
                        Text("Потери "+(if(c.estimated) "≈ " else "")+c.loss+" м из "+c.span+" м")
                        if(c.hasCutBreakdown) {
                            val first=d.plans.first {it.batch==b.id && it.stage==c.stage && it.role==INPUT}
                            val costs=movements.filter {m->m.reason==USE && s.items.any {it.id==m.item && it.variant==first.variant}}.map {it.amount}
                            Text(c.wasteLabel(c.wasteShare(costs)))
                        }
                    }
                }
                for(t in d.times.filter {it.reference.startsWith("work/"+b.id+"/")})
                    Text(dateLabel(t.day)+" · "+t.activity+" · "+(t.minutes?.let {"$it мин"} ?: "Нет данных"))
            }
            if(busy) LinearProgressIndicator()
            if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun StageEditor(dao:WorkshopDao,s:Stock,d:ShopData,c:Completion,submit:(StageReview)->Unit) {
    val inputs by rememberLoad<List<Usage>>(dao,c) {dao.used(c.id)}
    val used=inputs ?: return
    val outputs=d.outputs.filter {it.action==c.id}
    val items=remember(s) {s.items.associateBy {it.id}}
    val main=d.plans.first {it.batch==c.batch && it.stage==c.stage && it.role==INPUT}
    var day by remember(c) {mutableStateOf(dateLabel(c.day))}
    var consumedOn by remember(c,s) {mutableStateOf(
        s.moves.firstOrNull {it.reference==c.id && it.stageDebit && it.day!=c.day}?.let {dateLabel(it.day)}.orEmpty()
    )}
    var span by remember(c) {mutableStateOf(c.span)}
    var estimated by remember(c) {mutableStateOf(c.estimated)}
    var basis by remember(c) {mutableStateOf(outputs.filter {it.length.isBlank()}.associate {it.item to it.weight})}
    var reason by remember(c) {mutableStateOf("")}
    var reviewed by remember(c) {mutableStateOf<StageReview?>(null)}
    var error by remember(c) {mutableStateOf("")}
    var quantities by remember(c) {mutableStateOf(used.associate {it.item to it.quantity}+
        outputs.associate {it.item to items.getValue(it.item).initial})}
    Text("Исправление этапа "+c.stage,style=MaterialTheme.typography.titleLarge)
    Text("Сохраняются состав, параметры, распределение времени и прямые затраты. Отдельные записи рабочего времени не переносятся.")
    Field(day,if(c.totalLoss) "Дата подтверждения потери" else "Дата расхода и выпуска") {day=it;reviewed=null}
    if(c.totalLoss) {
        Field(consumedOn,"Дата расхода сырья · если раньше") {consumedOn=it;reviewed=null}
        Text("Пустая дата расхода означает списание в день подтверждения.")
    }
    for((id,q) in quantities) {
        val x=items.getValue(id)
        val v=s.catalog.variants.single {it.id==x.variant}
        val label=if(used.any {it.item==id}) "Расход" else "Выпуск"
        Field(q,label+" · "+v.name+" · "+id.take(8)+" · "+s.catalog.typeOf(v).unit) {
            if(x.variant==main.variant && used.any {row->row.item==id} && main.baseUnit!="м" && quantities[id]!=it) {
                span=""
                estimated=false
            }
            quantities=quantities+(id to it)
            reviewed=null
        }
    }
    if(basis.size>1) for((id,weight) in basis) {
        Field(weight,"База распределения · "+id.take(8)) {basis=basis+(id to it);reviewed=null}
    }
    if(main.baseUnit!="м" && outputs.any {it.length.isNotBlank()}) {
        Field(span,"Подтвердите новый расход, м") {span=it;reviewed=null}
        ToggleLabel("Метраж оценочный",estimated) {estimated=it;reviewed=null}
        Text("При изменении веса проверьте длину заново. Без метража потери останутся неизвестными.")
    }
    Field(reason,"Причина исправления") {reason=it;reviewed=null}
    OutlinedButton({
        reviewed=null
        try {
            reviewed=reviewStage(s,d,c,used,StageChange(parseDate(day),quantities,span,estimated,reason,if(basis.size>1) basis else emptyMap(),
                if(c.totalLoss && consumedOn.isNotBlank()) parseDate(consumedOn) else parseDate(day)))
            error=""
        } catch(e:StageIssue) {error=e.message.orEmpty()}
          catch(_:Exception) {error="Проверьте дату и точность количества"}
    }) {Text("Проверить изменения")}
    if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
    reviewed?.let {r->
        for(line in r.effects) Text(line)
        Button({reviewed=null;submit(r)}) {Text("Подтвердить исправление")}
    }
}
