package io.finstock.pilot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.ensureActive

// A changed filter must hide old values in the very first frame. Even a late
// completion after cancellation can only write to its own discarded state.
@Composable
internal fun <T> rememberLoad(vararg inputs: Any?, load: suspend () -> T): State<T?> {
    val result = remember(*inputs) { mutableStateOf<T?>(null) }
    LaunchedEffect(result) { result.value = load() }
    return result
}

// A report's parent stays composed while a document is open. Retain one
// completed result there so that the returning scrollable sheet has its full
// height on the first frame. Never put financial data into saved instance state.
internal class ReportLoad<T:Any> {
    private var last:Pair<List<Any?>,T>?=null

    @Composable
    fun read(vararg inputs:Any?, load:suspend ()->T):State<T?> {
        val lookup=inputs.toList()
        val state=remember(this,lookup) {
            mutableStateOf(last?.takeIf {it.first==lookup}?.second)
        }
        LaunchedEffect(state) {
            if(state.value==null) {
                val value=load()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                last=lookup to value
                state.value=value
            }
        }
        return state
    }
}
