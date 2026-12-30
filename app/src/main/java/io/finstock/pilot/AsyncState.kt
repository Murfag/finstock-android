package io.finstock.pilot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

// A changed filter must hide old values in the very first frame. Even a late
// completion after cancellation can only write to its own discarded state.
@Composable
internal fun <T> rememberLoad(vararg inputs: Any?, load: suspend () -> T): State<T?> {
    val result = remember(*inputs) { mutableStateOf<T?>(null) }
    LaunchedEffect(result) { result.value = load() }
    return result
}
