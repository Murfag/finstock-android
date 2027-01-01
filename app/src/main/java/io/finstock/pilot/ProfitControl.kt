package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.math.BigInteger

internal enum class ProfitCheckOutcome { EMPTY, INVALID, UNVALUED, SAME, DIFFERENT }

internal data class ProfitCheckLine(
    val title:String,val actual:Long?,val reference:Long?,val outcome:ProfitCheckOutcome,
    val difference:BigInteger?=null
) {
    fun label():String=when(outcome) {
        ProfitCheckOutcome.EMPTY -> "Введите сумму для сравнения"
        ProfitCheckOutcome.INVALID -> "Проверьте число и укажите не больше двух знаков после запятой"
        ProfitCheckOutcome.UNVALUED -> "В отчёте нет полной оценки"
        ProfitCheckOutcome.SAME -> "Совпадает"
        ProfitCheckOutcome.DIFFERENT -> {
            val delta=requireNotNull(difference)
            val direction=if(delta.signum()>0) "В отчёте больше на " else "В отчёте меньше на "
            direction+delta.abs().toBigDecimal(2).toPlainString().replace('.',',')+" ₽"
        }
    }
}

// Accept a pasted, grouped ruble amount. A broken grouping must never turn
// two separate amounts into a valid reference. No rounding or floating point.
private val controlMoney=Regex("""[+-]?(?:[0-9]{1,17}|[0-9]{1,3}(?: [0-9]{3}){1,5})(?:[.,][0-9]{1,2})?""")
internal fun compareProfit(title:String,actual:Long?,input:String):ProfitCheckLine {
    val raw=input.trim().replace('−','-').replace('\u00a0',' ').replace('\u202f',' ')
    if(raw.isEmpty()) return ProfitCheckLine(title,actual,null,ProfitCheckOutcome.EMPTY)
    val ref=if(controlMoney.matches(raw)) runCatching {
        raw.replace(" ","").replace(',','.').toBigDecimal().movePointRight(2).longValueExact()
    }.getOrNull() else null
    if(ref==null) return ProfitCheckLine(title,actual,null,ProfitCheckOutcome.INVALID)
    if(actual==null) return ProfitCheckLine(title,null,ref,ProfitCheckOutcome.UNVALUED)
    val delta=actual.toBigInteger()-ref.toBigInteger()
    return ProfitCheckLine(title,actual,ref,if(delta.signum()==0) ProfitCheckOutcome.SAME else ProfitCheckOutcome.DIFFERENT,delta)
}

internal fun ProfitBridge.controls(values:Map<String,String>)=
    (results+parts.map {it.title to it.amount}).map {(title,value)->
        compareProfit(title,value,values[title].orEmpty())
    }

// Owned by the report with its applied filters, above the document drill-down.
// No saveable state, clipboard access, persistence or fields in report exports.
internal class ProfitReferences {
    var visible by mutableStateOf(false)
    var selected by mutableStateOf("")
    val entries=mutableStateMapOf<String,String>()
}

@Composable
internal fun ProfitControlPanel(bridge:ProfitBridge,session:ProfitReferences,open:(List<Figure>)->Unit) {
    TextButton({session.visible=!session.visible}) {
        Text(if(session.visible) "Скрыть сверку с ведомостью" else "Сравнить с ведомостью")
    }
    if(!session.visible) return
    Text("Возьмите суммы за те же даты, по тому же клиенту и способу оценки. Расходы вводите с минусом. Пустое поле пропускается.")
    Text("Значения остаются только здесь до смены параметров расчёта или выхода из отчётов. В файлы они не попадают.")
    val rows=bridge.controls(session.entries)
    val current=rows.firstOrNull {it.title==session.selected} ?: rows.first()
    Choice("Статья или итог",current.title,rows.map {it.title},{it}) {session.selected=it}
    Text("В отчёте · "+rubles(current.actual))
    Field(session.entries[current.title].orEmpty(),"Сумма по ведомости, ₽") {session.entries[current.title]=it}
    if(current.outcome==ProfitCheckOutcome.EMPTY) Text(current.label())
    val checks=rows.filter {it.outcome!=ProfitCheckOutcome.EMPTY}
    if(checks.isEmpty()) return
    val matched=checks.count {it.outcome==ProfitCheckOutcome.SAME}
    val changed=checks.count {it.outcome==ProfitCheckOutcome.DIFFERENT}
    Text("Совпало · "+matched+"   Расхождений · "+changed+"   Не сверено · "+(checks.size-matched-changed))
    Text("Без ввода · "+(rows.size-checks.size))
    for(row in checks) {
        HorizontalDivider()
        Text(row.title,style=MaterialTheme.typography.titleMedium)
        if(row.reference!=null) Text("Ведомость · "+rubles(row.reference)+"   Отчёт · "+rubles(row.actual))
        if(row.outcome==ProfitCheckOutcome.SAME) Text(row.label())
        else Text(row.label(),color=MaterialTheme.colorScheme.error)
        if(row.title!=current.title) TextButton({session.selected=row.title}) {Text("Изменить · "+row.title)}
        val part=bridge.parts.firstOrNull {it.title==row.title}
        if(part!=null && part.rows.isNotEmpty()) TextButton({open(part.rows)}) {Text("Документы · "+row.title)}
    }
    OutlinedButton({session.entries.clear()}) {Text("Очистить суммы ведомости")}
}
