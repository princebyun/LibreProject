package com.libreproject.core.canvas

import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Upstream LibreOffice VCL key codes (`include/vcl/keycodes.hxx`) used when translating
 * Android soft/hardware key events for `LokEngineGateway.postKeyEvent`.
 */
object LokVclKeyCodes {
    const val KEY_F2 = 769
    const val KEY_F5 = 772
    const val KEY_F11 = 778
    const val KEY_DOWN = 1024
    const val KEY_UP = 1025
    const val KEY_LEFT = 1026
    const val KEY_RIGHT = 1027
    const val KEY_HOME = 1028
    const val KEY_END = 1029
    const val KEY_PAGEUP = 1030
    const val KEY_PAGEDOWN = 1031
    const val KEY_RETURN = 1280
    const val KEY_ESCAPE = 1281
    const val KEY_TAB = 1282
    const val KEY_BACKSPACE = 1283
    const val KEY_SPACE = 1284
    const val KEY_INSERT = 1285
    const val KEY_DELETE = 1286

    const val MOD_SHIFT = 0x1000
    const val MOD_CTRL = 0x2000
    const val MOD_ALT = 0x4000
}

/**
 * Whether Alt is AltGr for this key (right Alt on European layouts): the layout gives the key a
 * character with Alt ([unicodeChar], e.g. @ or €) other than the one it has without
 * ([unicodeCharWithoutAlt]), so Alt picks a character instead of acting as a shortcut modifier.
 * Android gives 0 for Alt plus a key the layout maps nothing to.
 */
internal fun altSelectsCharacter(
    isAltPressed: Boolean,
    isCtrlPressed: Boolean,
    unicodeChar: Int,
    unicodeCharWithoutAlt: Int,
): Boolean = isAltPressed && !isCtrlPressed && unicodeChar != 0 && unicodeChar != unicodeCharWithoutAlt

/**
 * Custom [BaseInputConnection] bridging Android Hangul/CJK composing soft keyboards
 * (2-beolsik, Cheonjiin, Samsung Keyboard, Gboard) directly to LibreOfficeKit's
 * `postWindowExtTextInputEvent` (`LOK_EXT_TEXTINPUT` / `LOK_EXT_TEXTINPUT_END`)
 * so Hangul syllables never split or lose final consonants (받침) on space/enter.
 */
class LokInputConnection(
    targetView: View,
    private val controller: LokInputController,
) : BaseInputConnection(targetView, false) {

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        return controller.onSetComposingText(text ?: "")
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        return controller.onCommitText(text ?: "")
    }

    override fun finishComposingText(): Boolean {
        return controller.onFinishComposingText()
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        return controller.onDeleteSurroundingText(beforeLength, afterLength)
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        return controller.onDeleteSurroundingText(beforeLength, afterLength)
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        return controller.onKeyEvent(event)
    }

    override fun performEditorAction(editorAction: Int): Boolean {
        return controller.onPerformEditorAction(editorAction)
    }

    override fun closeConnection() {
        controller.onFinishComposingText()
        super.closeConnection()
    }
}

/**
 * Deterministic FIFO IME & hardware-keyboard event controller backed by a single-consumer
 * unbounded [Channel]. Separated from Android [BaseInputConnection] for pure JVM testability
 * and strict ordering across rapid Hangul jamo bursts and IME batch edits.
 */
class LokInputController(
    private val sessionIdProvider: () -> SessionId,
    private val viewIdProvider: () -> ViewId,
    private val isReadOnlyProvider: () -> Boolean,
    private val lokEngineGateway: LokEngineGateway,
    scope: CoroutineScope,
    private val onHardwareShortcut: (UnoCommand) -> Unit = {},
    private val onDocumentEdited: () -> Unit = {},
    /** Combines a dead key's spacing accent with the next character; 0 when they do not combine. */
    private val deadCharCombiner: (accent: Int, c: Int) -> Int = KeyCharacterMap::getDeadChar,
) {
    private sealed interface InputOperation {
        data class ExtText(
            val sessionId: SessionId,
            val viewId: ViewId,
            val phase: LokEngineGateway.ImeCompositionPhase,
            val text: String,
        ) : InputOperation

        data class Key(
            val sessionId: SessionId,
            val viewId: ViewId,
            val action: LokEngineGateway.KeyAction,
            val charCode: Int,
            val keyCode: Int,
        ) : InputOperation

        data class Uno(
            val sessionId: SessionId,
            val viewId: ViewId,
            val command: UnoCommand,
        ) : InputOperation

        /** Completes once every operation queued before it has reached the gateway. */
        class Barrier(val reached: CompletableDeferred<Unit>) : InputOperation
    }

    private val queue = Channel<InputOperation>(Channel.UNLIMITED)

    /** Operations queued but not yet handed to the gateway. */
    private val pendingOperations = AtomicInteger(0)

    private val consumerJob: Job = scope.launch {
        for (op in queue) {
            try {
                dispatch(op)
            } finally {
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
            is InputOperation.Key -> lokEngineGateway.postKeyEvent(
                sessionId = op.sessionId,
                viewId = op.viewId,
                type = op.action,
                charCode = op.charCode,
                keyCode = op.keyCode,
            )
            is InputOperation.Uno -> lokEngineGateway.postUnoCommand(
                sessionId = op.sessionId,
                viewId = op.viewId,
                command = op.command,
            )
            is InputOperation.Barrier -> op.reached.complete(Unit)
        }
    }

    private var composingText: String = ""
    private var isComposing: Boolean = false

    /** Spacing accent of a hardware dead key (^ ´ ` ¨ ~) waiting for the character it modifies; 0 if none. */
    private var pendingDeadAccent: Int = 0

    val activeComposingText: String
        get() = if (isComposing) composingText else ""

    /** `true` when no composition is open and every queued input already reached the gateway. */
    val isIdle: Boolean
        get() = !isComposing && pendingOperations.get() == 0

    /** `true` while the IME holds an uncommitted (preedit) composition. */
    val isComposingNow: Boolean
        get() = isComposing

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
        pendingDeadAccent = 0
    }

    fun onSetComposingText(text: CharSequence): Boolean {
        // Soft-keyboard input ends a hardware dead key that was waiting for its letter.
        pendingDeadAccent = 0
        if (isReadOnlyProvider()) return false
        val next = text.toString()
        if (next.isEmpty()) {
            if (isComposing) {
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMPOSING, "")
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMMITTED, "")
                isComposing = false
                composingText = ""
            }
            return true
        }
        isComposing = true
        composingText = next
        enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMPOSING, next)
        return true
    }

    fun onCommitText(text: CharSequence): Boolean {
        // Soft-keyboard input ends a hardware dead key that was waiting for its letter.
        pendingDeadAccent = 0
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
                isComposing = false
                composingText = ""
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
                isComposing = false
                composingText = ""
            } else if (index == 0 && isComposing && composingText.isNotEmpty()) {
                // Commit pending Hangul syllable before inserting a newline (e.g., commitText("\n")).
                enqueueExtText(LokEngineGateway.ImeCompositionPhase.COMMITTED, composingText)
                isComposing = false
                composingText = ""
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
        isComposing = false
        composingText = ""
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
        repeat(safeBefore) {
            enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_BACKSPACE)
        }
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
        )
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
    ): Boolean {
        if (isSystemNavigationKey(androidKeyCode)) return false
        val typesCharacter = unicodeChar != 0 &&
            !isCtrlPressed &&
            (!isAltPressed || altSelectsCharacter) &&
            (isDeadKey(unicodeChar) || !Character.isISOControl(unicodeChar))
        if (action == KeyEvent.ACTION_UP) {
            return typesCharacter || isHandledKeyCode(androidKeyCode, isCtrlPressed, isAltPressed)
        }
        if (action != KeyEvent.ACTION_DOWN) return false

        // A pending dead key only combines with the character typed next: any other key (Enter,
        // arrows, a shortcut) drops it, Backspace doing nothing else. Modifiers leave it waiting, as
        // Shift is held for the character that follows.
        if (pendingDeadAccent != 0 && !typesCharacter && !isModifierKey(androidKeyCode)) {
            pendingDeadAccent = 0
            if (androidKeyCode == KeyEvent.KEYCODE_DEL) return true
        }

        // 1. Hardware Ctrl+Alt shortcuts (e.g. Ctrl+Alt+M insert comment)
        if (isCtrlPressed && isAltPressed) {
            if (androidKeyCode == KeyEvent.KEYCODE_M) {
                if (isReadOnlyProvider()) return false
                onFinishComposingText()
                enqueueUno(UnoCommand.INSERT_ANNOTATION)
                onHardwareShortcut(UnoCommand.INSERT_ANNOTATION)
                onDocumentEdited()
                return true
            }
        }

        // 2. Hardware Ctrl+Key shortcuts (ARCHITECTURE.md Section 7.3)
        if (isCtrlPressed && !isAltPressed) {
            val shortcut = mapCtrlShortcut(androidKeyCode, isShiftPressed)
            if (shortcut != null) {
                val isReadOnlyAllowed = isReadOnlyAllowedShortcut(shortcut)
                if (!isReadOnlyAllowed && isReadOnlyProvider()) return false
                onFinishComposingText()
                if (!isShellOrchestratedOnly(shortcut)) {
                    enqueueUno(shortcut)
                }
                onHardwareShortcut(shortcut)
                if (!isNonMutatingShortcut(shortcut)) {
                    onDocumentEdited()
                }
                return true
            }
        }

        val vclMod = computeVclModifiers(isShiftPressed, isCtrlPressed, isAltPressed)

        // 3. Special editing, desktop function & navigation keys
        when (androidKeyCode) {
            KeyEvent.KEYCODE_F5 -> {
                if (!isCtrlPressed && !isAltPressed && !isShiftPressed) {
                    onFinishComposingText()
                    onHardwareShortcut(UnoCommand.IMPRESS_PRESENTATION)
                    return true
                }
            }
            KeyEvent.KEYCODE_F11 -> {
                if (!isCtrlPressed && !isAltPressed && !isShiftPressed) {
                    onFinishComposingText()
                    onHardwareShortcut(UnoCommand.DESIGNER_DIALOG)
                    return true
                }
            }
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (isReadOnlyProvider()) return false
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 13, keyCode = LokVclKeyCodes.KEY_RETURN or vclMod)
                onDocumentEdited()
                return true
            }
            KeyEvent.KEYCODE_DEL -> {
                if (isReadOnlyProvider()) return false
                if (isComposing && composingText.isNotEmpty()) {
                    val shortened = composingText.dropLast(1)
                    onSetComposingText(shortened)
                } else {
                    enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_BACKSPACE or vclMod)
                    onDocumentEdited()
                }
                return true
            }
            KeyEvent.KEYCODE_FORWARD_DEL -> {
                if (isReadOnlyProvider()) return false
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_DELETE or vclMod)
                onDocumentEdited()
                return true
            }
            KeyEvent.KEYCODE_TAB -> {
                if (isReadOnlyProvider()) return false
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 9, keyCode = LokVclKeyCodes.KEY_TAB or vclMod)
                onDocumentEdited()
                return true
            }
            KeyEvent.KEYCODE_ESCAPE -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_ESCAPE or vclMod)
                return true
            }
            KeyEvent.KEYCODE_F2 -> {
                if (isReadOnlyProvider()) return false
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_F2 or vclMod)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_LEFT or vclMod)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_RIGHT or vclMod)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_UP or vclMod)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_DOWN or vclMod)
                return true
            }
            KeyEvent.KEYCODE_MOVE_HOME -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_HOME or vclMod)
                return true
            }
            KeyEvent.KEYCODE_MOVE_END -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_END or vclMod)
                return true
            }
            KeyEvent.KEYCODE_PAGE_UP -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_PAGEUP or vclMod)
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                onFinishComposingText()
                enqueueKeyPressAndRelease(charCode = 0, keyCode = LokVclKeyCodes.KEY_PAGEDOWN or vclMod)
                return true
            }
        }

        // 4. Printable physical keyboard character, AltGr characters and dead keys included
        if (typesCharacter) {
            if (isReadOnlyProvider()) {
                pendingDeadAccent = 0
                return false
            }
            onFinishComposingText()
            val pending = pendingDeadAccent
            if (isDeadKey(unicodeChar)) {
                val accent = unicodeChar and KeyCharacterMap.COMBINING_ACCENT_MASK
                if (pending == 0) {
                    pendingDeadAccent = accent
                    return true
                }
                // Second dead key: the same one twice types its accent; another types the first
                // accent and waits on its own.
                pendingDeadAccent = 0
                typeCodePoint(standaloneAccent(pending))
                if (pending != accent) pendingDeadAccent = accent
                return true
            }
            if (pending != 0) {
                pendingDeadAccent = 0
                // ^ then space types ^ (handled here: getDeadChar only does so on newer Android), ^ then
                // e gives ê, and a pair that does not combine types both, so ^ then 3 gives ^3.
                val combined = if (unicodeChar == ' '.code) 0 else deadCharCombiner(pending, unicodeChar)
                when {
                    unicodeChar == ' '.code -> typeCodePoint(standaloneAccent(pending))
                    combined != 0 -> typeCodePoint(combined)
                    else -> {
                        typeCodePoint(standaloneAccent(pending))
                        typeCodePoint(unicodeChar)
                    }
                }
                return true
            }
            typeCodePoint(unicodeChar)
            return true
        }

        return false
    }

    /** Types one character: ASCII as a key press like the desktop, anything else as committed text. */
    private fun typeCodePoint(codePoint: Int) {
        when {
            codePoint in 32..126 -> {
                val vclKey = if (codePoint == 32) LokVclKeyCodes.KEY_SPACE else 0
                enqueueKeyPressAndRelease(charCode = codePoint, keyCode = vclKey)
                onDocumentEdited()
            }
            Character.isValidCodePoint(codePoint) -> commitText(String(Character.toChars(codePoint)))
            else -> Unit
        }
    }

    private fun isDeadKey(unicodeChar: Int): Boolean = unicodeChar and KeyCharacterMap.COMBINING_ACCENT != 0

    /**
     * What a dead key types on its own. Android reports the ^ ` ~ dead keys as the modifier letters
     * ˆ ˋ ˜ (U+02C6, U+02CB, U+02DC); desktops type ASCII ^ ` ~ there, which formulas (=2^3), paths
     * and markup rely on. The other accents (´ ¨ ˇ ...) are already the characters desktops type.
     */
    private fun standaloneAccent(accent: Int): Int = when (accent) {
        MODIFIER_LETTER_CIRCUMFLEX -> '^'.code
        MODIFIER_LETTER_GRAVE -> '`'.code
        SMALL_TILDE -> '~'.code
        else -> accent
    }

    private fun isModifierKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_SHIFT_LEFT,
        KeyEvent.KEYCODE_SHIFT_RIGHT,
        KeyEvent.KEYCODE_CTRL_LEFT,
        KeyEvent.KEYCODE_CTRL_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT,
        KeyEvent.KEYCODE_ALT_RIGHT,
        KeyEvent.KEYCODE_META_LEFT,
        KeyEvent.KEYCODE_META_RIGHT,
        KeyEvent.KEYCODE_SYM,
        KeyEvent.KEYCODE_FUNCTION,
        KeyEvent.KEYCODE_CAPS_LOCK,
        KeyEvent.KEYCODE_NUM_LOCK,
        KeyEvent.KEYCODE_SCROLL_LOCK -> true
        else -> false
    }

    fun close() {
        onFinishComposingText()
        queue.close()
    }

    private fun send(op: InputOperation): Boolean {
        pendingOperations.incrementAndGet()
        val sent = queue.trySend(op).isSuccess
        if (!sent) pendingOperations.decrementAndGet()
        return sent
    }

    private fun enqueueExtText(phase: LokEngineGateway.ImeCompositionPhase, text: String) {
        send(
            InputOperation.ExtText(
                sessionId = sessionIdProvider(),
                viewId = viewIdProvider(),
                phase = phase,
                text = text,
            ),
        )
    }

    private fun enqueueKeyPressAndRelease(charCode: Int, keyCode: Int) {
        val sid = sessionIdProvider()
        val vid = viewIdProvider()
        send(InputOperation.Key(sid, vid, LokEngineGateway.KeyAction.PRESS, charCode, keyCode))
        send(InputOperation.Key(sid, vid, LokEngineGateway.KeyAction.RELEASE, charCode, keyCode))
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

    private fun mapCtrlShortcut(androidKeyCode: Int, isShiftPressed: Boolean): UnoCommand? = when (androidKeyCode) {
        KeyEvent.KEYCODE_B -> UnoCommand.BOLD
        KeyEvent.KEYCODE_I -> UnoCommand.ITALIC
        KeyEvent.KEYCODE_U -> UnoCommand.UNDERLINE
        KeyEvent.KEYCODE_Z -> if (isShiftPressed) UnoCommand.REDO else UnoCommand.UNDO
        KeyEvent.KEYCODE_Y -> UnoCommand.REDO
        KeyEvent.KEYCODE_C -> UnoCommand.COPY
        KeyEvent.KEYCODE_X -> UnoCommand.CUT
        KeyEvent.KEYCODE_V -> if (isShiftPressed) UnoCommand.PASTE_UNFORMATTED else UnoCommand.PASTE
        KeyEvent.KEYCODE_A -> UnoCommand.SELECT_ALL
        KeyEvent.KEYCODE_S -> if (isShiftPressed) UnoCommand.SAVE_AS else UnoCommand.SAVE
        KeyEvent.KEYCODE_F -> UnoCommand.SEARCH_DIALOG
        KeyEvent.KEYCODE_H -> UnoCommand.EXECUTE_SEARCH
        KeyEvent.KEYCODE_P -> UnoCommand.PRINT_DEFAULT
        KeyEvent.KEYCODE_K -> UnoCommand.HYPERLINK_DIALOG
        KeyEvent.KEYCODE_L -> UnoCommand.LEFT_PARA
        KeyEvent.KEYCODE_E -> UnoCommand.CENTER_PARA
        KeyEvent.KEYCODE_R -> UnoCommand.RIGHT_PARA
        KeyEvent.KEYCODE_J -> UnoCommand.JUSTIFY_PARA
        KeyEvent.KEYCODE_EQUALS,
        KeyEvent.KEYCODE_PLUS,
        KeyEvent.KEYCODE_NUMPAD_ADD -> UnoCommand.ZOOM_IN
        KeyEvent.KEYCODE_MINUS,
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> UnoCommand.ZOOM_OUT
        KeyEvent.KEYCODE_0,
        KeyEvent.KEYCODE_NUMPAD_0 -> UnoCommand.ZOOM_RESET
        else -> null
    }

    private fun isReadOnlyAllowedShortcut(command: UnoCommand): Boolean = when (command) {
        UnoCommand.COPY,
        UnoCommand.SELECT_ALL,
        UnoCommand.SEARCH_DIALOG,
        UnoCommand.EXECUTE_SEARCH,
        UnoCommand.PRINT_DEFAULT,
        UnoCommand.ZOOM_IN,
        UnoCommand.ZOOM_OUT,
        UnoCommand.ZOOM_RESET,
        UnoCommand.IMPRESS_PRESENTATION,
        UnoCommand.DESIGNER_DIALOG -> true
        else -> false
    }

    private fun isNonMutatingShortcut(command: UnoCommand): Boolean =
        isReadOnlyAllowedShortcut(command) ||
            command == UnoCommand.SAVE ||
            command == UnoCommand.SAVE_AS ||
            command == UnoCommand.HYPERLINK_DIALOG

    private fun isShellOrchestratedOnly(command: UnoCommand): Boolean = when (command) {
        UnoCommand.SEARCH_DIALOG,
        UnoCommand.EXECUTE_SEARCH,
        UnoCommand.PRINT_DEFAULT,
        UnoCommand.SAVE_AS,
        UnoCommand.ZOOM_IN,
        UnoCommand.ZOOM_OUT,
        UnoCommand.ZOOM_RESET,
        UnoCommand.IMPRESS_PRESENTATION,
        UnoCommand.DESIGNER_DIALOG -> true
        else -> false
    }

    private fun computeVclModifiers(shift: Boolean, ctrl: Boolean, alt: Boolean): Int {
        var mod = 0
        if (shift) mod = mod or LokVclKeyCodes.MOD_SHIFT
        if (ctrl) mod = mod or LokVclKeyCodes.MOD_CTRL
        if (alt) mod = mod or LokVclKeyCodes.MOD_ALT
        return mod
    }

    private fun isSystemNavigationKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_APP_SWITCH,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_POWER -> true
        else -> false
    }

    /** Whether a non-character key's ACTION_DOWN is handled here, so its ACTION_UP is consumed too. */
    private fun isHandledKeyCode(
        keyCode: Int,
        isCtrlPressed: Boolean,
        isAltPressed: Boolean,
    ): Boolean {
        if (isCtrlPressed && isAltPressed && keyCode == KeyEvent.KEYCODE_M) return true
        if (isCtrlPressed && !isAltPressed && mapCtrlShortcut(keyCode, false) != null) return true
        return when (keyCode) {
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_F2,
            KeyEvent.KEYCODE_F5,
            KeyEvent.KEYCODE_F11,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MOVE_HOME,
            KeyEvent.KEYCODE_MOVE_END,
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN -> true
            else -> false
        }
    }

    private companion object {
        /** Spacing accents Android reports for the ^ ` ~ dead keys (`KeyCharacterMap` ACCENT_*). */
        const val MODIFIER_LETTER_CIRCUMFLEX = 0x02C6
        const val MODIFIER_LETTER_GRAVE = 0x02CB
        const val SMALL_TILDE = 0x02DC
    }
}
