package com.libreproject.feature.editorshell

import com.libreproject.core.canvas.LongPressDragPhase
import com.libreproject.core.canvas.SelectionHandleKind
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.Twip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Taps, long-press selection drags and selection-handle drags on the document canvas. */
internal class EditorCanvasInputHandler(
    host: EditorHost,
    markModified: () -> Unit,
) : EditorDomainHandler(host, markModified) {

    /**
     * Canvas pointer work runs strictly in arrival order: each gesture step may post several native
     * calls (a DOWN/UP pair), and the next drag point must never overtake them.
     */
    private val pointerQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** Last point of the long-press selection drag in progress, `null` when none is. */
    private var longPressDragPoint: Pair<Twip, Twip>? = null

    init {
        scope.launch {
            for (step in pointerQueue) {
                try {
                    step()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    host.reportEngineError(failure)
                }
            }
        }
    }

    fun handle(intent: EditorIntent.Canvas) {
        when (intent) {
            is EditorIntent.SendDocumentTap -> {
                val session = uiState.value.session ?: return
                enqueuePointer { postClick(session, intent.xTwip, intent.yTwip, clickCount = 1) }
            }
            is EditorIntent.SendDocumentDoubleTap -> {
                val session = uiState.value.session ?: return
                enqueuePointer { postClick(session, intent.xTwip, intent.yTwip, clickCount = 2) }
            }
            is EditorIntent.SendDocumentLongPressDrag -> handleLongPressDrag(intent)
            is EditorIntent.DragSelectionHandle -> dragSelectionHandle(intent)
        }
    }

    private fun enqueuePointer(step: suspend () -> Unit) {
        pointerQueue.trySend(step)
    }

    private suspend fun postClick(session: DocumentSession, xTwip: Twip, yTwip: Twip, clickCount: Int) {
        for (action in listOf(LokEngineGateway.TouchAction.DOWN, LokEngineGateway.TouchAction.UP)) {
            gateway.postTouchEvent(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                action = action,
                xTwip = xTwip,
                yTwip = yTwip,
                clickCount = clickCount,
            )
        }
    }

    private suspend fun postPointer(
        session: DocumentSession,
        action: LokEngineGateway.TouchAction,
        xTwip: Twip,
        yTwip: Twip,
    ) {
        gateway.postTouchEvent(
            sessionId = session.sessionId,
            viewId = session.primaryViewId,
            action = action,
            xTwip = xTwip,
            yTwip = yTwip,
        )
    }

    /**
     * Calc: the long press puts the cell cursor down and the drag extends a cell range, exactly like a
     * mouse drag. Text documents: the long press selects the word under the finger and the drag moves
     * the selection's end while its start stays anchored.
     */
    private fun handleLongPressDrag(intent: EditorIntent.SendDocumentLongPressDrag) {
        val session = uiState.value.session ?: return
        val isCalc = session.family == DocumentFamily.CALC
        val x = intent.xTwip
        val y = intent.yTwip
        when (intent.phase) {
            LongPressDragPhase.START -> {
                longPressDragPoint = x to y
                if (isCalc) {
                    enqueuePointer { postPointer(session, LokEngineGateway.TouchAction.DOWN, x, y) }
                } else {
                    enqueuePointer { postClick(session, x, y, clickCount = 2) }
                }
            }
            LongPressDragPhase.MOVE -> {
                if (longPressDragPoint == null) return
                longPressDragPoint = x to y
                if (isCalc) {
                    enqueuePointer { postPointer(session, LokEngineGateway.TouchAction.MOVE, x, y) }
                } else {
                    enqueuePointer {
                        gateway.setTextSelection(
                            session.sessionId,
                            session.primaryViewId,
                            LokEngineGateway.TextSelectionType.END,
                            x,
                            y,
                        )
                    }
                }
            }
            LongPressDragPhase.END, LongPressDragPhase.CANCEL -> {
                val last = longPressDragPoint ?: return
                longPressDragPoint = null
                // A cancelled gesture still releases the native mouse button, at the last point it reached.
                val (upX, upY) = if (intent.phase == LongPressDragPhase.END) x to y else last
                if (isCalc) {
                    enqueuePointer { postPointer(session, LokEngineGateway.TouchAction.UP, upX, upY) }
                }
            }
        }
    }

    /**
     * Text and cell-range handles move one end of the selection through LOK `setTextSelection`, so the
     * other end stays anchored even when the dragged end crosses it. Shape handles use LOK
     * `setGraphicSelection` (grab on DOWN, drop on UP). The Calc autofill handle is a plain mouse drag.
     */
    private fun dragSelectionHandle(intent: EditorIntent.DragSelectionHandle) {
        val session = uiState.value.session ?: return
        val handle = intent.handle
        val action = intent.action
        val x = intent.xTwip
        val y = intent.yTwip
        val isGraphicHandle = handle.name.startsWith("GRAPHIC_")
        if (session.isReadOnly && (handle == SelectionHandleKind.CELL_AUTO_FILL || isGraphicHandle)) {
            return
        }
        when {
            handle == SelectionHandleKind.CELL_AUTO_FILL -> {
                enqueuePointer { postPointer(session, action, x, y) }
            }
            isGraphicHandle -> {
                val type = when (action) {
                    LokEngineGateway.TouchAction.DOWN -> LokEngineGateway.GraphicSelectionType.START
                    LokEngineGateway.TouchAction.UP -> LokEngineGateway.GraphicSelectionType.END
                    LokEngineGateway.TouchAction.MOVE -> null
                }
                if (type != null) {
                    enqueuePointer {
                        gateway.setGraphicSelection(session.sessionId, session.primaryViewId, type, x, y)
                    }
                }
            }
            action != LokEngineGateway.TouchAction.DOWN -> {
                val type = when (handle) {
                    SelectionHandleKind.START, SelectionHandleKind.CELL_RANGE_TOP_LEFT ->
                        LokEngineGateway.TextSelectionType.START
                    else -> LokEngineGateway.TextSelectionType.END
                }
                enqueuePointer {
                    gateway.setTextSelection(session.sessionId, session.primaryViewId, type, x, y)
                }
            }
        }
        if ((handle == SelectionHandleKind.CELL_AUTO_FILL || isGraphicHandle) &&
            action == LokEngineGateway.TouchAction.UP &&
            !session.isReadOnly
        ) {
            markModified()
        }
    }
}
