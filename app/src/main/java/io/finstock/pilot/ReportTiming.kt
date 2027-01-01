package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import kotlin.math.roundToInt
import androidx.compose.runtime.*

// Per-screen measurements. Never retain filters, IDs, journal entries or wallet balances.
internal enum class ReportStep(val title:String) {
    OPEN("Открытие отчётов"),
    PERIOD("Смена периода"),
    RECALCULATE("Пересчёт"),
    LIST("Переход к расшифровке")
}

internal class ReportAttempt(val step:ReportStep,val started:Long)
internal data class ReportSample(val last:Long,val min:Long=last,val max:Long=last,val count:Int=1) {
    fun add(value:Long)=ReportSample(value,minOf(min,value),maxOf(max,value),count+1)
}

// Preserve the existing session totals while separating the first pass
// from later measurements. Storage is constant per action, even on a long run.
private data class TimingSeries(val first:Long,val all:ReportSample=ReportSample(first),
                                val repeats:ReportSample?=null) {
    fun add(value:Long)=TimingSeries(first,all.add(value),repeats?.add(value) ?: ReportSample(value))
}

internal fun operationRange(count:Int):String {
    require(count>=0)
    return when {
        count<100 -> "до 100"
        count<1000 -> "100–999"
        count<5000 -> "1 000–4 999"
        count<10000 -> "5 000–9 999"
        count<50000 -> "10 000–49 999"
        else -> "50 000 и более"
    }
}

internal class ReportTiming(private val clock:()->Long=System::nanoTime) {
    var pending by mutableStateOf<ReportAttempt?>(null)
        private set
    private val samples=mutableStateMapOf<ReportStep,TimingSeries>()
    operator fun get(step:ReportStep)=samples[step]?.all

    fun summary(version:String,api:Int,fontPercent:Int,operations:Int):String? {
        if(samples.isEmpty()) return null
        return buildList {
            add("FinStock "+version+" · Android API "+api+" · шрифт "+fontPercent+"%")
            add("Операций в журнале · "+operationRange(operations))
            for(step in ReportStep.entries) {
                val series=samples[step]
                if(series==null) {
                    add(step.title+" · нет замеров")
                    continue
                }
                val repeat=series.repeats
                add(step.title+" · первый замер "+latencyLabel(series.first))
                if(repeat!=null) add("Повторов "+repeat.count+" · минимум "+latencyLabel(repeat.min)+
                    " · максимум "+latencyLabel(repeat.max))
            }
        }.joinToString("\n")
    }

    fun start(step:ReportStep,started:Long=clock()):ReportAttempt {
        val attempt=ReportAttempt(step,started)
        pending=attempt
        return attempt
    }

    fun cancel() {pending=null}

    fun clear() {
        cancel()
        samples.clear()
    }

    fun finish(attempt:ReportAttempt) {
        if(pending!==attempt) return
        pending=null
        val elapsed=clock()-attempt.started
        if(elapsed<0) return
        samples[attempt.step]=samples[attempt.step]?.add(elapsed) ?: TimingSeries(elapsed)
    }
}

// Wait until Compose schedules the next frame after the destination has
// composed its data. No timer loops, wall-clock dates or recomposition polling.
@Composable
internal fun ReportFrame(timing:ReportTiming,detail:Boolean) {
    val attempt=timing.pending ?: return
    if((attempt.step==ReportStep.LIST)!=detail) return
    DisposableEffect(attempt) {
        onDispose {if(timing.pending===attempt) timing.cancel()}
    }
    LaunchedEffect(attempt) {
        withFrameNanos { }
        timing.finish(attempt)
    }
}

internal fun latencyLabel(nanos:Long):String =
    if(nanos<1_000_000L) "менее 1 мс" else (nanos/1_000_000L).toString()+" мс"

@Composable
internal fun TimingPanel(timing:ReportTiming,operations:Int) {
    Text("Замеры отчётов",style=MaterialTheme.typography.titleLarge)
    Text("От нажатия до начала кадра после подготовки основных показателей или списка. Графики и дополнительные таблицы могут появиться позже.")
    for(step in ReportStep.entries) {
        val sample=timing[step]
        Text(step.title+" · "+(sample?.let {latencyLabel(it.last)} ?: "Нет замеров"),
            style=MaterialTheme.typography.titleMedium)
        if(sample!=null && sample.count>1)
            Text("Замеров · "+sample.count+"   Мин. · "+latencyLabel(sample.min)+"   Макс. · "+latencyLabel(sample.max))
    }
    Text("Для замера смены периода измените только даты и нажмите «Рассчитать». Остальные нажатия этой кнопки относятся к пересчёту. Для проверки расшифровки нажмите на итог.")
    Text("Значения хранятся до выхода из отчётов. Данные операций не записываются.")
    val context=LocalContext.current
    val version=remember(context) {
        runCatching {context.packageManager.getPackageInfo(context.packageName,0).versionName}
            .getOrNull().orEmpty().ifBlank {"версия неизвестна"}
    }
    val summary=timing.summary(version,android.os.Build.VERSION.SDK_INT,
        (LocalDensity.current.fontScale*100).roundToInt(),operations)
    if(summary!=null) {
        var preview by remember {mutableStateOf(false)}
        TextButton({preview=!preview}) {Text(if(preview) "Скрыть сводку замеров" else "Показать сводку замеров")}
        if(preview) {
            Text("Первый замер каждого действия показан отдельно. В минимум и максимум повторов он не входит.")
            SelectionContainer {Text(summary)}
            val clipboard=LocalClipboardManager.current
            var message by remember(summary) {mutableStateOf("")}
            OutlinedButton({
                message=try {
                    clipboard.setText(AnnotatedString(summary))
                    "Сводка скопирована"
                } catch(_:Exception) {"Выделите и скопируйте текст сводки вручную."}
            }) {Text("Копировать сводку")}
            if(message.isNotEmpty()) Text(message)
        }
    }
    OutlinedButton({timing.clear()}) {Text("Сбросить замеры")}
}
