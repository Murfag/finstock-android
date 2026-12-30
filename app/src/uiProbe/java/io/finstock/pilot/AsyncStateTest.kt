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
}
