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
}
