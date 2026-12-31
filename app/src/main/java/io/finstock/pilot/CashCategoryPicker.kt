package io.finstock.pilot

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun CashCategoryPicker(current:CashBranch?,branches:List<CashBranch>,select:(CashBranch?)->Unit) {
    var open by rememberSaveable {mutableStateOf(false)}
    OutlinedButton(onClick={open=true}) {Text("Ветка категорий · "+(current?.label ?: "Все категории"))}
    if(current!=null) Text("Включены подкатегории. Переводы и операции без связи с веткой исключены.")
    if(!open) return
    var search by rememberSaveable {mutableStateOf("")}
    val rows=remember(branches,search) {
        if(search.isBlank()) branches else branches.filter {it.label.contains(search.trim(),ignoreCase=true)}
    }
    AlertDialog(
        onDismissRequest={open=false},
        title={Text("Категории за период")},
        text={
            Column {
                OutlinedTextField(value=search,onValueChange={search=it},singleLine=true,
                    label={Text("Поиск по названию")},modifier=Modifier.fillMaxWidth())
                LazyColumn(Modifier.fillMaxWidth().heightIn(max=340.dp)) {
                    if(rows.isEmpty()) item {Text("Совпадений нет",Modifier.padding(vertical=12.dp))}
                    items(rows,key={it.id}) {node->
                        TextButton({open=false;select(node)},modifier=Modifier.fillMaxWidth()) {
                            Text(node.label,Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        },
        confirmButton={TextButton({open=false;select(null)}) {Text("Все категории")}},
        dismissButton={TextButton({open=false}) {Text("Закрыть")}}
    )
}
