package com.libreproject.core.lok

/**
 * Single source of truth for upstream LibreOfficeKit callback identifiers
 * (`include/LibreOfficeKit/LibreOfficeKitEnums.h`, pinned to `libreoffice-26.2.7.3`),
 * mirrored verbatim in `core/lok-engine/src/main/cpp/lok_abi.h`.
 */
internal object LokCallbackType {
    const val INVALIDATE_TILES = 0
    const val INVALIDATE_VISIBLE_CURSOR = 1
    const val TEXT_SELECTION = 2
    const val TEXT_SELECTION_START = 3
    const val TEXT_SELECTION_END = 4
    const val CURSOR_VISIBLE = 5
    const val GRAPHIC_SELECTION = 6
    const val STATE_CHANGED = 8
    const val STATUS_INDICATOR_START = 9
    const val STATUS_INDICATOR_SET_VALUE = 10
    const val STATUS_INDICATOR_FINISH = 11
    const val SEARCH_NOT_FOUND = 12
    const val DOCUMENT_SIZE_CHANGED = 13
    const val SET_PART = 14
    const val SEARCH_RESULT_SELECTION = 15
    const val UNO_COMMAND_RESULT = 16
    const val CELL_CURSOR = 17
    const val CELL_FORMULA = 19
    const val DOCUMENT_PASSWORD = 20
    const val DOCUMENT_PASSWORD_TO_MODIFY = 21
    const val REDLINE_TABLE_SIZE_CHANGED = 30
    const val REDLINE_TABLE_ENTRY_MODIFIED = 31
    const val COMMENT = 32
    const val INVALIDATE_HEADER = 33
    const val CELL_ADDRESS = 34
    const val VALIDITY_LIST_BUTTON = 37
    const val CONTEXT_CHANGED = 39
    const val CELL_SELECTION_AREA = 42
    const val CELL_AUTO_FILL_AREA = 43
    const val JSDIALOG = 46
    const val INVALIDATE_SHEET_GEOMETRY = 50
    const val CONTENT_CONTROL = 55
}
