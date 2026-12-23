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
) : EditorDomainHandler(host, markModified) {

    /**
     * Canvas pointer work runs strictly in arrival order: each gesture step may post several native
     * calls (a DOWN/UP pair), and the next drag point must never overtake them.
     */
    private val pointerQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** Last point of the long-press selection drag in progress, `null` when none is. */
    private var longPressDragPoint: Pair<Twip, Twip>? = null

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
                enqueuePointer { postClick(session, intent.xTwip, intent.yTwip, clickCount = 1) }
            }
            is EditorIntent.SendDocumentDoubleTap -> {
                val session = uiState.value.session ?: return
                enqueuePointer { postClick(session, intent.xTwip, intent.yTwip, clickCount = 2) }
            }
            is EditorIntent.SendDocumentLongPressDrag -> handleLongPressDrag(intent)
            is EditorIntent.SendDocumentMouse -> handleMouse(intent)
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
            postClick(session, xTwip, yTwip, clickCount = 1)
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
        if (!isUnderFinger) postClick(session, xTwip, yTwip, clickCount = 1)
    }

    /** The rectangles of the word the engine selected, `null` when it did not report a new one in time. */
    private suspend fun selectWordAtCursor(session: DocumentSession): List<TwipRect>? {
        val before = uiState.value.selectionOverlay.textSelectionRects
        gateway.postUnoCommand(session.sessionId, session.primaryViewId, UnoCommand.SELECT_WORD)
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
        if (!isHere) postClick(session, xTwip, yTwip, clickCount = 1)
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

    /**
     * Calc: the long press puts the cell cursor down and the drag extends a cell range, exactly like a
     * mouse drag. Other documents: the long press selects the word under the finger and the drag moves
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
                } else if (session.family == DocumentFamily.WRITER && !opensGraphic(session, x, y)) {
                    // No double click here either, see handleMouse.
                    enqueuePointer { selectWordUnderFinger(session, x, y) }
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
