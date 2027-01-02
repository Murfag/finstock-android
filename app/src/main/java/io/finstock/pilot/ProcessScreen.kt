package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch

data class SupplyRequest(val row:Projection,val place:String,val order:String)

@Composable
private fun RuleEditor(initial:Rule,c:Catalog,done:(Rule)->Unit) {
    var r by remember { mutableStateOf(initial) }
    val products=c.variants.filter { !it.archived && c.typeOf(it).role!="Услуга" }
    val variant=products.find { it.id==r.variant }
    Text(r.role,style=MaterialTheme.typography.titleLarge)
    Field(r.name,if(r.role==PARAM) "Имя в формуле · без пробелов" else "Название") {r=r.copy(name=it)}
    if(r.role!=STAGE) {
        Choice(if(r.role==PARAM) "Взять из карточки" else "Позиция",variant,listOf(null)+products,
            {v->v?.let { it.name+" · "+c.typeOf(it).unit } ?: "Не выбрано"}) {v->
            r=r.copy(variant=v?.id.orEmpty(),property="",unit=r.unit.ifBlank {
                if(r.role!=PARAM && v!=null) c.typeOf(v).unit else ""
            })
        }
        if(r.role==PARAM && variant!=null) {
            val fields=c.template(c.typeOf(variant)).fields.filter { it.format in listOf("Число","Расчёт") }
            Choice("Свойство",fields.find {it.key==r.property},listOf(null)+fields,
                {it?.name ?: "Ввести вручную"}) {r=r.copy(property=it?.key.orEmpty(),unit=it?.unit.orEmpty())}
        }
        if(r.property.isBlank()) {
            Choice("Единица",r.unit,(if(r.role==PARAM) listOf("") else emptyList())+c.units.map {it.symbol},
                {it.ifBlank {"Число"}}) {r=r.copy(unit=it)}
            Field(r.formula,if(r.role==PARAM) "Значение или формула" else "На единицу заказа · число или формула") {r=r.copy(formula=it)}
            Text("Знаки + − × ÷ и скобки. qty — объём плана. Расход на единицу умножается на него автоматически.")
        }
        if(r.role==PARAM) {
            Field(r.minimum,"Минимум") {r=r.copy(minimum=it)}
            Field(r.maximum,"Максимум") {r=r.copy(maximum=it)}
        } else {
            Field(r.once,"Разово на запуск") {r=r.copy(once=it)}
            val unit=variant?.let {c.typeOf(it).unit}.orEmpty()
            if(r.role==INPUT) Field(r.lot,"Кратность закупки · "+unit) {r=r.copy(lot=it)}
            if(r.unit=="м" && unit=="кг") Field(r.factor,"Погонных метров в кг") {r=r.copy(factor=it)}
        }
    }
    Field(r.hint,"Указания, настройки оборудования") {r=r.copy(hint=it)}
    Button({done(r)},enabled=r.name.isNotBlank()) {Text("Применить")}
}

@Composable
fun ProcessScreen(db:PilotDb,orderId:String="",amount:String="1",requestedVariant:String="",close:()->Unit) {
    val dao=db.recipeDao()
    val scope=journalScope()
    var stock by remember { mutableStateOf<Stock?>(null) }
    var versions by remember {mutableStateOf(emptyList<Recipe>())}
    var suggested by remember {mutableStateOf(emptyList<Recipe>())}
    var automatic by remember {mutableStateOf(false)}
    var plan by remember {mutableStateOf<ProcessPlan?>(null)}
    var openedDraft by remember {mutableStateOf<ProcessPlan?>(null)}
    var qty by remember {mutableStateOf(amount)}
    var order by remember {mutableStateOf(orderId)}
    var place by remember {mutableStateOf("")}
    var selection by remember {mutableStateOf<Rule?>(null)}
    var pos by remember {mutableIntStateOf(0)}
    var problem by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    var rows by remember {mutableStateOf(emptyList<Projection>())}
    var request by remember {mutableStateOf<SupplyRequest?>(null)}
    var batch by remember {mutableStateOf<String?>(null)}
    var exit by remember {mutableStateOf(false)}
    var dirty by remember {mutableStateOf(false)}
    fun update(next:ProcessPlan) {plan=next;rows=emptyList();problem="";dirty=true}
    suspend fun reload(firstOpen:Boolean=false) {
        versions=dao.versions()
        suggested=if(requestedVariant.isBlank()) emptyList() else dao.matching(requestedVariant)
        val snapshot=db.stockDao().snapshot(db.catalogDao().catalog())
        stock=snapshot
        val valid=snapshot.places.filterNot {it.archived}
        if(valid.none {it.id==place}) place=valid.firstOrNull()?.id.orEmpty()
        val only=suggested.singleOrNull()
        if(firstOpen && only!=null && place.isNotBlank()) {
            val candidate=ProcessPlan(only,dao.rules(only.id,only.version))
            val projection=runCatching {candidate.evaluate(amount,snapshot,place)}.getOrNull()
            if(projection!=null) {
                val net=projection.filter {it.rule.variant==requestedVariant}.fold(java.math.BigDecimal.ZERO) {sum,r->
                    if(r.rule.role==OUTPUT) sum+r.base else sum-r.base
                }
                if(net.compareTo(number(amount))==0) {
                    automatic=true
                    plan=candidate
                }
            }
        }
    }
    fun perform(block:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try {problem="";block()}
            catch(e:kotlinx.coroutines.CancellationException) {throw e}
            catch(_:RecipeDraftChanged) {
                problem="Черновик изменился. Сохраните правки как копию или заново откройте черновик."
            }
            catch(_:Exception) {problem="Проверьте версию, параметры и позиции. На каждом этапе нужны материал и выход."}
            finally {busy=false}
        }
    }
    fun openVersion(v:Recipe) {
        perform {
            val source=if(v.draft) dao.readDraft(v.id) ?: throw RecipeDraftChanged()
                else ProcessPlan(v,dao.rules(v.id,v.version))
            openedDraft=source.takeIf {v.draft}
            automatic=false
            dirty=false
            rows=emptyList()
            plan=source
        }
    }
    DisposableEffect(Unit) {
        val job=scope.launch {try {reload(firstOpen=true)} catch(_:Exception) {problem="Ошибка чтения шаблонов"}}
        onDispose {job.cancel()}
    }
    val selectedBatch=batch
    if(selectedBatch!=null) {
        WorkshopScreen(db,selectedBatch) {batch=null;rows=emptyList();perform {reload()}}
        return
    }
    val purchase=request
    if(purchase!=null) {
        TradeScreen(db,purchase) {request=null;rows=emptyList();perform {reload()}}
        return
    }
    fun leave() {openedDraft=null;automatic=false;plan=null;rows=emptyList();exit=false;dirty=false;order=orderId;qty=amount;problem=""}
    fun back() {
        if(busy) return
        when {
            selection!=null->selection=null
            rows.isNotEmpty()->rows=emptyList()
            plan==null->close()
            dirty->exit=true
            else->leave()
        }
    }
    BackHandler {back()}
    if(exit) AlertDialog(onDismissRequest={exit=false},title={Text("Выйти без сохранения?")},
        confirmButton={TextButton({leave()}) {Text("Выйти")}},dismissButton={TextButton({exit=false}) {Text("Вернуться")}})
    val p=plan
    val current=selection
    key(p?.template?.id,p?.template?.version,current!=null,rows.isNotEmpty()) {
        Sheet {
            TextButton({back()}) {Text("Назад")}
            if(problem.isNotEmpty()) Text(problem,color=MaterialTheme.colorScheme.error)
            val s=stock ?: return@Sheet
            if(busy) {LinearProgressIndicator();return@Sheet}
            val requested=s.catalog.variants.find {it.id==requestedVariant}
            if(requested!=null) {
                val unit=s.catalog.typeOf(requested).unit
                Text("Заказ "+orderId.take(6)+" · "+requested.name+" · требуется "+amount+" "+unit)
            }
            if(p==null) {
                Text("Производство",style=MaterialTheme.typography.headlineSmall)
                if(suggested.isNotEmpty()) {
                    Text("Выпускают позицию заказа",style=MaterialTheme.typography.titleMedium)
                    for(v in suggested) TextButton({openVersion(v)}) {
                        Text(v.name+" · версия "+v.version)
                    }
                } else if(requested!=null) Text("Нет сохранённых процессов с таким выходом")
                Button({batch=""}) {Text("Работы и выпуск")}
                Button({update(ProcessPlan(Recipe(uid(),0,""),emptyList()))}) {Text("Новый процесс")}
                Text("Стартовые шаблоны",style=MaterialTheme.typography.titleMedium)
                processExamples().forEach { example->
                    OutlinedButton({update(example.copy(template=example.template.copy(id=uid(),version=0)))}) {Text(example.template.name)}
                }
                if(versions.any {it !in suggested}) Text("Мои версии",style=MaterialTheme.typography.titleMedium)
                for(v in versions.filterNot {it in suggested}) {
                    TextButton({openVersion(v)}) {
                        Text(v.name+" · "+if(v.draft) "черновик" else "версия "+v.version)
                    }
                }
                return@Sheet
            }
            if(current!=null) {
                RuleEditor(current,s.catalog) {r->
                    val list=p.rules.toMutableList()
                    if(pos==list.size) list.add(r) else list[pos]=r
                    update(p.copy(rules=list));selection=null
                }
                return@Sheet
            }
            if(rows.isNotEmpty()) {
                Text(p.template.name+" · "+qty,style=MaterialTheme.typography.titleLarge)
                Text("План без списания со склада")
                if(!dirty && p.template.version>0) {
                    var dest by remember {mutableStateOf(place)}
                    val sites=s.places.filterNot {it.archived}
                    Choice("Склад выпуска",dest,sites.map {it.id},{id->sites.first {it.id==id}.name}) {dest=it}
                    val output=rows.filter {it.rule.role==OUTPUT && it.rule.variant==requestedVariant}
                        .fold(java.math.BigDecimal.ZERO) {sum,r->sum+r.base}
                    val input=rows.filter {it.rule.role==INPUT && it.rule.variant==requestedVariant}
                        .fold(java.math.BigDecimal.ZERO) {sum,r->sum+r.base}
                    val mismatch=requested!=null && (output-input).compareTo(number(amount))!=0
                    var approved by remember(rows,requestedVariant) {mutableStateOf(false)}
                    if(mismatch) {
                        Text("Изменение запаса «"+requested.name+"» по этому плану · "+(output-input).label()+
                            " "+s.catalog.typeOf(requested).unit+". Проверьте шаблон и объём.")
                        ToggleLabel("Подтверждаю отличие от потребности заказа",approved) {approved=it}
                    }
                    Button({perform {
                        val b=Production(uid(),p.template.id,p.template.version,qty,place,dest,order)
                        Workshop(db).start(b)
                        leave();batch=b.id
                    }},enabled=!mismatch || approved) {Text("Запустить производство")}
                } else Text("Для запуска сохраните версию и откройте её из списка.")
                for(row in rows) {
                    val r=row.rule
                    HorizontalDivider()
                    Text("Этап "+row.stage+" · "+r.role+" · "+s.catalog.variants.first {it.id==r.variant}.name)
                    Text(row.need.label()+" "+r.unit+if(r.unit!=row.baseUnit) " ≈ "+row.base.setScale(2,java.math.RoundingMode.HALF_UP).label()+" "+row.baseUnit else "")
                    if(r.role==INPUT) {
                        Text("Доступно "+row.available.label()+" "+r.unit+" · дефицит "+row.deficit.label()+" "+r.unit)
                        if(row.purchase.signum()>0) Button({request=SupplyRequest(row,place,order)}) {
                            Text("Закупить "+row.purchase.label()+" "+row.baseUnit)
                        }
                    }
                }
                return@Sheet
            }
            if(automatic && !dirty) {
                Text("Подобран процесс по позиции заказа")
                TextButton({leave()}) {Text("Выбрать другой процесс")}
            }
            val h=p.template
            val otherDraft=versions.firstOrNull {it.id==h.id && it.draft && !h.draft}
            val historical=h.version>0 && versions.any {it.id==h.id && it.version>h.version}
            Text(when {
                h.draft->"Черновик процесса"
                h.version==0->"Шаблон"
                else->"Версия "+h.version
            },style=MaterialTheme.typography.titleLarge)
            if(otherDraft!=null) {
                Text("У процесса уже есть черновик. Чтобы сохранить оба варианта, создайте копию.")
                if(!dirty) TextButton({openVersion(otherDraft)}) {Text("Открыть черновик")}
            } else if(historical) {
                Text("Есть более новая версия. Сохранить изменения можно в копии.")
            }
            Field(h.name,"Процесс") {update(p.copy(template=h.copy(name=it)))}
            Field(h.comment,"Примечание") {update(p.copy(template=h.copy(comment=it)))}
            val places=s.places.filterNot {it.archived}
            Choice("Склад",place,places.map {it.id},{id->places.find {it.id==id}?.name ?: "Создайте склад"}) {place=it}
            Field(qty,"Объём плана") {qty=it}
            if(orderId.isBlank()) Field(order,"Заказ") {order=it}
            fun checkPlan():List<Projection>? = try {
                require(place.isNotBlank() && h.name.isNotBlank())
                p.evaluate(qty,s,place).also {problem=""}
            } catch(e:Exception) {
                problem=when(e.message) {
                    "Цикл формул","Несовместимые единицы","Требуется совместимая единица"->e.message.orEmpty()
                    else->"Проверьте склад, позиции, единицы и формулы. Нельзя делить на ноль. На этапе нужны вход и выход."
                }
                null
            }
            Button({checkPlan()?.let {rows=it}}) {Text("Проверить потребность")}
            p.rules.forEachIndexed { i,r->
                HorizontalDivider()
                TextButton({pos=i;selection=r}) {Text((i+1).toString()+". "+r.role+" · "+r.name)}
                if(r.role!=STAGE) {
                    Text(r.formula+" "+r.unit+if(r.role==PARAM) "" else " · "+(s.catalog.variants.find {it.id==r.variant}?.name ?: "Выберите позицию"))
                }
                if(r.hint.isNotBlank()) Text(r.hint)
                Row {
                    fun move(j:Int) {update(p.copy(rules=p.rules.toMutableList().apply {add(j,removeAt(i))}))}
                    TextButton({move(i-1)},enabled=i>0) {Text("Выше")}
                    TextButton({move(i+1)},enabled=i<p.rules.lastIndex) {Text("Ниже")}
                    TextButton({update(p.copy(rules=p.rules.filterIndexed {j,_->j!=i}))}) {Text("Убрать")}
                }
            }
            HorizontalDivider()
            Choice("Добавить","",listOf(PARAM,STAGE,INPUT,OUTPUT),{it.ifBlank {"Строка"}}) {
                pos=p.rules.size;selection=Rule(role=it,name="",formula=if(it in listOf(INPUT,OUTPUT)) "1" else "")
            }
            fun save(draft:Boolean) {
                if(!draft && checkPlan()==null) return
                perform {dao.save(p,s,place,qty,draft,openedDraft);reload();leave()}
            }
            if(otherDraft==null && !historical) {
                Button({save(false)}) {Text("Сохранить новую версию")}
                OutlinedButton({save(true)}) {Text("Сохранить черновик")}
            }
            TextButton({
                openedDraft=null
                automatic=false
                update(p.copy(template=h.copy(id=uid(),version=0,name=h.name+" · копия",draft=false)))
            }) {Text("Создать копию")}
            if(problem.isNotBlank()) Text(problem,color=MaterialTheme.colorScheme.error)
        }
    }
}
