package io.finstock.pilot

import androidx.compose.material3.*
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

internal class ReportTiming(private val clock:()->Long=System::nanoTime) {
    var pending by mutableStateOf<ReportAttempt?>(null)
        private set
    private val samples=mutableStateMapOf<ReportStep,ReportSample>()
    operator fun get(step:ReportStep)=samples[step]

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
        samples[attempt.step]=samples[attempt.step]?.add(elapsed) ?: ReportSample(elapsed)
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
internal fun TimingPanel(timing:ReportTiming) {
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
    OutlinedButton({timing.clear()}) {Text("Сбросить замеры")}
}
