package com.libreproject.core.lok

import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentFamily

/** What the embedded preview runtime knows about a document: its parsed text, per part. */
internal data class EmbeddedPreviewModel(
    val family: DocumentFamily,
    val title: String,
    val widthTwips: Long,
    val heightTwips: Long,
    val parts: List<Part>,
) {
    data class Part(val name: String, val lines: List<String>)
}

/** One drawing instruction in document twips. Colours are ARGB. */
internal sealed interface PreviewOp {
    val left: Long
    val top: Long
    val right: Long
    val bottom: Long

    data class Fill(
        override val left: Long,
        override val top: Long,
        override val right: Long,
        override val bottom: Long,
        val color: Int,
    ) : PreviewOp

    /** [text] drawn with its baseline at [baseline], clipped to the op's box. */
    data class Text(
        val text: String,
        val x: Long,
        val baseline: Long,
        val sizeTwips: Int,
        val color: Int,
        val bold: Boolean,
        override val left: Long,
        override val top: Long,
        override val right: Long,
        override val bottom: Long,
    ) : PreviewOp
}

/** Width of [text] at font size [sizeTwips], in twips. The Android renderer measures with its Paint. */
internal fun interface TextWidthMeasurer {
    fun widthTwips(text: String, sizeTwips: Int): Float
}

/** A laid-out part; [opsIntersecting] returns, in paint order, the ops a tile has to draw. */
internal class PreviewPartLayout(val ops: List<PreviewOp>) {
    fun opsIntersecting(left: Long, top: Long, right: Long, bottom: Long): List<PreviewOp> =
        ops.filter { it.right > left && it.left < right && it.bottom > top && it.top < bottom }
}

/**
 * Lays out the embedded (read-only) preview of a document in document twips.
 *
 * Text is drawn later with real system fonts, so Hangul/CJK and every other script render as
 * glyphs. Calc sheets have no header band inside the tiles: the grid starts at the document origin
 * with Calc's default cell size, exactly where the Compose header overlay expects the cells.
 */
internal object EmbeddedPreviewLayout {
    const val DESK_COLOR = 0xFFECEFF1.toInt()
    const val PAPER_COLOR = 0xFFFFFFFF.toInt()
    const val PAPER_BORDER_COLOR = 0xFFC6CCD2.toInt()
    const val TEXT_COLOR = 0xFF1C2228.toInt()
    const val MUTED_TEXT_COLOR = 0xFF66707C.toInt()
    const val GRID_COLOR = 0xFFD6DDE4.toInt()

    const val PAGE_MARGIN_TWIPS = 1134L
    const val BODY_FONT_TWIPS = 220 // 11 pt
    const val TITLE_FONT_TWIPS = 360 // 18 pt
    const val SLIDE_TITLE_FONT_TWIPS = 640 // 32 pt
    const val SLIDE_BODY_FONT_TWIPS = 400 // 20 pt
    const val CALC_FONT_TWIPS = 200 // 10 pt
    private const val LINE_SPACING = 1.35f
    private const val CELL_PADDING_TWIPS = 60L
    private const val BORDER_TWIPS = 15L
    private const val GRID_LINE_TWIPS = 12L

    /** Rows/columns of the Calc preview grid beyond the data that still get grid lines. */
    private const val CALC_SPARE_CELLS = 30

    fun layoutPart(model: EmbeddedPreviewModel, partIndex: Int, measurer: TextWidthMeasurer): PreviewPartLayout {
        val part = model.parts.getOrNull(partIndex.coerceIn(0, (model.parts.size - 1).coerceAtLeast(0)))
        val ops = ArrayList<PreviewOp>()
        val width = model.widthTwips.coerceAtLeast(1440L)
        val height = model.heightTwips.coerceAtLeast(1440L)
        ops += PreviewOp.Fill(0, 0, width, height, PAPER_BORDER_COLOR)
        ops += PreviewOp.Fill(BORDER_TWIPS, BORDER_TWIPS, width - BORDER_TWIPS, height - BORDER_TWIPS, PAPER_COLOR)
        when (model.family) {
            DocumentFamily.CALC -> layoutSheet(part, width, height, measurer, ops)
            DocumentFamily.IMPRESS, DocumentFamily.DRAW -> layoutSlide(part, width, height, measurer, ops)
            else -> layoutPage(model.title, part, width, height, measurer, ops)
        }
        return PreviewPartLayout(ops)
    }

    private fun layoutPage(
        title: String,
        part: EmbeddedPreviewModel.Part?,
        width: Long,
        height: Long,
        measurer: TextWidthMeasurer,
        ops: MutableList<PreviewOp>,
    ) {
        val contentRight = width - PAGE_MARGIN_TWIPS
        val contentBottom = height - PAGE_MARGIN_TWIPS
        var y = PAGE_MARGIN_TWIPS
        val lines = part?.lines.orEmpty()
        val heading = lines.firstOrNull()?.takeIf { it.isNotBlank() } ?: title
        y = addParagraph(heading, PAGE_MARGIN_TWIPS, y, contentRight, contentBottom, TITLE_FONT_TWIPS, TEXT_COLOR, true, measurer, ops)
        y += BODY_FONT_TWIPS / 2
        for (line in lines.drop(if (lines.firstOrNull()?.isNotBlank() == true) 1 else 0)) {
            if (y >= contentBottom) break
            y = addParagraph(line, PAGE_MARGIN_TWIPS, y, contentRight, contentBottom, BODY_FONT_TWIPS, TEXT_COLOR, false, measurer, ops)
        }
    }

    private fun layoutSlide(
        part: EmbeddedPreviewModel.Part?,
        width: Long,
        height: Long,
        measurer: TextWidthMeasurer,
        ops: MutableList<PreviewOp>,
    ) {
        val margin = (width / 16).coerceAtLeast(400L)
        val right = width - margin
        val bottom = height - margin
        var y = margin
        val title = part?.name.orEmpty()
        if (title.isNotBlank()) {
            y = addParagraph(title, margin, y, right, bottom, SLIDE_TITLE_FONT_TWIPS, TEXT_COLOR, true, measurer, ops)
            y += SLIDE_BODY_FONT_TWIPS / 2
        }
        for (line in part?.lines.orEmpty()) {
            if (y >= bottom) break
            if (line.isBlank() || line == title) continue
            y = addParagraph("• $line", margin, y, right, bottom, SLIDE_BODY_FONT_TWIPS, TEXT_COLOR, false, measurer, ops)
        }
    }

    private fun layoutSheet(
        part: EmbeddedPreviewModel.Part?,
        width: Long,
        height: Long,
        measurer: TextWidthMeasurer,
        ops: MutableList<PreviewOp>,
    ) {
        val colWidth = CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS
        val rowHeight = CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS
        val rows = part?.lines.orEmpty().map { it.split('\t') }
        val usedCols = rows.maxOfOrNull { it.size } ?: 0
        val gridCols = minOf((width / colWidth).toInt() + 1, usedCols + CALC_SPARE_CELLS)
        val gridRows = minOf((height / rowHeight).toInt() + 1, rows.size + CALC_SPARE_CELLS)
        val gridRight = minOf(width, gridCols * colWidth)
        val gridBottom = minOf(height, gridRows * rowHeight)
        for (c in 1..gridCols) {
            val x = c * colWidth
            if (x > width) break
            ops += PreviewOp.Fill(x - GRID_LINE_TWIPS / 2, 0, x + GRID_LINE_TWIPS / 2, gridBottom, GRID_COLOR)
        }
        for (r in 1..gridRows) {
            val y = r * rowHeight
            if (y > height) break
            ops += PreviewOp.Fill(0, y - GRID_LINE_TWIPS / 2, gridRight, y + GRID_LINE_TWIPS / 2, GRID_COLOR)
        }
        rows.forEachIndexed { r, cells ->
            val top = r * rowHeight
            if (top >= height) return@forEachIndexed
            cells.forEachIndexed { c, raw ->
                val cell = raw.trim()
                val left = c * colWidth
                if (cell.isEmpty() || left >= width) return@forEachIndexed
                val right = left + colWidth
                val isNumber = cell.toDoubleOrNull() != null
                val textWidth = measurer.widthTwips(cell, CALC_FONT_TWIPS).toLong()
                // Numbers right-aligned like Calc; text left-aligned. Both clipped to their cell.
                val x = if (isNumber) right - CELL_PADDING_TWIPS - textWidth else left + CELL_PADDING_TWIPS
                ops += PreviewOp.Text(
                    text = cell,
                    x = x,
                    baseline = top + rowHeight - (rowHeight - CALC_FONT_TWIPS) / 2 - CALC_FONT_TWIPS / 5,
                    sizeTwips = CALC_FONT_TWIPS,
                    color = TEXT_COLOR,
                    bold = false,
                    left = left,
                    top = top,
                    right = right,
                    bottom = top + rowHeight,
                )
            }
        }
    }

    /** Adds [text] wrapped to [right], starting at [top]; returns the y below the paragraph. */
    private fun addParagraph(
        text: String,
        left: Long,
        top: Long,
        right: Long,
        bottom: Long,
        sizeTwips: Int,
        color: Int,
        bold: Boolean,
        measurer: TextWidthMeasurer,
        ops: MutableList<PreviewOp>,
    ): Long {
        val lineHeight = (sizeTwips * LINE_SPACING).toLong()
        var y = top
        val wrapped = wrapText(text, (right - left).toFloat(), sizeTwips, measurer)
        for (line in wrapped) {
            if (y + lineHeight > bottom) break
            if (line.isNotEmpty()) {
                ops += PreviewOp.Text(
                    text = line,
                    x = left,
                    baseline = y + sizeTwips,
                    sizeTwips = sizeTwips,
                    color = color,
                    bold = bold,
                    left = left,
                    top = y,
                    right = right,
                    bottom = y + lineHeight,
                )
            }
            y += lineHeight
        }
        return y
    }

    /**
     * Greedy word wrap. Words longer than a line (and scripts written without spaces, such as CJK)
     * break between characters, never inside a surrogate pair.
     */
    fun wrapText(text: String, maxWidth: Float, sizeTwips: Int, measurer: TextWidthMeasurer): List<String> {
        if (text.isEmpty()) return listOf("")
        val lines = ArrayList<String>()
        var current = StringBuilder()
        fun fits(candidate: CharSequence) = measurer.widthTwips(candidate.toString(), sizeTwips) <= maxWidth
        val words = text.split(' ')
        for ((index, word) in words.withIndex()) {
            val separator = if (index == 0 || current.isEmpty()) "" else " "
            val candidate = StringBuilder(current).append(separator).append(word)
            if (fits(candidate)) {
                current = candidate
                continue
            }
            if (current.isNotEmpty()) {
                lines += current.toString()
                current = StringBuilder()
            }
            // Break the word itself by characters (code points) when it alone is too wide.
            var offset = 0
            while (offset < word.length) {
                val next = word.offsetByCodePoints(offset, 1)
                val piece = StringBuilder(current).append(word, offset, next)
                if (current.isNotEmpty() && !fits(piece)) {
                    lines += current.toString()
                    current = StringBuilder()
                    continue
                }
                current = piece
                offset = next
            }
        }
        lines += current.toString()
        return lines
    }
}
