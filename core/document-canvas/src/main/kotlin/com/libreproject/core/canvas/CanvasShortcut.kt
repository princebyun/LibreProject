package com.libreproject.core.canvas

import android.view.KeyEvent
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentFamily.CALC
import com.libreproject.core.model.DocumentFamily.DRAW
import com.libreproject.core.model.DocumentFamily.IMPRESS
import com.libreproject.core.model.DocumentFamily.MATH
import com.libreproject.core.model.DocumentFamily.WRITER

private val EDITORS = setOf(WRITER, CALC, IMPRESS, DRAW)
private val EDITORS_AND_MATH = EDITORS + MATH

/** The alignment keys set that of a paragraph, which a cell does not have. */
private val PARAGRAPH_EDITORS = EDITORS - CALC

/**
 * The key combinations the shortcut help lists: what [LokInputController] handles, and what the
 * engine's own key bindings do with the keys it passes on. [families] are the documents it has an
 * effect in.
 */
enum class CanvasShortcut(
    /** Of a group such as the arrow keys, one that stands for all of them. */
    val keyCode: Int,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val families: Set<DocumentFamily> = EDITORS,
    val worksReadOnly: Boolean = false,
) {
    SAVE(KeyEvent.KEYCODE_S, ctrl = true),
    SAVE_AS(KeyEvent.KEYCODE_S, ctrl = true, shift = true, families = EDITORS_AND_MATH, worksReadOnly = true),
    PRINT(KeyEvent.KEYCODE_P, ctrl = true, families = EDITORS_AND_MATH, worksReadOnly = true),
    SHORTCUT_HELP(KeyEvent.KEYCODE_SLASH, ctrl = true, families = EDITORS_AND_MATH, worksReadOnly = true),

    UNDO(KeyEvent.KEYCODE_Z, ctrl = true),
    REDO(KeyEvent.KEYCODE_Y, ctrl = true),
    CUT(KeyEvent.KEYCODE_X, ctrl = true),
    COPY(KeyEvent.KEYCODE_C, ctrl = true, worksReadOnly = true),
    PASTE(KeyEvent.KEYCODE_V, ctrl = true),
    PASTE_UNFORMATTED(KeyEvent.KEYCODE_V, ctrl = true, shift = true),
    SELECT_ALL(KeyEvent.KEYCODE_A, ctrl = true, worksReadOnly = true),
    FIND(KeyEvent.KEYCODE_F, ctrl = true, worksReadOnly = true),
    REPLACE(KeyEvent.KEYCODE_H, ctrl = true),
    HYPERLINK(KeyEvent.KEYCODE_K, ctrl = true),
    COMMENT(KeyEvent.KEYCODE_M, ctrl = true, alt = true),

    BOLD(KeyEvent.KEYCODE_B, ctrl = true),
    ITALIC(KeyEvent.KEYCODE_I, ctrl = true),
    UNDERLINE(KeyEvent.KEYCODE_U, ctrl = true),
    ALIGN_LEFT(KeyEvent.KEYCODE_L, ctrl = true, families = PARAGRAPH_EDITORS),
    ALIGN_CENTER(KeyEvent.KEYCODE_E, ctrl = true, families = PARAGRAPH_EDITORS),
    ALIGN_RIGHT(KeyEvent.KEYCODE_R, ctrl = true, families = PARAGRAPH_EDITORS),
    ALIGN_JUSTIFY(KeyEvent.KEYCODE_J, ctrl = true, families = PARAGRAPH_EDITORS),

    ZOOM_IN(KeyEvent.KEYCODE_PLUS, ctrl = true, families = EDITORS_AND_MATH, worksReadOnly = true),
    ZOOM_OUT(KeyEvent.KEYCODE_MINUS, ctrl = true, families = EDITORS_AND_MATH, worksReadOnly = true),
    ZOOM_RESET(KeyEvent.KEYCODE_0, ctrl = true, families = EDITORS_AND_MATH, worksReadOnly = true),
    STYLES_PANEL(KeyEvent.KEYCODE_F11, families = setOf(WRITER, CALC), worksReadOnly = true),
    START_SLIDESHOW(KeyEvent.KEYCODE_F5, families = setOf(IMPRESS), worksReadOnly = true),

    // Bound by the engine, not by the app.
    MOVE_BY_WORD(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl = true, families = setOf(WRITER), worksReadOnly = true),
    MOVE_TO_DATA_EDGE(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl = true, families = setOf(CALC), worksReadOnly = true),
    EXTEND_SELECTION(KeyEvent.KEYCODE_DPAD_RIGHT, shift = true, families = setOf(WRITER, CALC), worksReadOnly = true),
    DOCUMENT_EDGE(KeyEvent.KEYCODE_MOVE_HOME, ctrl = true, families = setOf(WRITER, CALC), worksReadOnly = true),
    CHANGE_SHEET(KeyEvent.KEYCODE_PAGE_DOWN, ctrl = true, families = setOf(CALC), worksReadOnly = true),
    CHANGE_SLIDE(KeyEvent.KEYCODE_PAGE_DOWN, families = setOf(IMPRESS, DRAW), worksReadOnly = true),
    PAGE_BREAK(KeyEvent.KEYCODE_ENTER, ctrl = true, families = setOf(WRITER)),
    LINE_BREAK(KeyEvent.KEYCODE_ENTER, shift = true, families = setOf(WRITER, IMPRESS, DRAW)),
    CELL_LINE_BREAK(KeyEvent.KEYCODE_ENTER, ctrl = true, families = setOf(CALC)),
    EDIT_CELL(KeyEvent.KEYCODE_F2, families = setOf(CALC)),
    CLEAR_CELLS(KeyEvent.KEYCODE_FORWARD_DEL, families = setOf(CALC)),
}
