package com.libreproject.core.data

import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Background work on working copies, one task after another per origin document. Runs in a
 * process-lifetime [scope], so a screen that is going away never blocks on it; opening the same
 * document again waits for it with [awaitIdle].
 */
internal class OriginTaskQueue(private val scope: CoroutineScope) {
    private val pending = ConcurrentHashMap<String, Job>()

    suspend fun awaitIdle(originUri: DocumentUri) {
        pending[originUri.raw]?.join()
    }

    /** A failing [task] must not take the app down with it: nobody is left to tell. */
    fun enqueue(originUri: DocumentUri, task: suspend () -> Unit): Job {
        // Registered before starting, so an open can never miss it.
        val job = pending.compute(originUri.raw) { _, previous ->
            scope.launch(start = CoroutineStart.LAZY) {
                previous?.join()
                suspendRunCatching { task() }
            }
        }!!
        job.invokeOnCompletion { pending.remove(originUri.raw, job) }
        job.start()
        return job
    }
}
