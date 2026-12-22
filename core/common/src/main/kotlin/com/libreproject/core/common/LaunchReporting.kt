package com.libreproject.core.common

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * [launch] for scopes without an exception handler, such as a ViewModel's: there an uncaught failure
 * (a database or disk error) ends the app. [onFailure] gets it instead, but never a cancellation.
 * [onFinally] runs last in every case, for state that must not stay set ("creating…").
 */
fun CoroutineScope.launchReporting(
    onFailure: (Throwable) -> Unit,
    onFinally: () -> Unit = {},
    block: suspend CoroutineScope.() -> Unit,
): Job = launch {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        onFailure(failure)
    } finally {
        onFinally()
    }
}
