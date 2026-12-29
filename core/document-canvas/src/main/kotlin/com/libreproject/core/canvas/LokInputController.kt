package com.libreproject.core.canvas

import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic FIFO IME & hardware-keyboard event controller backed by a single-consumer
 * unbounded [Channel]. Separated from Android [android.view.inputmethod.BaseInputConnection] for
 * pure JVM testability and strict ordering across rapid Hangul jamo bursts and IME batch edits.
 */
class LokInputController(
    private val sessionIdProvider: () -> SessionId,
    private val viewIdProvider: () -> ViewId,
    private val isReadOnlyProvider: () -> Boolean,
    private val familyProvider: () -> DocumentFamily,
    private val lokEngineGateway: LokEngineGateway,
    scope: CoroutineScope,
    private val onHardwareShortcut: (UnoCommand) -> Unit = {},
    private val onDocumentEdited: () -> Unit = {},
    /** Combines a dead key's spacing accent with the next character; 0 when they do not combine. */
    deadCharCombiner: (accent: Int, c: Int) -> Int = KeyCharacterMap::getDeadChar,
    /** Invoked on the calling thread whenever active IME preedit composition changes. */
    private val onCompositionStateChanged: (composingText: String, isComposing: Boolean) -> Unit = { _, _ -> },
    /** Invoked on typing or keyboard navigation so the canvas can auto-scroll to keep the caret visible (#25). */
    private val onInputActivity: () -> Unit = {},
) {
    private sealed interface InputOperation {
        data class ExtText(
            val sessionId: SessionId,
            val viewId: ViewId,
            val phase: LokEngineGateway.ImeCompositionPhase,
            val text: String,
        ) : InputOperation

        /** Single merged PRESS+RELEASE keystroke taking one native lock (#51, G19). */
        data class KeyStroke(
            val sessionId: SessionId,
            val viewId: ViewId,
            val charCode: Int,
            val keyCode: Int,
            val isRepeat: Boolean = false,
        ) : InputOperation

        data class Uno(
            val sessionId: SessionId,
            val viewId: ViewId,
            val command: UnoCommand,
        ) : InputOperation

        /** Fires after all earlier key/IME operations have reached the gateway (e.g. Ctrl+S waits for typed text). */
        data class ShortcutCallback(val command: UnoCommand) : InputOperation

        /** Completes once every operation queued before it has reached the gateway. */
        class Barrier(val reached: CompletableDeferred<Unit>) : InputOperation
    }

    private val queue = Channel<InputOperation>(Channel.UNLIMITED)
    private val pendingOperations = AtomicInteger(0)
    private val pendingRepeatKeys = AtomicInteger(0)
    private val deadKeys = DeadKeyStateMachine(deadCharCombiner)

    private val consumerJob: Job = scope.launch {
        for (op in queue) {
            try {
                dispatch(op)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Keep the input queue alive after an isolated engine error (e.g. session closed).
                if (op is InputOperation.Barrier) op.reached.complete(Unit)
            } finally {
                if (op is InputOperation.KeyStroke && op.isRepeat) {
                    pendingRepeatKeys.decrementAndGet()
                }
                pendingOperations.decrementAndGet()
            }
        }
    }

    private suspend fun dispatch(op: InputOperation) {
        when (op) {
            is InputOperation.ExtText -> lokEngineGateway.postImeExtTextInput(
                sessionId = op.sessionId,
                viewId = op.viewId,
                phase = op.phase,
                text = op.text,
            )
            is InputOperation.KeyStroke -> lokEngineGateway.postKeyStroke(
                sessionId = op.sessionId,
                viewId = op.viewId,
                charCode = op.charCode,
                keyCode = op.keyCode,
            )
            is InputOperation.Uno -> lokEngineGateway.postUnoCommand(
                sessionId = op.sessionId,
                viewId = op.viewId,
                command = op.command,
            )
            is InputOperation.ShortcutCallback -> onHardwareShortcut(op.command)
            is InputOperation.Barrier -> op.reached.complete(Unit)
        }
    }

    private var composingText: String = ""
    private var isComposing: Boolean = false

    private var isTextCursorVisible: Boolean = false

    /** Typed since the text cursor was last reported: the engine's report of a cell being edited comes later. */
    private var hasTypedSinceReport: Boolean = false

    /** The key that ends the edit of a cell was sent; the report that hides its text cursor is still to come. */
    private var isEndOfEditPending: Boolean = false

    /** The engine shows (or hides) its text cursor; in Calc that tells whether a cell is being edited. */
    fun onTextCursorVisibilityChanged(isVisible: Boolean) {
        isTextCursorVisible = isVisible
        // About the cell left before, not about the one that was typed into since.
        if (!isEndOfEditPending) hasTypedSinceReport = false
        if (!isVisible) isEndOfEditPending = false
    }

    /** The cursor may go elsewhere now: typing that started no edit, as in a protected cell, is over. */
    fun onCanvasPress() {
        hasTypedSinceReport = false
        isEndOfEditPending = false
    }

    val activeComposingText: String
        get() = if (isComposing) composingText else ""

    /** `true` when no composition is open and every queued input already reached the gateway. */
    val isIdle: Boolean
        get() = !isComposing && pendingOperations.get() == 0

    /** `true` while the IME holds an uncommitted (preedit) composition. */
    val isComposingNow: Boolean
        get() = isComposing

    private fun updateCompositionState(nextText: String, nextComposing: Boolean) {
        if (composingText == nextText && isComposing == nextComposing) return
        composingText = nextText
        isComposing = nextComposing
        onCompositionStateChanged(nextText, nextComposing)
    }

    /**
     * Suspends until every input queued so far has been posted to the gateway, so an event sent
     * afterwards (a canvas tap, a toolbar command) is ordered after the typed text. Returns at once
     * when the controller is already closed.
     */
    suspend fun awaitDrained() {
        val reached = CompletableDeferred<Unit>()
        if (!send(InputOperation.Barrier(reached))) return
        reached.await()
    }

    /** Forgets a hardware dead key waiting for its letter, e.g. when the canvas loses keyboard focus. */
    fun dropPendingDeadKey() {
        deadKeys.clear()
    }

    fun onSetComposingText(text: CharSequence): Boolean {
        // Soft-keyboard input ends a hardware dead key that was waiting for its letter.
        deadKeys.clear()
        if (isReadOnlyProvider()) return false
        val next = text.toString()
        if (next.isEmpty()) {
            if (isComposing) {
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMPOSING, "")
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMMITTED, "")
                updateCompositionState("", false)
            }
            return true
        }
        updateCompositionState(next, true)
        enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMPOSING, next)
        return true
    }

    fun onCommitText(text: CharSequence): Boolean {
        deadKeys.clear()
        return commitText(text)
    }

    /** Commits [text] into the document; also how typed non-ASCII characters reach it. */
    private fun commitText(text: CharSequence): Boolean {
        if (isReadOnlyProvider()) return false
        val committed = text.toString()
        if (committed.isEmpty()) {
            if (isComposing) {
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMPOSING, "")
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMMITTED, "")
                updateCompositionState("", false)
            }
            return true
        }

        val segments = committed.split('\n')
        for (index in segments.indices) {
            val segment = segments[index]
            if (segment.isNotEmpty()) {
                // Upstream LibreOfficeKit LOK_EXT_TEXTINPUT_END commits whatever text is currently
                // in the ExtTextInput preedit buffer, so ensure COMPOSING matches before COMMITTED.
                val matchesCurrentPreedit = index == 0 && isComposing && composingText == segment
                if (!matchesCurrentPreedit) {
                    enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMPOSING, segment)
                }
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMMITTED, segment)
                updateCompositionState("", false)
            } else if (index == 0 && isComposing && composingText.isNotEmpty()) {
                // Commit pending Hangul syllable before inserting a newline (e.g., commitText("\n")).
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMMITTED, composingText)
                updateCompositionState("", false)
            }

            if (index < segments.lastIndex) {
                enqueueKeyPressAndRelease(charCode = 13, keyCode = LokVclKeyCodes.KEY_RETURN)
            }
        }
        onDocumentEdited()
        return true
    }

    fun onFinishComposingText(): Boolean {
        if (!isComposing) return true
        val pending = composingText
        updateCompositionState("", false)
        if (pending.isNotEmpty()) {
            enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMMITTED, pending)
            onDocumentEdited()
        }
        return true
    }

    fun onDeleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (isReadOnlyProvider()) return false
        val safeBefore = beforeLength.coerceAtLeast(0)
        val safeAfter = afterLength.coerceAtLeast(0)
        if (safeBefore == 0 && safeAfter == 0) return true

        if (isComposing) {
            onFinishComposingText()
        }
        repeat(safeBefore) { enqueueBackspace(vclModifiers = 0) }
        repeat(safeAfter) {
            enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_DELETE)
        }
        onDocumentEdited()
        return true
    }

    fun onPerformEditorAction(editorAction: Int): Boolean {
        if (isReadOnlyProvider()) return false
        onFinishComposingText()
        when (editorAction) {
            EditorInfo.IME_ACTION_NEXT -> {
                enqueueKeyPressAndRelease(charCode = 9, keyCode = LokVclKeyCodes.KEY_TAB)
                onDocumentEdited()
            }
            EditorInfo.IME_ACTION_NONE,
            EditorInfo.IME_ACTION_UNSPECIFIED -> Unit
            else -> {
                enqueueKeyPressAndRelease(charCode = 13, keyCode = LokVclKeyCodes.KEY_RETURN)
                onDocumentEdited()
            }
        }
        return true
    }

    fun onKeyEvent(event: KeyEvent): Boolean {
        return onKeyEvent(
            androidKeyCode = event.keyCode,
            action = event.action,
            unicodeChar = event.unicodeChar,
            isCtrlPressed = event.isCtrlPressed,
            isShiftPressed = event.isShiftPressed,
            isAltPressed = event.isAltPressed,
            altSelectsCharacter = altSelectsCharacter(
                isAltPressed = event.isAltPressed,
                isCtrlPressed = event.isCtrlPressed,
                unicodeChar = event.unicodeChar,
                unicodeCharWithoutAlt = event.getUnicodeChar(event.metaState and KeyEvent.META_ALT_MASK.inv()),
            ),
            isRepeat = event.repeatCount > 0,
        )
    }

    /** An edit command chosen on the soft keyboard (`android.R.id.copy`, …). */
    fun onContextMenuAction(id: Int): Boolean {
        val command = when (id) {
            android.R.id.copy -> UnoCommand.COPY
            android.R.id.cut -> UnoCommand.CUT
            android.R.id.paste -> UnoCommand.PASTE
            android.R.id.pasteAsPlainText -> UnoCommand.PASTE_UNFORMATTED
            android.R.id.selectAll -> UnoCommand.SELECT_ALL
            android.R.id.undo -> UnoCommand.UNDO
            android.R.id.redo -> UnoCommand.REDO
            else -> return false
        }
        return onShortcut(command)
    }

    private fun onShortcut(command: UnoCommand): Boolean {
        if (!LokKeyMapping.isReadOnlyAllowedShortcut(command) && isReadOnlyProvider()) return false
        onFinishComposingText()
        if (!LokKeyMapping.isShellOrchestratedOnly(command)) enqueueUno(command)
        // Queue the callback behind earlier text/key operations so Ctrl+S waits for typed characters.
        send(InputOperation.ShortcutCallback(command))
        if (!LokKeyMapping.isNonMutatingShortcut(command)) onDocumentEdited()
        return true
    }

    /**
     * [unicodeChar] is `KeyEvent.getUnicodeChar()`: it carries [KeyCharacterMap.COMBINING_ACCENT] for a
     * dead key. [altSelectsCharacter] means Alt is AltGr for this key and [unicodeChar] is its character.
     */
    fun onKeyEvent(
        androidKeyCode: Int,
        action: Int,
        unicodeChar: Int,
        isCtrlPressed: Boolean,
        isShiftPressed: Boolean,
        isAltPressed: Boolean,
        altSelectsCharacter: Boolean = false,
        isRepeat: Boolean = false,
    ): Boolean {
        if (LokKeyMapping.isSystemNavigationKey(androidKeyCode)) return false
        val typesCharacter = unicodeChar != 0 &&
            !isCtrlPressed &&
            (!isAltPressed || altSelectsCharacter) &&
            (deadKeys.isDeadKey(unicodeChar) || !Character.isISOControl(unicodeChar))
        if (action == KeyEvent.ACTION_UP) {
            return typesCharacter || LokKeyMapping.isHandledKeyCode(androidKeyCode, isCtrlPressed, isAltPressed)
        }
        if (action != KeyEvent.ACTION_DOWN) return false

        // A pending dead key only combines with the character typed next: any other key drops it.
        if (deadKeys.hasPendingAccent && !typesCharacter && !LokKeyMapping.isModifierKey(androidKeyCode)) {
            deadKeys.clear()
            if (androidKeyCode == KeyEvent.KEYCODE_DEL) return true
        }

        // 1. Hardware Ctrl+Alt shortcuts (e.g. Ctrl+Alt+M insert comment)
        if (isCtrlPressed && isAltPressed && androidKeyCode == KeyEvent.KEYCODE_M) {
            if (isReadOnlyProvider()) return false
            onFinishComposingText()
            // Only opens the comments panel: the engine would insert an empty comment right away.
            send(InputOperation.ShortcutCallback(UnoCommand.INSERT_ANNOTATION))
            return true
        }

        // 2. Hardware Ctrl+Key shortcuts (ARCHITECTURE.md Section 7.3)
        if (isCtrlPressed && !isAltPressed) {
            val shortcut = LokKeyMapping.mapCtrlShortcut(androidKeyCode, isShiftPressed)
            if (shortcut != null) return onShortcut(shortcut)
        }

        // 3. Special desktop function, backspace & navigation keys
        if (androidKeyCode == KeyEvent.KEYCODE_F5 && !isCtrlPressed && !isAltPressed && !isShiftPressed) {
            onFinishComposingText()
            send(InputOperation.ShortcutCallback(UnoCommand.IMPRESS_PRESENTATION))
            return true
        }
        if (androidKeyCode == KeyEvent.KEYCODE_F11 && !isCtrlPressed && !isAltPressed && !isShiftPressed) {
            onFinishComposingText()
            send(InputOperation.ShortcutCallback(UnoCommand.DESIGNER_DIALOG))
            return true
        }

        val vclMod = LokKeyMapping.computeVclModifiers(isShiftPressed, isCtrlPressed, isAltPressed)
        if (androidKeyCode == KeyEvent.KEYCODE_DEL) {
            if (isReadOnlyProvider()) return false
            if (isComposing && composingText.isNotEmpty()) {
                onSetComposingText(composingText.dropLast(1))
            } else {
                enqueueBackspace(vclMod, isRepeat = isRepeat)
                onDocumentEdited()
            }
            return true
        }

        LokKeyMapping.mapSpecialKey(androidKeyCode)?.let { spec ->
            if (spec.requiresWritable && isReadOnlyProvider()) return false
            if (LokKeyMapping.opensUnbundledUi(spec.vclKeyCode, vclMod, familyProvider())) return true
            onFinishComposingText()
            enqueueKeyPressAndRelease(charCode = spec.charCode, keyCode = spec.vclKeyCode or vclMod, isRepeat = isRepeat)
            if (spec.marksEdited) onDocumentEdited()
            return true
        }

        // 4. Printable physical keyboard character, AltGr characters and dead keys included
        if (typesCharacter) {
            if (isReadOnlyProvider()) {
                deadKeys.clear()
                return false
            }
            onFinishComposingText()
            deadKeys.acceptCharacter(unicodeChar) { cp -> typeCodePoint(cp, isRepeat = isRepeat) }
            return true
        }

        return false
    }

    /** Types one character: ASCII as a key press like the desktop, anything else as committed text. */
    private fun typeCodePoint(codePoint: Int, isRepeat: Boolean = false) {
        when {
            codePoint in 32..126 -> {
                val vclKey = if (codePoint == 32) LokVclKeyCodes.KEY_SPACE else 0
                enqueueKeyPressAndRelease(charCode = codePoint, keyCode = vclKey, isRepeat = isRepeat)
                onDocumentEdited()
            }
            Character.isValidCodePoint(codePoint) -> commitText(String(Character.toChars(codePoint)))
            else -> Unit
        }
    }

    fun close() {
        onFinishComposingText()
        queue.close()
    }

    private fun send(op: InputOperation): Boolean {
        if (op is InputOperation.KeyStroke && op.isRepeat) {
            // Coalesce/shed excess repeat keys when the engine queue backs up so releasing a held
            // arrow/backspace key stops promptly (#51, G19).
            if (pendingRepeatKeys.get() >= MAX_QUEUED_REPEAT_KEYS) return true
            pendingRepeatKeys.incrementAndGet()
        }
        pendingOperations.incrementAndGet()
        val sent = queue.trySend(op).isSuccess
        if (!sent) {
            if (op is InputOperation.KeyStroke && op.isRepeat) pendingRepeatKeys.decrementAndGet()
            pendingOperations.decrementAndGet()
        }
        return sent
    }

    /**
     * On a selected cell the engine answers Backspace with its "Delete Contents" dialog, which it has
     * no layout for and does not survive. Delete clears the cell without asking. While a cell is being
     * edited, Backspace with Shift deletes a character just the same, and should the edit have ended
     * meanwhile it only undoes the selection of a range.
     */
    private fun enqueueBackspace(vclModifiers: Int, isRepeat: Boolean = false) {
        val keyCode = when {
            vclModifiers != 0 || familyProvider() != DocumentFamily.CALC -> LokVclKeyCodes.KEY_BACKSPACE or vclModifiers
            isTextCursorVisible || hasTypedSinceReport -> LokVclKeyCodes.KEY_BACKSPACE or LokVclKeyCodes.MOD_SHIFT
            else -> LokVclKeyCodes.KEY_DELETE
        }
        enqueueKeyPressAndRelease(charCode = 0, keyCode = keyCode, isRepeat = isRepeat)
    }

    private fun enqueueExtText(phase: LokEngineGateway.ImeCompositionPhase, text: String) {
        hasTypedSinceReport = true
        onInputActivity()
        send(
            InputOperation.ExtText(
                sessionId = sessionIdProvider(),
                viewId = viewIdProvider(),
                phase = phase,
                text = text,
            ),
        )
    }

    private fun enqueueKeyPressAndRelease(charCode: Int, keyCode: Int, isRepeat: Boolean = false) {
        val key = keyCode and LokVclKeyCodes.MODIFIER_MASK.inv()
        when {
            charCode >= ' '.code || key == LokVclKeyCodes.KEY_F2 -> hasTypedSinceReport = true
            // Enter, Tab, Escape and the arrows end the edit of a cell that was just typed into.
            key in LokVclKeyCodes.KEY_DOWN..LokVclKeyCodes.KEY_TAB -> {
                isEndOfEditPending = isTextCursorVisible || hasTypedSinceReport
                hasTypedSinceReport = false
            }
        }
        onInputActivity()
        val sid = sessionIdProvider()
        val vid = viewIdProvider()
        send(InputOperation.KeyStroke(sid, vid, charCode, keyCode, isRepeat = isRepeat))
    }

    private fun enqueueUno(command: UnoCommand) {
        send(
            InputOperation.Uno(
                sessionId = sessionIdProvider(),
                viewId = viewIdProvider(),
                command = command,
            ),
        )
    }

    internal companion object {
        const val MAX_QUEUED_REPEAT_KEYS = 3
    }
}
