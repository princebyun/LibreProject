package com.libreproject.core.canvas

import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection

/**
 * Snapshot reported to `InputMethodManager.updateSelection` so Hangul / CJK IMEs (Samsung Keyboard,
 * Gboard) never drop an in-progress composing syllable while knowing the current preedit range.
 */
internal data class ImeSelectionSnapshot(
    val selectionStart: Int,
    val selectionEnd: Int,
    val candidatesStart: Int,
    val candidatesEnd: Int,
)

/**
 * Computes IME selection/candidates indices for [composingText] / [isComposing].
 * While composing a Hangul/CJK syllable of length `L`, reports `(L, L, 0, L)` so keyboards never
 * prematurely abort the syllable; when idle, reports `(0, 0, -1, -1)` so Backspace always sends
 * `KEYCODE_DEL` rather than empty `commitText`.
 */
internal fun computeImeSelectionSnapshot(
    composingText: String,
    isComposing: Boolean,
): ImeSelectionSnapshot {
    if (isComposing && composingText.isNotEmpty()) {
        val len = composingText.length
        return ImeSelectionSnapshot(
            selectionStart = len,
            selectionEnd = len,
            candidatesStart = 0,
            candidatesEnd = len,
        )
    }
    return ImeSelectionSnapshot(
        selectionStart = 0,
        selectionEnd = 0,
        candidatesStart = -1,
        candidatesEnd = -1,
    )
}

/**
 * Geometry for [android.view.inputmethod.CursorAnchorInfo] insertion marker reporting in view coordinates.
 */
internal data class CursorAnchorGeometry(
    val horizontalPx: Float,
    val topPx: Float,
    val bottomPx: Float,
    val isVisible: Boolean,
)

/**
 * Maps a caret or active-cell [ScreenRectPx] in view coordinates to insertion marker bounds,
 * enforcing [minHeightPx] and marking visibility against `[0..viewWidthPx, 0..viewHeightPx]`.
 */
internal fun computeCursorAnchorGeometry(
    screenRect: ScreenRectPx,
    viewWidthPx: Int,
    viewHeightPx: Int,
    minHeightPx: Float,
): CursorAnchorGeometry {
    val top = screenRect.top
    val bottom = maxOf(screenRect.bottom, top + minHeightPx)
    val x = screenRect.left
    val visible = viewWidthPx > 0 && viewHeightPx > 0 &&
        x >= 0f && x <= viewWidthPx.toFloat() &&
        bottom >= 0f && top <= viewHeightPx.toFloat()
    return CursorAnchorGeometry(
        horizontalPx = x,
        topPx = top,
        bottomPx = bottom,
        isVisible = visible,
    )
}

/**
 * Custom [BaseInputConnection] bridging Android Hangul/CJK composing soft keyboards
 * (2-beolsik, Cheonjiin, Samsung Keyboard, Gboard) directly to LibreOfficeKit's
 * `postWindowExtTextInputEvent` (`LOK_EXT_TEXTINPUT` / `LOK_EXT_TEXTINPUT_END`)
 * so Hangul syllables never split or lose final consonants (받침) on space/enter.
 */
class LokInputConnection(
    targetView: View,
    private val controller: LokInputController,
    private val onRequestCursorUpdates: (Int) -> Boolean = { false },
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

    override fun performContextMenuAction(id: Int): Boolean {
        return controller.onContextMenuAction(id)
    }

    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean {
        return onRequestCursorUpdates(cursorUpdateMode)
    }

    override fun closeConnection() {
        onRequestCursorUpdates(0)
        controller.onFinishComposingText()
        super.closeConnection()
    }
}
