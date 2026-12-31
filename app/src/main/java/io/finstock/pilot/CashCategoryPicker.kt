package io.finstock.pilot

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier

@Composable
internal fun CashCategoryPicker(branches:List<CashBranch>,select:(CashBranch?)->Unit) {
    var search by rememberSaveable {mutableStateOf("")}
    val rows=remember(branches,search) {
        if(search.isBlank()) branches else branches.filter {it.label.contains(search.trim(),ignoreCase=true)}
    }
    Text("Категории за период",style=MaterialTheme.typography.titleMedium)
    OutlinedTextField(value=search,onValueChange={search=it},singleLine=true,
        label={Text("Поиск по названию")},modifier=Modifier.fillMaxWidth())
    TextButton({select(null)}) {Text("Все категории")}
    if(rows.isEmpty()) Text("Совпадений нет")
    else key(search) {
        ReportPage(rows) {node->
            TextButton({select(node)},modifier=Modifier.fillMaxWidth()) {
                Text(node.label,Modifier.fillMaxWidth())
            }
        }
    }
}
