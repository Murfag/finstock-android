package io.finstock.pilot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ToggleLabel(title:String,value:Boolean,change:(Boolean)->Unit) {
    Row { Checkbox(value,change); Text(title,Modifier.padding(top=10.dp)) }
}

@Composable
fun ValueFields(t:Template,units:List<Measure>,data:Map<String,String>,change:(Map<String,String>)->Unit) {
    val computed=runCatching { t.resolve(data,units) }.getOrNull()
    for (field in t.fields.filterNot { it.hidden }) key(field.key) {
        val value=data[field.key] ?: field.preset
        val title=field.name+if(field.required) " *" else ""
        fun update(next:String)=change(data+(field.key to next))
        val invalid=value.isNotBlank() && field.format!="Расчёт" &&
            runCatching {field.validate(value.trim(),units)}.isFailure
        when(field.format) {
            "Выбор","Признак" -> Choice(title,value,listOf("")+if(field.format=="Выбор") field.options() else listOf("Да","Нет"),
                { it.ifBlank { "Выбрать" } },::update)
            "Расчёт" -> {
                val divisor=t.fields.find {it.key==field.right}
                val zero=field.operator=="÷" && runCatching {
                    number(data[field.right] ?: divisor?.preset.orEmpty()).signum()==0
                }.getOrDefault(false)
                if(zero) Text(title+" · Деление на ноль. Проверьте поле «"+divisor?.name+"».",color=MaterialTheme.colorScheme.error)
                else Text(title+" · "+(computed?.get(field.key)?.ifBlank {"—"} ?: "Проверьте значения")+" "+field.unit)
            }
            else -> Field(value,title+when {
                field.format=="Дата" -> " · ДД.ММ.ГГГГ"
                field.unit.isNotEmpty() -> " · "+field.unit
                else -> ""
            },::update)
        }
        if(invalid) {
            val hint=when(field.format) {
                "Дата" -> "Введите существующую дату в формате ДД.ММ.ГГГГ."
                "Число" -> {
                    val digits=units.find {it.symbol==field.unit}?.digits ?: 8
                    if(digits==0) "Введите целое число." else "Введите число с точностью до "+digits+" знаков после запятой."
                }
                "Текст" -> "До 512 символов."
                else -> "Выберите значение из списка."
            }
            Text(field.name+" · "+hint,color=MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun TemplateScreen(initial:Template,units:List<Measure>,close:()->Unit,save:(Template)->Unit) {
    var type by remember { mutableStateOf(initial.type) }
    var fields by remember { mutableStateOf(initial.fields) }
    var editing by remember { mutableStateOf<Property?>(null) }
    var preview by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val symbols=units.map { it.symbol }
    val current=editing
    val normalized=fields.mapIndexed { i,f -> f.copy(type=type.id,version=type.version,position=i) }
    val template=Template(type,normalized)
    fun back() {
        problem=""
        if(editing!=null) editing=null else if(preview) preview=false else close()
    }
    BackHandler {back()}
    TextButton({back()}) { Text("Назад") }
    if(current!=null) {
        Text("Свойство",style=MaterialTheme.typography.titleLarge)
        Field(current.name,"Название поля") { editing=current.copy(name=it) }
        Choice("Значение",current.format,fieldTypes,{it}) {editing=current.copy(format=it,preset="",unit="")}
        if(current.format=="Число" || current.format=="Расчёт")
            Choice("Единица",current.unit,listOf("")+symbols,{it.ifEmpty {"Нет"}}) {editing=current.copy(unit=it)}
        if(current.format=="Выбор") Field(current.choices,"Варианты через |") {editing=current.copy(choices=it)}
        if(current.format=="Расчёт") {
            val options=fields.takeWhile { it.key!=current.key }.filter { it.format=="Число" && !it.hidden }
            fun label(k:String)=options.find { it.key==k }?.name ?: "Выбрать"
            Text("Используйте числовые поля, стоящие выше. Для сложения и вычитания единицы должны совпадать.")
            Choice("Первое",current.left,options.map {it.key},::label) {editing=current.copy(left=it)}
            Choice("Действие",current.operator,listOf("+","−","×","÷"),{it}) {editing=current.copy(operator=it)}
            Choice("Второе",current.right,options.map {it.key},::label) {editing=current.copy(right=it)}
        } else Field(current.preset,"По умолчанию") {editing=current.copy(preset=it)}
        ToggleLabel("Обязательное",current.required) {editing=current.copy(required=it)}
        ToggleLabel("Скрыто",current.hidden) {editing=current.copy(hidden=it)}
        Button({
            fields=if(fields.any {it.key==current.key}) fields.map { if(it.key==current.key) current else it } else fields+current
            editing=null
        },enabled=current.name.isNotBlank()) {Text("Применить поле")}
        return
    }
    if(preview) {
        var test by remember { mutableStateOf(emptyMap<String,String>()) }
        Text("Пример · "+type.name,style=MaterialTheme.typography.titleLarge)
        ValueFields(template,units,test) {test=it}
        Text("Пример не создаёт товар.")
        Button({save(template)}) {Text("Сохранить шаблон")}
        return
    }
    Text("Конструктор · версия "+type.version,style=MaterialTheme.typography.titleLarge)
    Field(type.name,"Название типа") {type=type.copy(name=it)}
    Choice("Назначение",type.role,itemRoles,{it}) {type=type.copy(role=it)}
    Choice("Базовая единица",type.unit,symbols,{it}) {type=type.copy(unit=it)}
    ToggleLabel("Учитывать экземпляры",type.individual) {type=type.copy(individual=it)}
    ToggleLabel("Разрешить частичный расход",type.partialUse) {type=type.copy(partialUse=it)}
    ToggleLabel("Разрешить частичную продажу",type.partialSale) {type=type.copy(partialSale=it)}
    ToggleLabel("Включить оценку метража",type.lengthTool) {type=type.copy(lengthTool=it)}
    Text("Свойства",style=MaterialTheme.typography.titleMedium)
    fields.forEachIndexed { index,field ->
        HorizontalDivider()
        Text(field.name+" · "+field.format+" "+field.unit+if(field.hidden) " · скрыто" else "")
        Row {
            TextButton({editing=field}) {Text("Изменить")}
            fun move(to:Int) { fields=fields.toMutableList().apply {add(to,removeAt(index))} }
            TextButton({move(index-1)},enabled=index>0) {Text("Выше")}
            TextButton({move(index+1)},enabled=index<fields.lastIndex) {Text("Ниже")}
        }
    }
    OutlinedButton({editing=Property(type.id,type.version,uid(),fields.size,"")}) {Text("Добавить поле")}
    if(problem.isNotEmpty()) Text(problem,color=MaterialTheme.colorScheme.error)
    Button({
        try {
            template.validate(units)
            problem=""
            preview=true
        } catch (_:Exception) {
            problem="Проверьте названия полей, варианты, исходные значения и порядок формул."
        }
    }) {Text("Предпросмотр")}
}

@Composable
fun UnitEditor(units:List<Measure>,save:(Measure)->Unit) {
    var name by remember { mutableStateOf("") }
    var dimension by remember { mutableStateOf("Количество") }
    var own by remember { mutableStateOf("") }
    var factor by remember { mutableStateOf("1") }
    var scale by remember { mutableStateOf("0") }
    Text("Новая единица",style=MaterialTheme.typography.titleLarge)
    Field(name,"Обозначение") {name=it}
    Choice("Величина",dimension,units.map { it.dimension }.distinct()+listOf("Своя"),{it}) {dimension=it}
    if(dimension=="Своя") Field(own,"Название величины") {own=it}
    val base=units.firstOrNull { it.dimension==dimension && number(it.factor,12).compareTo(java.math.BigDecimal.ONE)==0 }
    if(base!=null) Field(factor,"Сколько "+base.symbol+" в одной единице") {factor=it}
    Field(scale,"Знаков после запятой · 0–8") {scale=it}
    Button({
        save(Measure(name,if(dimension=="Своя") own else dimension,if(base==null) "1" else factor,scale.toIntOrNull() ?: -1))
    }) {Text("Сохранить единицу")}
}
