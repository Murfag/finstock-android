package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFocusManager

@Composable
internal fun NotebookDestination(form:MigrationForm,stage:MigrationTrial,line:Int,item:NotebookCount,recheck:()->Unit) {
    val focus=LocalFocusManager.current
    val custom=form.linePlaces[line]
    var expanded by remember(stage,line,custom) {mutableStateOf(false)}
    Text("Склад строки "+line+" · "+item.warehouse)
    if(custom!=null && form.retry) Text("Выбрано для пересчёта · "+custom)
    TextButton({expanded=!expanded}) {Text(if(expanded) "Скрыть выбор склада" else "Изменить склад строки "+line)}
    if(!expanded) return
    val placement=form.rollPlaces[line]
    val default=custom ?: form.place.trim()
    var index by remember(stage,line) {mutableStateOf<Int?>(null)}
    if(item.rolls && item.amounts.size>1) {
        Choice("Что разместить",index,listOf<Int?>(null)+item.amounts.indices,
            {if(it==null) "Вся строка" else item.rollText(it)}) {index=it}
    }
    val selected=index
    if(selected==null) {
        Text("На выбранный склад попадёт вся строка. Рулоны сохранятся по отдельности. Повторите сверку наличия после смены склада.")
        if(placement!=null) Text("Выбор для всей строки сбросит отдельные склады рулонов.")
    } else Text("Остальные рулоны останутся на своих складах.")
    var title by remember(stage,line,custom,selected,placement) {
        mutableStateOf(if(selected==null) default else placement?.sites?.get(selected) ?: default)
    }
    fun applyPlace(value:String?) {
        focus.clearFocus()
        if(selected==null) form.setLinePlace(line,value) else form.setRollPlace(line,selected,value)
        expanded=false
        recheck()
    }
    if(stage.placeNames.isNotEmpty()) {
        val current=stage.placeNames.firstOrNull {it.equals(title.trim(),true)}
        Choice("Склады пробы",current,listOf(null)+stage.placeNames,{it ?: "Новое название"}) {title=it.orEmpty()}
    }
    Field(title,if(selected==null) "Название склада для строки "+line else "Склад рулона № "+(selected+1)) {title=it}
    val known=stage.placeNames.firstOrNull {it.equals(title.trim(),true)}
    if(known==null && title.isNotBlank()) Text("В пробе будет создан новый склад · "+title.trim())
    OutlinedButton({applyPlace(title)},enabled=title.isNotBlank() && title.none {it=='\n' || it=='\r'}) {
        Text("Применить склад и пересчитать")
    }
    if(selected!=null && placement?.sites?.containsKey(selected)==true)
        TextButton({applyPlace(null)}) {Text("Вернуть склад строки · "+default)}
    if(selected==null && (custom!=null || placement!=null)) TextButton({applyPlace(null)}) {Text("Вернуть склад по умолчанию · "+form.place.trim())}
}
