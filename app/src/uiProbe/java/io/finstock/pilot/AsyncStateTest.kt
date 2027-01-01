package io.finstock.pilot

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class AsyncStateTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val ui = createComposeRule(effectContext=kotlinx.coroutines.test.StandardTestDispatcher())

    @Test fun changingFiltersNeverShowsThePreviousTotal() {
        var filter by mutableStateOf(0)
        val totals = List(3) { CompletableDeferred<String>() }
        val frames = mutableListOf<Pair<Int, String?>>()
        fun expect(text: String) {
            ui.mainClock.advanceTimeBy(100)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
        }
        ui.setContent {
            val current = filter
            val result by rememberLoad(current) { totals[current].await() }
            val shown = result
            SideEffect { frames += current to shown }
            Text(shown ?: "Ожидание")
        }
        ui.runOnIdle { totals[0].complete("100") }
        expect("100")
        ui.runOnIdle { filter = 1 }
        expect("Ожидание")
        ui.runOnIdle { filter = 2 }
        expect("Ожидание")
        ui.runOnIdle { totals[2].complete("300") }
        expect("300")
        ui.runOnIdle { totals[1].complete("200") }
        expect("300")
        ui.runOnIdle {
            check(frames.all { (key,value) -> value == null || value == ((key+1)*100).toString() })
        }
    }

    @Test fun reportReturnsAtFullHeightButANewFilterCannotBorrowOldRows() {
        var visible by mutableStateOf(true)
        var filter by mutableStateOf(0)
        val totals=List(2) {CompletableDeferred<String>()}
        val calls=IntArray(2)
        val frames=mutableListOf<String?>()
        fun expect(label:String) {
            ui.mainClock.advanceTimeBy(100)
            ui.waitUntil(5000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        ui.setContent {
            val slot=remember {ReportLoad<String>()}
            if(visible) {
                val k=filter
                val result by slot.read(k) {calls[k]++;totals[k].await()}
                val shown=result
                SideEffect {frames.add(shown)}
                Text(shown ?: "Ожидание")
            } else Text("Документ")
        }
        ui.runOnIdle {totals[0].complete("Итог 1")}
        expect("Итог 1")
        ui.runOnIdle {visible=false}
        expect("Документ")
        ui.runOnIdle {frames.clear();visible=true}
        expect("Итог 1")
        ui.runOnIdle {
            check(calls[0]==1 && frames.isNotEmpty() && frames.all {it=="Итог 1"})
            frames.clear()
            filter=1
        }
        expect("Ожидание")
        ui.runOnIdle {check(frames.all {it==null});totals[1].complete("Итог 2")}
        expect("Итог 2")
    }

    @Test fun walletCheckKeepsTheMismatchOnTheCorrectAccount() {
        val form=MigrationForm()
        val rows=listOf(
            PmStatement("11","Счёт","RUB",false,10000L,emptyMap(),emptyList(),"Счёт"),
            PmStatement("12","Резерв","USD",true,200L,emptyMap(),emptyList(),"Резерв")
        )
        ui.setContent {androidx.compose.foundation.layout.Column {WalletCheck(form,rows)}}
        fun tap(label:String) {
            ui.waitUntil(5000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        fun write(value:String) {
            ui.mainClock.advanceTimeBy(100)
            ui.waitUntil(5000) {ui.onAllNodesWithTag("pm-comparison").fetchSemanticsNodes().size==1}
            ui.onNodeWithTag("pm-comparison")
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {set->
                    check(set(androidx.compose.ui.text.AnnotatedString(value)))
                }
            ui.mainClock.advanceTimeBy(100)
        }
        tap("Сверить счета · совпало 0 из 2")
        write("99,99")
        ui.onNodeWithText("FinancePM минус FinStock · -0,01 RUB").assertExists()
        tap("Следующий счёт")
        ui.mainClock.advanceTimeBy(100)
        ui.onNodeWithText("Счёт 2 из 2 · ID 12").assertExists()
        write("2")
        ui.onNodeWithText("Остатки совпали").assertExists()
        tap("К первому расхождению")
        ui.mainClock.advanceTimeBy(100)
        ui.onNodeWithText("Счёт 1 из 2 · ID 11").assertExists()
        write("100")
        ui.onNodeWithText("К первому расхождению").assertDoesNotExist()
        ui.onNodeWithText("Свернуть счета · совпало 2 из 2").assertExists()
    }

    // This suite checks state, not keyboard focus. Keep IME events off the
    // simulated clock when a filter removes or replaces the results below it.
    private fun setField(index:Int,value:String) {
        ui.onAllNodes(hasSetTextAction())[index]
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {enter->
                check(enter(androidx.compose.ui.text.AnnotatedString(value)))
            }
        ui.mainClock.advanceTimeBy(100)
    }

    @Test fun plainTrialWorkbookNeedsItsOwnConsentForEachSave() {
        var writes=0
        var allowed by mutableStateOf(false)
        ui.setContent {androidx.compose.foundation.layout.Column {
            TrialExport(allowed) {writes++}
        }}
        val action=ui.onNodeWithText("Ведомость пробы в Excel")
        action.assertIsNotEnabled()
        ui.onNode(isToggleable()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.mainClock.advanceTimeBy(100)
        action.assertIsNotEnabled()
        ui.runOnIdle {allowed=true}
        ui.mainClock.advanceTimeBy(100)
        action.assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.mainClock.advanceTimeBy(100)
        action.assertIsNotEnabled()
        check(writes==1)
    }

    @Test fun migrationParameterResetNeedsConfirmationAndClearsPendingValuation() {
        val snapshot=Snapshot(emptyList())
        val stage=MigrationTrial(TransferPreview(snapshot,snapshot,emptyList()),emptyList(),emptyList())
        val form=MigrationForm().apply {
            pm=true
            raw="test"
            result=stage
            updateRub(4,"120")
            retry=true
        }
        var changes=0
        ui.setContent {androidx.compose.foundation.layout.Column {
            if(form.result!=null) ReopenMigrationOptions(form) {changes++}
        }}
        fun tap(label:String) {
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            ui.mainClock.advanceTimeBy(100)
        }
        tap("Изменить параметры пробы")
        tap("Оставить ведомость")
        check(changes==0 && form.result==stage && form.pendingRub && form.manual[4]=="120")
        tap("Изменить параметры пробы")
        tap("Сбросить сверку и изменить параметры")
        check(changes==1 && form.result==null && form.retry && form.editingOptions)
        check(form.raw=="test" && form.manual.isEmpty() && !form.pendingRub)
        form.reset()
        check(!form.retry && !form.editingOptions && form.raw.isEmpty())
    }

    @Test fun linkedLoanPreviewRequiresBothAmountAndExplicitGapDecision() {
        val gap=PmGapCheck("pm-example","2026-12-30","Europe/Moscow",9,-15000L,listOf(17),false)
        val snapshot=Snapshot(emptyList())
        val stage=MigrationTrial(TransferPreview(snapshot,snapshot,emptyList()),emptyList(),emptyList(),
            reconciliation=listOf(
                PmReviewGroup(PmReviewKind.COMPLETE,"Целый",listOf(2,3),"Полный",8),
                PmReviewGroup(PmReviewKind.GAP,"Спорный",listOf(4),"С пропуском",9,gap.missing,gap)))
        val form=MigrationForm().apply {result=stage}
        var updates=0
        ui.setContent {androidx.compose.foundation.layout.Column {
            PmReconciliationPanel(form,stage,{updates++},{})
        }}
        fun tap(label:String) {
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            ui.mainClock.advanceTimeBy(100)
        }
        tap("Сверка движений · 3")
        tap("Проверить все полные цепочки · 1")
        check(form.loans==setOf(8) && updates==1 && form.confirmedGaps.isEmpty())
        tap("Нужно подтвердить пропуски · 1")
        val action="Включить проверенные движения в пробу"
        setField(0,"149,99")
        ui.onNodeWithText(action).assertIsNotEnabled()
        setField(0,"150")
        ui.onNodeWithText(action).assertIsNotEnabled()
        ui.onNode(isToggleable()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.mainClock.advanceTimeBy(100)
        ui.onNodeWithText(action).assertIsEnabled()
        tap(action)
        check(form.confirmedGaps==mapOf(9 to gap) && updates==2)
        tap("Отменить выбор по займу")
        check(form.confirmedGaps.isEmpty() && updates==3)
    }

    @Test fun archiveChecksNarrowToSourceRowsAndClearThePreviousSearch() {
        val form=MigrationForm().apply {
            archive=listOf(
                SourceRow("pm-test",1,"",REVIEW,"""{"id":"a","sum":"0.001"}""","transactions · Сумма или точность"),
                SourceRow("pm-test",2,"",REVIEW,"""{"id":"b","categoryId":"9","sum":"5"}""","transactions · Не разрешена категория"),
                SourceRow("pm-test",3,"",REVIEW,"""{"arrearId":"d","transactionId":"c"}""","arrear_transaction_relations · Только архив"),
                SourceRow("pm-test",4,"",REVIEW,"""{"id":"d","accountId":"2"}""","arrears · Только архив"),
                SourceRow("note-test",3,"",REVIEW,"Блокнот","Другой источник"))
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        ui.setContent {androidx.compose.foundation.layout.Column {ReviewSources(form,{},{})}}
        tap("Что проверить после переноса")
        tap("Сумма или точность · 1")
        find(form.archive[0].raw)
        ui.onNodeWithText(form.archive[1].raw).assertDoesNotExist()
        ui.onNodeWithText("Блокнот").assertDoesNotExist()
        setField(0,"0.001")
        tap("Категория не определена · 1")
        find(form.archive[1].raw)
        ui.onNodeWithText(form.archive[0].raw).assertDoesNotExist()
        tap("Проблемы связей займов · 1")
        find(form.archive[2].raw)
        find("Нет исходной операции · заём № 4")
        ui.onNodeWithText(form.archive[1].raw).assertDoesNotExist()
        tap("Снять отбор по замечанию")
        find("Блокнот")
        find(form.archive[0].raw)
    }

    @Test fun sourceCutoffClearsStaleTotalsAndOpensMovementChanges() {
        fun account(ms:Long)=PmAuditAccount("Карта","1","1","2","RUB","RUB",100000L,
            false,listOf(PmAuditEvent("a",1,ms,-12550L)))
        val pairs=listOf(PmAccountPair("11",account(1704067200000L),account(1704153600000L)))
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label,substring=true).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        ui.setContent {androidx.compose.foundation.layout.Column {FinanceDayReview(pairs)}}
        setField(0,"01.01.2024")
        tap("Сравнить остатки")
        find("Карта · ID 11 · RUB · разница 125,50")
        tap("Отличия движений по ID")
        find("Операция ID a")
        setField(1,"wrong/zone")
        ui.onNodeWithText("Операция ID a",substring=true).assertDoesNotExist()
        ui.onNodeWithText("Сравнить остатки").assertIsNotEnabled()
        setField(1,"UTC")
        setField(0,"02.01.2024")
        tap("Сравнить остатки")
        find("Карта · ID 11 · RUB · разница 0,00 · отличий движений 1")
        tap("Только различия и спорные счета")
        find("Карта · ID 11 · RUB · разница 0,00")
    }

    @Test fun drillIntoOneBagLengthShowsOnlyMatchingSourceLines() {
        val raw="05.08\n23см70мк\n3кг(100шт.20см;20шт.35см)\n2кг(30шт.20см)"
        val rows=notebook(raw,2026).map {r->SourceRow("note-test",r.line,r.day,r.type,r.raw,r.issue)}
        fun tap(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        ui.setContent {androidx.compose.foundation.layout.Column {ProductionSizes(rows)}}
        tap("Выпуск по размерам")
        tap("2026-08 · 23 см · 70 мкм · 150 шт · 5 кг · 33 м")
        tap("35 см · 20 шт · 7 м")
        ui.onNodeWithText("№ 3 ·",substring=true).assertExists()
        ui.onNodeWithText("№ 4 ·",substring=true).assertDoesNotExist()
        tap("20 см · 130 шт · 26 м")
        ui.onNodeWithText("№ 4 ·",substring=true).assertExists()
        tap("Свернуть размеры")
        ui.onNodeWithText("№ 3 ·",substring=true).assertDoesNotExist()
    }

    @Test fun reportClockIgnoresLateFramesAndKeepsOnlyBoundedDurations() {
        var now=0L
        val timing=ReportTiming {now}
        val old=timing.start(ReportStep.OPEN)
        now=500_000L
        val first=timing.start(ReportStep.PERIOD)
        timing.finish(old)
        check(timing[ReportStep.OPEN]==null && timing.pending===first)
        now=1_200_000L
        timing.finish(first)
        check(latencyLabel(timing[ReportStep.PERIOD]!!.last)=="менее 1 мс")
        val next=timing.start(ReportStep.PERIOD)
        now=7_200_000L
        timing.finish(next)
        timing.finish(next)
        check(timing[ReportStep.PERIOD]==ReportSample(6_000_000L,700_000L,6_000_000L,2))
        check(latencyLabel(timing[ReportStep.PERIOD]!!.last)=="6 мс")
        val abandoned=timing.start(ReportStep.LIST)
        timing.cancel()
        timing.finish(abandoned)
        check(timing[ReportStep.LIST]==null)
        val beforeReset=timing.start(ReportStep.RECALCULATE)
        timing.clear()
        timing.finish(beforeReset)
        check(ReportStep.entries.all {timing[it]==null})
    }

    @Test fun reportSummarySeparatesFirstPassAndOnlyCountsCompletedRepeats() {
        var now=0L
        val timing=ReportTiming {now}
        fun summary()=timing.summary("1.0",34,150,12637)
        fun record(step:ReportStep,duration:Long) {
            val attempt=timing.start(step)
            now+=duration
            timing.finish(attempt)
        }
        check(summary()==null)
        record(ReportStep.PERIOD,90_000_000L)
        record(ReportStep.PERIOD,6_000_000L)
        record(ReportStep.PERIOD,500_000L)
        record(ReportStep.PERIOD,8_000_000L)
        record(ReportStep.RECALCULATE,2_000_000L)
        val pending=timing.start(ReportStep.LIST)
        timing.cancel()
        timing.finish(pending)
        check(summary()==listOf(
            "FinStock 1.0 · Android API 34 · шрифт 150%",
            "Операций в журнале · 10 000–49 999",
            "Открытие отчётов · нет замеров",
            "Смена периода · первый замер 90 мс",
            "Повторов 3 · минимум менее 1 мс · максимум 8 мс",
            "Пересчёт · первый замер 2 мс",
            "Переход к расшифровке · нет замеров"
        ).joinToString("\n"))
        check(timing[ReportStep.PERIOD]?.max==90_000_000L)
        timing.clear()
        check(summary()==null)
        record(ReportStep.LIST,1_000_000L)
        check("Повторов" !in requireNotNull(summary()))
    }

    @Test fun timingVolumeReportsOnlyTheChosenRange() {
        for((min,max,label) in listOf(Triple(0,99,"до 100"),Triple(100,999,"100–999"),
            Triple(1000,4999,"1 000–4 999"),Triple(5000,9999,"5 000–9 999"),
            Triple(10000,49999,"10 000–49 999"),Triple(50000,Int.MAX_VALUE,"50 000 и более"))) {
            check(operationRange(min)==label && operationRange(max)==label)
        }
        check(runCatching {operationRange(-1)}.isFailure)
    }
}
