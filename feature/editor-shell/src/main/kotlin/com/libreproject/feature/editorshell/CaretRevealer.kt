package com.libreproject.feature.editorshell

import com.libreproject.core.canvas.ViewportController
import com.libreproject.core.canvas.ViewportSnapshot
import com.libreproject.core.model.TwipRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Scrolls to the cursor or a search match after a command that moved it elsewhere in the document; the canvas does not
 * follow the cursor by itself. The engine runs such a command later and does not say when it is done,
 * so for a while every place the cursor comes to rest at is shown, until the user moves the view.
 */
internal class CaretRevealer(
    private val scope: CoroutineScope,
    private val viewportController: ViewportController,
    private val caret: Flow<TwipRect?>,
    private val searchMatch: Flow<TwipRect?>,
) {
    private var job: Job? = null

    /** Puts the cursor at the top, with what follows it on screen. */
    fun reveal() = follow(caret, viewportController::scrollToTop)

    /** Leaves the view alone when the match is on screen already: stepping through matches must not jump. */
    fun revealSearchMatch() = follow(searchMatch, viewportController::scrollIntoView)

    private fun follow(target: Flow<TwipRect?>, scrollTo: (TwipRect) -> ViewportSnapshot) {
        cancel()
        job = scope.launch {
            withTimeoutOrNull(WATCH_MS) { followTarget(target, scrollTo) }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    private suspend fun followTarget(
        target: Flow<TwipRect?>,
        scrollTo: (TwipRect) -> ViewportSnapshot,
    ) = coroutineScope {
        var expected = viewportController.currentSnapshot()
        var hasMoved = false
        target.distinctUntilChanged().collectLatest { rect ->
            // The first place reported is where the cursor was; it may already be the right one.
            val restMs = if (hasMoved) MOVED_REST_MS else UNMOVED_REST_MS
            hasMoved = true
            if (rect == null) return@collectLatest
            delay(restMs)
            if (!viewportController.currentSnapshot().showsSamePlaceAs(expected)) {
                this@coroutineScope.cancel()
                return@collectLatest
            }
            expected = scrollTo(rect)
        }
    }

    /** Going to another sheet or slide moves the view as well; that is not the user's doing. */
    private fun ViewportSnapshot.showsSamePlaceAs(other: ViewportSnapshot): Boolean =
        partIndex != other.partIndex ||
            scrollXPx == other.scrollXPx && scrollYPx == other.scrollYPx && zoomMilli == other.zoomMilli

    internal companion object {
        const val WATCH_MS = 3_000L
        const val UNMOVED_REST_MS = 400L
        const val MOVED_REST_MS = 120L
    }
}
