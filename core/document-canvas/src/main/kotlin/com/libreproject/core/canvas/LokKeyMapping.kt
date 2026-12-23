package com.libreproject.core.canvas

import android.view.KeyCharacterMap
import android.view.KeyEvent
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.UnoCommand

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
    const val MODIFIER_MASK = 0xF000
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

internal data class SpecialKeySpec(
    val charCode: Int,
    val vclKeyCode: Int,
    val requiresWritable: Boolean,
    val marksEdited: Boolean,
)

/** Pure lookup tables mapping Android hardware keys to LibreOffice VCL key codes and UNO shortcuts. */
internal object LokKeyMapping {

    fun mapCtrlShortcut(androidKeyCode: Int, isShiftPressed: Boolean): UnoCommand? = when (androidKeyCode) {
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
        KeyEvent.KEYCODE_SLASH -> UnoCommand.HELP_INDEX
        else -> null
    }

    fun mapSpecialKey(androidKeyCode: Int): SpecialKeySpec? = when (androidKeyCode) {
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER -> SpecialKeySpec(13, LokVclKeyCodes.KEY_RETURN, requiresWritable = true, marksEdited = true)
        KeyEvent.KEYCODE_FORWARD_DEL -> SpecialKeySpec(0, LokVclKeyCodes.KEY_DELETE, requiresWritable = true, marksEdited = true)
        KeyEvent.KEYCODE_TAB -> SpecialKeySpec(9, LokVclKeyCodes.KEY_TAB, requiresWritable = true, marksEdited = true)
        KeyEvent.KEYCODE_ESCAPE -> SpecialKeySpec(0, LokVclKeyCodes.KEY_ESCAPE, requiresWritable = false, marksEdited = false)
        KeyEvent.KEYCODE_F2 -> SpecialKeySpec(0, LokVclKeyCodes.KEY_F2, requiresWritable = true, marksEdited = false)
        KeyEvent.KEYCODE_DPAD_LEFT -> SpecialKeySpec(0, LokVclKeyCodes.KEY_LEFT, requiresWritable = false, marksEdited = false)
        KeyEvent.KEYCODE_DPAD_RIGHT -> SpecialKeySpec(0, LokVclKeyCodes.KEY_RIGHT, requiresWritable = false, marksEdited = false)
        KeyEvent.KEYCODE_DPAD_UP -> SpecialKeySpec(0, LokVclKeyCodes.KEY_UP, requiresWritable = false, marksEdited = false)
        KeyEvent.KEYCODE_DPAD_DOWN -> SpecialKeySpec(0, LokVclKeyCodes.KEY_DOWN, requiresWritable = false, marksEdited = false)
        KeyEvent.KEYCODE_MOVE_HOME -> SpecialKeySpec(0, LokVclKeyCodes.KEY_HOME, requiresWritable = false, marksEdited = false)
        KeyEvent.KEYCODE_MOVE_END -> SpecialKeySpec(0, LokVclKeyCodes.KEY_END, requiresWritable = false, marksEdited = false)
        KeyEvent.KEYCODE_PAGE_UP -> SpecialKeySpec(0, LokVclKeyCodes.KEY_PAGEUP, requiresWritable = false, marksEdited = false)
        KeyEvent.KEYCODE_PAGE_DOWN -> SpecialKeySpec(0, LokVclKeyCodes.KEY_PAGEDOWN, requiresWritable = false, marksEdited = false)
        else -> null
    }

    fun isReadOnlyAllowedShortcut(command: UnoCommand): Boolean = when (command) {
        UnoCommand.COPY,
        UnoCommand.SELECT_ALL,
        UnoCommand.SEARCH_DIALOG,
        UnoCommand.EXECUTE_SEARCH,
        UnoCommand.PRINT_DEFAULT,
        UnoCommand.SAVE_AS,
        UnoCommand.HELP_INDEX,
        UnoCommand.ZOOM_IN,
        UnoCommand.ZOOM_OUT,
        UnoCommand.ZOOM_RESET,
        UnoCommand.IMPRESS_PRESENTATION,
        UnoCommand.DESIGNER_DIALOG -> true
        else -> false
    }

    fun isNonMutatingShortcut(command: UnoCommand): Boolean =
        isReadOnlyAllowedShortcut(command) ||
            command == UnoCommand.SAVE ||
            command == UnoCommand.HYPERLINK_DIALOG

    fun isShellOrchestratedOnly(command: UnoCommand): Boolean = when (command) {
        // Ctrl+K opens the app's native hyperlink dialog: the engine has no layout for its own.
        UnoCommand.HYPERLINK_DIALOG,
        UnoCommand.SEARCH_DIALOG,
        UnoCommand.EXECUTE_SEARCH,
        UnoCommand.PRINT_DEFAULT,
        // The app writes the file: a save of the engine's own would run beside it.
        UnoCommand.SAVE,
        UnoCommand.SAVE_AS,
        UnoCommand.HELP_INDEX,
        UnoCommand.ZOOM_IN,
        UnoCommand.ZOOM_OUT,
        UnoCommand.ZOOM_RESET,
        UnoCommand.IMPRESS_PRESENTATION,
        UnoCommand.DESIGNER_DIALOG -> true
        else -> false
    }

    fun computeVclModifiers(shift: Boolean, ctrl: Boolean, alt: Boolean): Int {
        var mod = 0
        if (shift) mod = mod or LokVclKeyCodes.MOD_SHIFT
        if (ctrl) mod = mod or LokVclKeyCodes.MOD_CTRL
        if (alt) mod = mod or LokVclKeyCodes.MOD_ALT
        return mod
    }

    /**
     * Whether the engine's own shortcut table answers this key with a dialog or list that it has no
     * layout for, which it does not survive: the command search (Shift+Esc), the formula bar and the
     * field dialog of Writer (F2), the function wizard of Calc (Ctrl+F2) and its list of the values
     * already in the column (Alt+Down).
     */
    fun opensUnbundledUi(vclKeyCode: Int, vclModifiers: Int, family: DocumentFamily): Boolean = when (vclKeyCode) {
        LokVclKeyCodes.KEY_ESCAPE -> vclModifiers != 0
        LokVclKeyCodes.KEY_F2 -> vclModifiers != 0 || family == DocumentFamily.WRITER
        LokVclKeyCodes.KEY_DOWN -> vclModifiers == LokVclKeyCodes.MOD_ALT && family == DocumentFamily.CALC
        else -> false
    }

    fun isModifierKey(keyCode: Int): Boolean = when (keyCode) {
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

    fun isSystemNavigationKey(keyCode: Int): Boolean = when (keyCode) {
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
    fun isHandledKeyCode(
        keyCode: Int,
        isCtrlPressed: Boolean,
        isAltPressed: Boolean,
    ): Boolean {
        if (isCtrlPressed && isAltPressed && keyCode == KeyEvent.KEYCODE_M) return true
        if (isCtrlPressed && !isAltPressed && mapCtrlShortcut(keyCode, false) != null) return true
        if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_F5 || keyCode == KeyEvent.KEYCODE_F11) {
            return true
        }
        return mapSpecialKey(keyCode) != null
    }
}

/**
 * Stateful dead-key combiner for European hardware keyboard layouts (`^`, `` ` ``, `´`, `¨`, `~`).
 */
internal class DeadKeyStateMachine(
    private val combiner: (accent: Int, c: Int) -> Int = KeyCharacterMap::getDeadChar,
) {
    /** Spacing accent waiting for the character it modifies; 0 if none. */
    private var pendingAccent: Int = 0

    val hasPendingAccent: Boolean get() = pendingAccent != 0

    fun isDeadKey(unicodeChar: Int): Boolean = (unicodeChar and KeyCharacterMap.COMBINING_ACCENT) != 0

    fun clear() {
        pendingAccent = 0
    }

    /**
     * Feeds a printable key or dead key, emitting 0, 1, or 2 resulting Unicode code points to [emitCodePoint].
     */
    fun acceptCharacter(unicodeChar: Int, emitCodePoint: (Int) -> Unit) {
        val pending = pendingAccent
        if (isDeadKey(unicodeChar)) {
            val accent = unicodeChar and KeyCharacterMap.COMBINING_ACCENT_MASK
            if (pending == 0) {
                pendingAccent = accent
                return
            }
            // Second dead key: the same one twice types its accent; another types the first accent and waits on its own.
            pendingAccent = 0
            emitCodePoint(standaloneAccent(pending))
            if (pending != accent) pendingAccent = accent
            return
        }
        if (pending != 0) {
            pendingAccent = 0
            // ^ then space types ^ (getDeadChar only does so on newer Android), ^ then e gives ê,
            // and a pair that does not combine types both (^ then 3 -> ^3).
            val combined = if (unicodeChar == ' '.code) 0 else combiner(pending, unicodeChar)
            when {
                unicodeChar == ' '.code -> emitCodePoint(standaloneAccent(pending))
                combined != 0 -> emitCodePoint(combined)
                else -> {
                    emitCodePoint(standaloneAccent(pending))
                    emitCodePoint(unicodeChar)
                }
            }
            return
        }
        emitCodePoint(unicodeChar)
    }

    /**
     * What a dead key types on its own. Android reports ^ ` ~ dead keys as modifier letters
     * ˆ ˋ ˜ (U+02C6, U+02CB, U+02DC); desktops type ASCII ^ ` ~ there, which formulas (=2^3) rely on.
     */
    private fun standaloneAccent(accent: Int): Int = when (accent) {
        MODIFIER_LETTER_CIRCUMFLEX -> '^'.code
        MODIFIER_LETTER_GRAVE -> '`'.code
        SMALL_TILDE -> '~'.code
        else -> accent
    }

    private companion object {
        const val MODIFIER_LETTER_CIRCUMFLEX = 0x02C6
        const val MODIFIER_LETTER_GRAVE = 0x02CB
        const val SMALL_TILDE = 0x02DC
    }
}
