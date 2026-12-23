package com.libreproject.core.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Orders canvas actions (taps, long-press and handle drags, drops, toolbar commands) after the
 * keyboard input that came before them.
 *
 * Typed text travels through [LokInputController]'s own queue, while canvas actions go through the
 * screen's ViewModel. Without this ordering, a tap made while a Hangul syllable is still composing
 * could move the cursor before that syllable is committed, and the syllable would land in the new
 * position. [submit] therefore commits any open composition right away (then [onCompositionCommitted]
 * resets the IME, which still believes it is composing), waits until every queued input reached the
 * engine, and only then runs the action. With nothing pending, the action runs at once.
 *
 * Must be used from a single (the main) thread.
 */
class CanvasInputSequencer(
    scope: CoroutineScope,
    private val inputController: LokInputController,
) {
    /** Called after [submit] committed an open composition; the canvas restarts the IME connection here. */
    var onCompositionCommitted: () -> Unit = {}

    private val actions = Channel<() -> Unit>(Channel.UNLIMITED)

    /** Actions accepted by [submit] that have not run yet. Main thread only. */
    private var queuedActions = 0

    init {
        scope.launch {
            for (action in actions) {
                try {
                    inputController.awaitDrained()
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // Never kill the sequencer loop on an isolated action failure.
                } finally {
                    queuedActions--
                }
            }
        }
    }

    fun submit(action: () -> Unit) {
        commitOpenComposition()
        if (queuedActions == 0 && inputController.isIdle) {
            action()
            return
        }
        queuedActions++
        if (actions.trySend(action).isFailure) {
            // Closed: the canvas is leaving and its controller with it, so nothing is left to wait for.
            queuedActions--
            action()
        }
    }

    /** [submit] for an [action] that may move the cursor elsewhere, such as a press on the document. */
    fun submitPress(action: () -> Unit) {
        submit(action)
        // Not once the action runs: what is typed until then belongs to the new place.
        inputController.onCanvasPress()
    }

    fun close() {
        actions.close()
    }

    private fun commitOpenComposition() {
        if (!inputController.isComposingNow) return
        inputController.onFinishComposingText()
        onCompositionCommitted()
    }
}

/**
 * Lets the screen around the canvas (toolbars, sheets, menus) order its commands after the canvas's
 * keyboard input and give keyboard focus back to the document. Inert until a [DocumentTiledSurface]
 * attaches to it.
 */
@Stable
class CanvasInputBridge {
    private var sequencer: CanvasInputSequencer? = null
    private var focusCanvas: (() -> Unit)? = null

    /** Commits any open IME composition and runs [action] once all typed input reached the engine. */
    fun runAfterComposition(action: () -> Unit) {
        val active = sequencer
        // A command such as another sheet or the name box moves the cursor as well.
        if (active == null) action() else active.submitPress(action)
    }

    /** Moves keyboard focus back to the document canvas, without opening the soft keyboard. */
    fun restoreCanvasFocus() {
        focusCanvas?.invoke()
    }

    internal fun attach(sequencer: CanvasInputSequencer, focusCanvas: () -> Unit) {
        this.sequencer = sequencer
        this.focusCanvas = focusCanvas
    }

    internal fun detach(sequencer: CanvasInputSequencer) {
        if (this.sequencer !== sequencer) return
        this.sequencer = null
        this.focusCanvas = null
    }
}

@Composable
fun rememberCanvasInputBridge(): CanvasInputBridge = remember { CanvasInputBridge() }

/**
 * Releases a shared resource once every holder let go of it. Used for the drag-and-drop URI grant:
 * the drop handler holds it while it hands the dropped items out, and each image item holds it until
 * its content was copied, so the grant outlives the (synchronous) drop callback exactly as long as
 * an asynchronous copy still needs it.
 */
class SharedReleaseLatch(private val onReleased: () -> Unit) {
    private val holders = AtomicInteger(0)
    private val released = AtomicBoolean(false)

    /** Takes a hold. The returned function lets go of it; calling it more than once has no further effect. */
    fun acquire(): () -> Unit {
        check(!released.get()) { "Latch already released" }
        holders.incrementAndGet()
        val letGo = AtomicBoolean(false)
        return {
            if (letGo.compareAndSet(false, true) && holders.decrementAndGet() == 0 &&
                released.compareAndSet(false, true)
            ) {
                onReleased()
            }
        }
    }

    val isReleased: Boolean
        get() = released.get()
}
