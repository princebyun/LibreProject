package com.libreproject.core.designsystem

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Replaces any active snackbar with a new message instead of queueing stale notifications.
 */
class SnackbarReplacer(
    private val scope: CoroutineScope,
    private val hostState: SnackbarHostState,
) {
    private var activeJob: Job? = null

    fun show(message: String) {
        activeJob?.cancel()
        hostState.currentSnackbarData?.dismiss()
        activeJob = scope.launch { hostState.showSnackbar(message) }
    }

    fun cancel() {
        activeJob?.cancel()
        hostState.currentSnackbarData?.dismiss()
    }
}

/**
 * Collects one-shot ViewModel [sideEffects] in a single [LaunchedEffect], supplying a shared
 * [SnackbarReplacer] so rapid status toasts replace cleanly without piling up.
 */
@Composable
fun <T> CollectSideEffects(
    sideEffects: Flow<T>,
    snackbarHostState: SnackbarHostState,
    onEffect: suspend SnackbarReplacer.(T) -> Unit,
) {
    LaunchedEffect(sideEffects, snackbarHostState) {
        val replacer = SnackbarReplacer(this, snackbarHostState)
        sideEffects.collect { effect ->
            replacer.onEffect(effect)
        }
    }
}
