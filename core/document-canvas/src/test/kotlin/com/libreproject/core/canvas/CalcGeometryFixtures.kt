package com.libreproject.core.canvas

import com.libreproject.core.model.CalcSheetGeometry
import com.libreproject.core.model.CalcSizeSpan
import com.libreproject.core.model.CalcSpreadsheetState

/** A sheet of default sizes except for the given column widths and row heights in twips. */
internal fun sheetGeometry(columns: Map<Int, Long> = emptyMap(), rows: Map<Int, Long> = emptyMap()) = CalcSheetGeometry(
    columns = sizeSpans(columns, CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS, CalcSpreadsheetState.LAST_COLUMN_INDEX),
    rows = sizeSpans(rows, CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS, CalcSpreadsheetState.LAST_ROW_INDEX),
)

internal fun sizeSpans(custom: Map<Int, Long>, defaultTwips: Long, lastIndex: Int): List<CalcSizeSpan> = buildList {
    var next = 0
    for ((index, size) in custom.toSortedMap()) {
        if (index > next) add(CalcSizeSpan(index - 1, defaultTwips))
        add(CalcSizeSpan(index, size))
        next = index + 1
    }
    if (next <= lastIndex) add(CalcSizeSpan(lastIndex, defaultTwips))
}
