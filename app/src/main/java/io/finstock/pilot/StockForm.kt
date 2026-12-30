package io.finstock.pilot

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

@Composable
fun ReceiveForm(book:Stock,place:Place,save:(String,Variant,String,String,String,List<Intake>)->Unit) {
    val catalog=book.catalog
    val choices=catalog.variants.filter { !it.archived && catalog.typeOf(it).role!="Услуга" }
    if(choices.isEmpty()) {Text("Сначала создайте позицию в каталоге.");return}
    val action=remember {uid()}
    var variant by remember { mutableStateOf(choices.first()) }
    var mode by remember { mutableStateOf(START_STOCK) }
    var day by remember { mutableStateOf(dateLabel(LocalDate.now().toString())) }
    var batch by remember { mutableStateOf("") }
    Text("Приход · "+place.name,style=MaterialTheme.typography.titleLarge)
    Choice("Операция",mode,listOf(START_STOCK,RECEIPT),{it}) {mode=it}
    Choice("Позиция",variant,choices,{ it.name+" · "+book.label(it) }) {variant=it}
    Field(day,"Дата · ДД.ММ.ГГГГ") {day=it}
    Field(batch,"Партия") {batch=it}
    key(variant.id) {
        val t=catalog.typeOf(variant)
        var values by remember { mutableStateOf("") }
        var cost by remember { mutableStateOf("") }
        var ratio by remember { mutableStateOf("") }
        var lengths by remember { mutableStateOf("") }
        var geometry by remember { mutableStateOf(false) }
        var width by remember { mutableStateOf("") }
        var density by remember { mutableStateOf("") }
        var gauge by remember { mutableStateOf(catalog.values[variant.id]?.get("gauge").orEmpty()) }
        var gross by remember { mutableStateOf(false) }
        var core by remember { mutableStateOf("") }
        var note by remember { mutableStateOf("") }
        val tool=t.lengthTool && t.unit=="кг"
        Field(values,if(t.individual) "По экземплярам, "+t.unit+" · через ;" else "Количество, "+t.unit) {values=it}
        Field(cost,"Себестоимость единицы, ₽ · если известна") {cost=it}
        if(tool) {
            ToggleLabel("Указан вес брутто",gross) {gross=it}
            if(gross) Field(core,"Масса каждой втулки, кг") {core=it}
            Field(lengths,"Измеренные длины, м · через ;") {lengths=it}
            Field(ratio,"Коэффициент м/кг") {ratio=it}
            if(ratio.isBlank()) {
                ToggleLabel("Подтверждаю полную ширину развёртки",geometry) {geometry=it}
                if(geometry) {
                    Field(width,"Ширина развёртки, см") {width=it}
                    Field(gauge,"Толщина, мкм") {gauge=it}
                    Field(density,"Плотность, кг/м³") {density=it}
                }
            }
        }
        Field(note,"Пояснение к замерам") {note=it}
        val lines=runCatching {
            val quantities=values.split(';').map { it.trim() }
            require(t.individual || quantities.size==1)
            val measured=lengths.split(';')
            require(lengths.isBlank() || measured.size==quantities.size)
            val base=catalog.units.first { it.symbol==t.unit }
            quantities.mapIndexed { i,input->
                val q=base.read(input)
                require(q.signum()>0)
                val result=if(tool) rollLength(input,core,gross,measured.getOrNull(i).orEmpty(),ratio,width,gauge,density,geometry) else null
                val net=result?.net ?: q
                require(base.read(net.label()).signum()>0)
                val amount=cost.takeIf { it.isNotBlank() }?.let {
                    val price=number(it,6)
                    require(price.signum()>=0)
                    (price*net).movePointRight(2).setScale(0,java.math.RoundingMode.HALF_UP).longValueExact()
                }
                val parameters=if(!tool) "" else listOf("Вес $input кг",
                    if(gross) "втулка $core кг" else "нетто",
                    if(ratio.isNotBlank()) "$ratio м/кг" else if(geometry) "развёртка $width см, $gauge мкм, $density кг/м³" else ""
                ).filter {it.isNotBlank()}.joinToString(" · ")
                Intake(if(gross) net.label() else input,amount,result,parameters,note)
            }
        }.getOrNull()
        if(lines!=null) {
            Text("Итого "+lines.fold(java.math.BigDecimal.ZERO) { amount,row -> amount+number(row.value) }.label()+" "+t.unit)
            lines.forEachIndexed { index,line->
                line.measurement?.let { m ->
                    if(m.used!=null) Text("№"+(index+1)+" · "+m.used.label()+" м · "+if(m.measured!=null) "Измерение" else m.method)
                    if(m.difference?.signum()?.let { it!=0 }==true) Text("Оценка "+m.estimate!!.label()+" м · разница "+m.difference.label()+" м. Добавьте пояснение.")
                }
            }
        } else if(values.isNotBlank()) Text("Проверьте значения и количество замеров.")
        Button({ save(action,variant,parseDate(day),batch,mode,requireNotNull(lines)) },
            enabled=lines!=null && runCatching {parseDate(day)}.isSuccess &&
                (note.isNotBlank() || lines.none { it.measurement?.difference?.signum()?.let { s->s!=0 }==true })) {
            Text("Оприходовать")
        }
    }
}
