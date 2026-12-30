package io.finstock.pilot

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class GroupTotal(val name:String,val rows:List<Figure>,val value:Long?)
internal fun chartTotals(groups:List<Pair<String,List<Figure>>>,order:String):List<GroupTotal> {
    val totals=groups.map {GroupTotal(it.first,it.second,it.second.sumKnown())}
    val byName=compareBy<GroupTotal> {it.name.lowercase()}
    return when(order) {
        "По сумме"->totals.sortedWith(compareByDescending<GroupTotal> {it.value}.then(byName))
        "По названию"->totals.sortedWith(byName)
        else -> totals
    }
}

@Composable
internal fun GroupChart(label:String,groups:List<Pair<String,List<Figure>>>,order:String,select:(List<Figure>)->Unit) {
    key(label,order) {
        val result by produceState<List<GroupTotal>?>(null,groups) {
            value=null
            value=withContext(Dispatchers.Default) {chartTotals(groups,order)}
        }
        val items=result
        if(items==null) LinearProgressIndicator() else ChartRows(items,select)
    }
}

@Composable
private fun ChartRows(items:List<GroupTotal>,select:(List<Figure>)->Unit) {
    val scale=remember(items) {items.mapNotNull {it.value}.maxOfOrNull {kotlin.math.abs(it.toDouble())}?.coerceAtLeast(1.0) ?: 1.0}
    val signed=remember(items) {items.any {(it.value ?: 0L)<0L}}
    val primary=MaterialTheme.colorScheme.primary
    val error=MaterialTheme.colorScheme.error
    val line=MaterialTheme.colorScheme.surfaceVariant
    ReportPage(items) {x->
        Column(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="Показать состав суммы") {
            select(x.rows)
        }.heightIn(min=48.dp).padding(vertical=8.dp)) {
            Text(x.name+" · "+rubles(x.value),style=MaterialTheme.typography.bodyLarge)
            val n=x.value
            if(n!=null) Canvas(Modifier.fillMaxWidth().padding(top=6.dp).height(7.dp)) {
                drawRect(line)
                val zero=if(signed) size.width/2 else 0f
                val length=(n/scale*(size.width-zero)).toFloat()
                drawRect(if(n<0) error else primary,Offset(zero+minOf(length,0f),0f),
                    Size(kotlin.math.abs(length),size.height))
                if(signed) drawLine(primary,Offset(zero,0f),Offset(zero,size.height))
            }
        }
    }
}

@Composable
internal fun ChartOrder():String {
    var order by rememberSaveable {mutableStateOf("Как в отчёте")}
    Choice("Сортировка",order,listOf("Как в отчёте","По сумме","По названию"),{it}) {order=it}
    return order
}
