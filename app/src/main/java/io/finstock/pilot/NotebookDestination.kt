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
    Text("На выбранный склад попадёт вся строка. Рулоны сохранятся по отдельности. Повторите сверку наличия после смены склада.")
    var title by remember(stage,line,custom) {mutableStateOf(custom ?: item.warehouse)}
    fun applyPlace(value:String?) {
        focus.clearFocus()
        form.setLinePlace(line,value)
        expanded=false
        recheck()
    }
    if(stage.placeNames.isNotEmpty()) {
        val current=stage.placeNames.firstOrNull {it.equals(title.trim(),true)}
        Choice("Склады пробы",current,listOf(null)+stage.placeNames,{it ?: "Новое название"}) {title=it.orEmpty()}
    }
    Field(title,"Название склада для строки "+line) {title=it}
    val known=stage.placeNames.firstOrNull {it.equals(title.trim(),true)}
    if(known==null && title.isNotBlank()) Text("В пробе будет создан новый склад · "+title.trim())
    OutlinedButton({applyPlace(title)},enabled=title.isNotBlank() && title.none {it=='\n' || it=='\r'}) {
        Text("Применить склад и пересчитать")
    }
    if(custom!=null) TextButton({applyPlace(null)}) {Text("Вернуть склад по умолчанию · "+form.place.trim())}
}
