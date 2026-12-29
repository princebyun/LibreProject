package com.libreproject.feature.editorshell

import com.libreproject.core.canvas.LongPressDragPhase
import com.libreproject.core.canvas.SelectionHandleKind
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Taps, mouse input, long-press selection drags and selection-handle drags on the document canvas. */
internal class EditorCanvasInputHandler(
    host: EditorHost,
    markModified: () -> Unit,
    private val commitPendingFormula: suspend () -> Boolean = { true },
) : EditorDomainHandler(host, markModified) {

    /**
     * Canvas pointer work runs strictly in arrival order: each gesture step may post several native
     * calls (a DOWN/UP pair), and the next drag point must never overtake them.
     */
    private val pointerQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** Active long-press selection drag state for latest-only MOVE coalescing (#28). */
    private var activeLongPressDrag: LongPressDragState? = null

    /** Active selection-handle drag state for latest-only MOVE coalescing (#28). */
    private var activeHandleDrag: HandleDragState? = null

    private var mousePress: MousePress? = null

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
                enqueuePointer {
                    val calc = uiState.value.calcState
                    if (session.family == DocumentFamily.CALC &&
                        calc.isFormulaEditing &&
                        !calc.formulaInputText.trimStart().startsWith("=")
                    ) {
                        commitPendingFormula()
                    }
                    gateway.postClick(session, intent.xTwip, intent.yTwip, clickCount = 1)
                }
            }
            is EditorIntent.SendDocumentDoubleTap -> {
                val session = uiState.value.session ?: return
                enqueuePointer { gateway.postClick(session, intent.xTwip, intent.yTwip, clickCount = 2) }
            }
            is EditorIntent.SendDocumentLongPressDrag -> handleLongPressDrag(intent)
            is EditorIntent.SendDocumentMouse -> handleMouse(intent)
            is EditorIntent.DragSelectionHandle -> dragSelectionHandle(intent)
        }
    }

    private fun enqueuePointer(step: suspend () -> Unit) {
        pointerQueue.trySend(step)
    }

    private suspend fun postPointer(
        session: DocumentSession,
        action: LokEngineGateway.TouchAction,
        xTwip: Twip,
        yTwip: Twip,
        clickCount: Int = 1,
        modifiers: Int = 0,
    ) {
        gateway.postTouchEvent(
            sessionId = session.sessionId,
            viewId = session.primaryViewId,
            action = action,
            xTwip = xTwip,
            yTwip = yTwip,
            clickCount = clickCount,
            modifiers = modifiers,
        )
    }

    /**
     * Passes the primary mouse button on as it is: the engine selects text, cells and shapes from it,
     * and reports by itself when it changed the document. Moves come faster than the engine takes
     * them and run ahead of painting, so at most one waits, always with the newest point.
     */
    private fun handleMouse(intent: EditorIntent.SendDocumentMouse) {
        val x = intent.xTwip
        val y = intent.yTwip
        when (intent.action) {
            LokEngineGateway.TouchAction.DOWN -> {
                val session = uiState.value.session ?: return
                if (intent.clickCount == 2 && session.family == DocumentFamily.WRITER && !opensGraphic(session, x, y)) {
                    // Not as a double click: on a field or a footnote that makes the engine open a
                    // dialog it has no layout for, and it does not survive the attempt. The first click
                    // has put the cursor here; the engine runs the command after it.
                    enqueuePointer { selectWord(session, x, y) }
                    return
                }
                // With Shift, a double click on a picture opens such a dialog too.
                val opensInWriter = intent.clickCount == 2 && session.family == DocumentFamily.WRITER
                val modifiers = if (opensInWriter) 0 else intent.modifiers
                val press = MousePress(session, intent.clickCount, modifiers, x, y)
                mousePress = press
                uiState.update { it.copy(isMousePressed = true) }
                enqueuePointer { postMouse(press, LokEngineGateway.TouchAction.DOWN, x, y) }
            }
            LokEngineGateway.TouchAction.MOVE -> {
                val press = mousePress ?: return
                press.x = x
                press.y = y
                if (!press.hasMoved) {
                    // Impress drops a drag that stays still for 400 ms after its first move. From here
                    // that one is always behind it, however long the pointer rests now.
                    press.hasMoved = true
                    val (downX, downY) = press.downPoint
                    enqueuePointer { postMouse(press, LokEngineGateway.TouchAction.MOVE, downX, downY) }
                }
                if (press.isMoveQueued) return
                press.isMoveQueued = true
                enqueuePointer {
                    press.isMoveQueued = false
                    postMouse(press, LokEngineGateway.TouchAction.MOVE, press.x, press.y)
                }
            }
            LokEngineGateway.TouchAction.UP -> {
                val press = mousePress ?: return
                mousePress = null
                uiState.update { it.copy(isMousePressed = false) }
                enqueuePointer { postMouse(press, LokEngineGateway.TouchAction.UP, x, y) }
            }
        }
    }

    /**
     * Unlike a mouse's double click, no click has put the cursor here yet. A click would also follow a
     * link or tick a check box, so the cursor alone is moved. Where the finger is on no word, as on a
     * picture, the long press is a tap.
     */
    private suspend fun selectWordUnderFinger(session: DocumentSession, xTwip: Twip, yTwip: Twip) {
        val state = uiState.value
        if (state.selectionOverlay.graphicSelection != null || state.activeContext in CONTEXTS_LEFT_BY_CLICK) {
            // Only a click leaves the picture, or the text inside a shape, for the text of the document.
            gateway.postClick(session, xTwip, yTwip, clickCount = 1)
            withTimeoutOrNull(CLICK_SETTLE_TIMEOUT_MS) {
                uiState.first {
                    it.selectionOverlay.graphicSelection == null && it.activeContext !in CONTEXTS_LEFT_BY_CLICK
                }
            }
        } else {
            gateway.setTextSelection(
                session.sessionId,
                session.primaryViewId,
                LokEngineGateway.TextSelectionType.RESET,
                xTwip,
                yTwip,
            )
        }
        // Nothing new is reported when the word was selected already, or when no word comes before the finger.
        val word = selectWordAtCursor(session) ?: uiState.value.selectionOverlay.textSelectionRects
        val isUnderFinger = word.any { it.isAt(xTwip.value, yTwip.value, FINGER_TOLERANCE_TWIPS) }
        if (!isUnderFinger) gateway.postClick(session, xTwip, yTwip, clickCount = 1)
    }

    /** The rectangles of the word the engine selected, `null` when it did not report a new one in time. */
    private suspend fun selectWordAtCursor(session: DocumentSession): List<TwipRect>? {
        val before = uiState.value.selectionOverlay.textSelectionRects
        gateway.postUnoCall(session, UnoCommand.SELECT_WORD)
        return withTimeoutOrNull(WORD_SELECTION_TIMEOUT_MS) {
            uiState.map { it.selectionOverlay.textSelectionRects }.first { it.isNotEmpty() && it != before }
        }
    }

    /**
     * Selects the word at the cursor. Where there is none, as on an empty line, the engine goes back
     * to the word before it, which may be a page away; that one is let go again.
     */
    private suspend fun selectWord(session: DocumentSession, xTwip: Twip, yTwip: Twip) {
        // The pointer may be past the end of the line whose last word the cursor is at.
        val caret = uiState.value.selectionOverlay.caretRect
        val word = selectWordAtCursor(session) ?: return
        val isHere = word.any { rect ->
            rect.isAt(xTwip.value, yTwip.value) ||
                (caret != null && rect.isAt(caret.x.value, (caret.y.value + caret.bottom.value) / 2))
        }
        if (!isHere) gateway.postClick(session, xTwip, yTwip, clickCount = 1)
    }

    private fun TwipRect.isAt(xTwip: Long, yTwip: Long, fingerTwips: Long = 0L): Boolean {
        val sideTwips = maxOf(fingerTwips, CARET_TOLERANCE_TWIPS)
        return xTwip in (x.value - sideTwips)..(right.value + sideTwips) &&
            yTwip in (y.value - fingerTwips)..(bottom.value + fingerTwips)
    }

    /** A double click there opens the selected shape or object for editing. */
    private fun opensGraphic(session: DocumentSession, xTwip: Twip, yTwip: Twip): Boolean {
        val bounds = uiState.value.selectionOverlay.graphicSelection?.bounds
        return !session.isReadOnly && bounds != null && !bounds.isEmpty &&
            xTwip.value in bounds.x.value..bounds.right.value &&
            yTwip.value in bounds.y.value..bounds.bottom.value
    }

    private suspend fun postMouse(press: MousePress, action: LokEngineGateway.TouchAction, xTwip: Twip, yTwip: Twip) =
        postPointer(press.session, action, xTwip, yTwip, press.clickCount, press.modifiers)

    /**
     * The mouse button from its press to its release. It keeps its document, as the release must reach
     * the one that got the press, and its own waiting move, which the next press must not change.
     */
    private class MousePress(
        val session: DocumentSession,
        val clickCount: Int,
        val modifiers: Int,
        var x: Twip,
        var y: Twip,
    ) {
        val downPoint: Pair<Twip, Twip> = x to y
        var hasMoved = false
        var isMoveQueued = false
    }

    private companion object {
        /** How long the engine gets to report that a click left the selected object. */
        const val CLICK_SETTLE_TIMEOUT_MS = 200L

        /** A finger on a word is often a little beside it: about 2 mm. */
        const val FINGER_TOLERANCE_TWIPS = 120L

        /** Where the engine keeps the cursor inside an object, wherever [LokEngineGateway.setTextSelection] points. */
        val CONTEXTS_LEFT_BY_CLICK = setOf(
            EditingContext.DRAW_SHAPE,
            EditingContext.GRAPHIC_IMAGE,
            EditingContext.EMBEDDED_CHART,
            EditingContext.EMBEDDED_MATH,
            EditingContext.ANNOTATION_COMMENT,
        )

        /** How long the engine gets to report the word it selected; the pointer input after it waits. */
        const val WORD_SELECTION_TIMEOUT_MS = 500L

        /** The cursor stands at the edge of a word, give or take a rounded pixel; less than a cell's padding. */
        const val CARET_TOLERANCE_TWIPS = 30L
    }

    private class LongPressDragState(
        val session: DocumentSession,
        val isCalc: Boolean,
        var x: Twip,
        var y: Twip,
    ) {
        var isMoveQueued = false
    }

    private class HandleDragState(
        val session: DocumentSession,
        val handle: SelectionHandleKind,
        var x: Twip,
        var y: Twip,
    ) {
        var isMoveQueued = false
    }

    /**
     * Calc: the long press puts the cell cursor down and the drag extends a cell range, exactly like a
     * mouse drag. Other documents: the long press selects the word under the finger and the drag moves
     * the selection's end while its start stays anchored. Moves are coalesced so at most one MOVE waits
     * in [pointerQueue], always using the latest finger coordinates (#28).
     * One still waiting when the finger lifts is sent all the same: it is where the selection ends.
     */
    private fun handleLongPressDrag(intent: EditorIntent.SendDocumentLongPressDrag) {
        val session = uiState.value.session ?: return
        val isCalc = session.family == DocumentFamily.CALC
        val x = intent.xTwip
        val y = intent.yTwip
        when (intent.phase) {
            LongPressDragPhase.START -> {
                val drag = LongPressDragState(session, isCalc, x, y)
                activeLongPressDrag = drag
                if (isCalc) {
                    enqueuePointer { postPointer(session, LokEngineGateway.TouchAction.DOWN, x, y) }
                } else if (session.family == DocumentFamily.WRITER && !opensGraphic(session, x, y)) {
                    // No double click here either, see handleMouse.
                    enqueuePointer { selectWordUnderFinger(session, x, y) }
                } else {
                    enqueuePointer { gateway.postClick(session, x, y, clickCount = 2) }
                }
            }
            LongPressDragPhase.MOVE -> {
                val drag = activeLongPressDrag ?: return
                drag.x = x
                drag.y = y
                if (drag.isMoveQueued) return
                drag.isMoveQueued = true
                enqueuePointer {
                    drag.isMoveQueued = false
                    if (drag.isCalc) {
                        postPointer(drag.session, LokEngineGateway.TouchAction.MOVE, drag.x, drag.y)
                    } else {
                        gateway.setTextSelection(
                            drag.session.sessionId,
                            drag.session.primaryViewId,
                            LokEngineGateway.TextSelectionType.END,
                            drag.x,
                            drag.y,
                        )
                    }
                }
            }
            LongPressDragPhase.END, LongPressDragPhase.CANCEL -> {
                val drag = activeLongPressDrag ?: return
                activeLongPressDrag = null
                // A cancelled gesture still releases the native mouse button, at the last point it reached.
                val (upX, upY) = if (intent.phase == LongPressDragPhase.END) x to y else drag.x to drag.y
                if (drag.isCalc) {
                    enqueuePointer { postPointer(drag.session, LokEngineGateway.TouchAction.UP, upX, upY) }
                }
            }
        }
    }

    /**
     * Text and cell-range handles move one end of the selection through LOK `setTextSelection`, so the
     * other end stays anchored even when the dragged end crosses it. Shape handles use LOK
     * `setGraphicSelection` (grab on DOWN, drop on UP). The Calc autofill handle is a plain mouse drag.
     * MOVE events are coalesced with a latest-only rule (#28).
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
                when (action) {
                    LokEngineGateway.TouchAction.DOWN -> {
                        activeHandleDrag = HandleDragState(session, handle, x, y)
                        enqueuePointer { postPointer(session, action, x, y) }
                    }
                    LokEngineGateway.TouchAction.MOVE -> {
                        val drag = activeHandleDrag?.takeIf { it.handle == handle }
                            ?: HandleDragState(session, handle, x, y).also { activeHandleDrag = it }
                        drag.x = x
                        drag.y = y
                        if (drag.isMoveQueued) return
                        drag.isMoveQueued = true
                        enqueuePointer {
                            drag.isMoveQueued = false
                            postPointer(drag.session, LokEngineGateway.TouchAction.MOVE, drag.x, drag.y)
                        }
                    }
                    LokEngineGateway.TouchAction.UP -> {
                        val drag = activeHandleDrag
                        activeHandleDrag = null
                        enqueuePointer { postPointer(drag?.session ?: session, action, x, y) }
                    }
                }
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
            action == LokEngineGateway.TouchAction.DOWN -> {
                activeHandleDrag = HandleDragState(session, handle, x, y)
            }
            action == LokEngineGateway.TouchAction.MOVE -> {
                val type = when (handle) {
                    SelectionHandleKind.START, SelectionHandleKind.CELL_RANGE_TOP_LEFT ->
                        LokEngineGateway.TextSelectionType.START
                    else -> LokEngineGateway.TextSelectionType.END
                }
                val drag = activeHandleDrag?.takeIf { it.handle == handle }
                    ?: HandleDragState(session, handle, x, y).also { activeHandleDrag = it }
                drag.x = x
                drag.y = y
                if (drag.isMoveQueued) return
                drag.isMoveQueued = true
                enqueuePointer {
                    drag.isMoveQueued = false
                    gateway.setTextSelection(drag.session.sessionId, drag.session.primaryViewId, type, drag.x, drag.y)
                }
            }
            action == LokEngineGateway.TouchAction.UP -> {
                val drag = activeHandleDrag
                activeHandleDrag = null
                val type = when (handle) {
                    SelectionHandleKind.START, SelectionHandleKind.CELL_RANGE_TOP_LEFT ->
                        LokEngineGateway.TextSelectionType.START
                    else -> LokEngineGateway.TextSelectionType.END
                }
                enqueuePointer {
                    gateway.setTextSelection(drag?.session?.sessionId ?: session.sessionId, drag?.session?.primaryViewId ?: session.primaryViewId, type, x, y)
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
