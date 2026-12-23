package com.libreproject.core.lok

import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.GraphicHandleRole
import com.libreproject.core.model.GraphicSelectionState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipPoint
import com.libreproject.core.model.TwipRect
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Pure parser and per-view state reducer for LibreOfficeKit cursor, text selection,
 * cell cursor, graphic selection, and search highlight callbacks (`LOK_CALLBACK_*`).
 */
internal object LokSelectionCallbackParser {

    const val CALLBACK_INVALIDATE_VISIBLE_CURSOR = LokCallbackType.INVALIDATE_VISIBLE_CURSOR
    const val CALLBACK_TEXT_SELECTION = LokCallbackType.TEXT_SELECTION
    const val CALLBACK_TEXT_SELECTION_START = LokCallbackType.TEXT_SELECTION_START
    const val CALLBACK_TEXT_SELECTION_END = LokCallbackType.TEXT_SELECTION_END
    const val CALLBACK_CURSOR_VISIBLE = LokCallbackType.CURSOR_VISIBLE
    const val CALLBACK_GRAPHIC_SELECTION = LokCallbackType.GRAPHIC_SELECTION
    const val CALLBACK_SEARCH_RESULT_SELECTION = LokCallbackType.SEARCH_RESULT_SELECTION
    const val CALLBACK_CELL_CURSOR = LokCallbackType.CELL_CURSOR
    const val CALLBACK_CELL_FORMULA = LokCallbackType.CELL_FORMULA
    const val CALLBACK_CELL_ADDRESS = LokCallbackType.CELL_ADDRESS
    const val CALLBACK_CELL_SELECTION_AREA = LokCallbackType.CELL_SELECTION_AREA
    const val CALLBACK_CELL_AUTO_FILL_AREA = LokCallbackType.CELL_AUTO_FILL_AREA
    const val CALLBACK_VALIDITY_LIST_BUTTON = LokCallbackType.VALIDITY_LIST_BUTTON

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    sealed interface RectParseResult {
        data object Clear : RectParseResult
        data class Rect(val rect: TwipRect) : RectParseResult
        data object Ignored : RectParseResult
    }

    sealed interface GraphicParseResult {
        data object Clear : GraphicParseResult
        data class Graphic(val selection: GraphicSelectionState) : GraphicParseResult
        data object Ignored : GraphicParseResult
    }

    sealed interface CellCursorParseResult {
        data object Clear : CellCursorParseResult
        data class Cursor(val cursor: CellCursorState) : CellCursorParseResult
        data object Ignored : CellCursorParseResult
    }

    fun isSelectionCallback(callbackType: Int): Boolean = when (callbackType) {
        CALLBACK_INVALIDATE_VISIBLE_CURSOR,
        CALLBACK_TEXT_SELECTION,
        CALLBACK_TEXT_SELECTION_START,
        CALLBACK_TEXT_SELECTION_END,
        CALLBACK_CURSOR_VISIBLE,
        CALLBACK_GRAPHIC_SELECTION,
        CALLBACK_SEARCH_RESULT_SELECTION,
        CALLBACK_CELL_CURSOR,
        CALLBACK_CELL_FORMULA,
        CALLBACK_CELL_ADDRESS,
        CALLBACK_CELL_SELECTION_AREA,
        CALLBACK_CELL_AUTO_FILL_AREA,
        CALLBACK_VALIDITY_LIST_BUTTON -> true
        else -> false
    }

    /**
     * Parses `LOK_CALLBACK_INVALIDATE_VISIBLE_CURSOR` which may be either:
     * - Legacy CSV: `"x, y, width, height"` or `"EMPTY"`
     * - Modern JSON: `{"rectangle": "x, y, width, height", ...}` or `{"rectangle": "EMPTY"}`
     *
     * Note: Caret rectangles in LibreOffice Writer commonly have `width = 0` with `height > 0`.
     */
    fun parseVisibleCursor(payload: String): RectParseResult {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || trimmed.equals("EMPTY", ignoreCase = true)) {
            return RectParseResult.Clear
        }
        val rectSpec = if (trimmed.startsWith("{")) {
            extractJsonRectangleField(trimmed) ?: return RectParseResult.Ignored
        } else {
            trimmed
        }
        return parseZeroWidthAllowedRect(rectSpec)
    }

    /**
     * Parses `LOK_CALLBACK_TEXT_SELECTION_START` / `LOK_CALLBACK_TEXT_SELECTION_END`.
     * Handle anchor rectangles may also have zero width (`x, y, 0, height`).
     */
    fun parseHandleRect(payload: String): RectParseResult {
        return parseZeroWidthAllowedRect(payload)
    }

    /**
     * Parses `LOK_CALLBACK_TEXT_SELECTION` (`"x1, y1, w1, h1; x2, y2, w2, h2"` or `"EMPTY"`).
     * Returns `emptyList()` when explicitly cleared, or `null` if payload is malformed.
     */
    fun parseTextSelectionRects(payload: String): List<TwipRect>? {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || trimmed.equals("EMPTY", ignoreCase = true)) {
            return emptyList()
        }
        val rects = parseSemicolonRectList(trimmed)
        return rects.takeIf { it.isNotEmpty() }
    }

    /** Parses `LOK_CALLBACK_CURSOR_VISIBLE` (`"true"` / `"false"`). */
    fun parseCursorVisible(payload: String): Boolean? = when (payload.trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    /**
     * Parses `LOK_CALLBACK_GRAPHIC_SELECTION`:
     * `"x, y, width, height[, rotationAngleHundredths[, {json extra info with handles}]]"`
     * or `"EMPTY"` / `"INVISIBLE"`.
     *
     * LibreOffice 26.2 (`svdmrkv.cxx`) appends a JSON object carrying object metadata and exact
     * `SdrHdl` coordinates (`handles.kinds.rectangle["1".."8"]`) after the 5th comma.
     */
    fun parseGraphicSelection(payload: String): GraphicParseResult {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() ||
            trimmed.equals("EMPTY", ignoreCase = true) ||
            trimmed.equals("INVISIBLE", ignoreCase = true)
        ) {
            return GraphicParseResult.Clear
        }
        val jsonStart = trimmed.indexOf('{')
        val numericPrefix = if (jsonStart >= 0) {
            trimmed.substring(0, jsonStart).trimEnd(',', ' ', '\t', '\r', '\n')
        } else {
            trimmed
        }
        val nums = parseLongs(numericPrefix)
        if (nums.size < 4 || nums[2] <= 0L || nums[3] <= 0L) {
            return GraphicParseResult.Ignored
        }
        val angle = nums.getOrNull(4)?.toInt() ?: 0
        val bounds = TwipRect(Twip(nums[0]), Twip(nums[1]), Twip(nums[2]), Twip(nums[3]))
        val extra = if (jsonStart >= 0) parseGraphicSelectionExtra(trimmed.substring(jsonStart)) else null
        return GraphicParseResult.Graphic(
            GraphicSelectionState(
                bounds = bounds,
                rotationAngleHundredths = angle,
                isChartOrOle = extra?.isChartOrOle ?: false,
                handles = extra?.handles.orEmpty(),
                rotationPivot = extra?.rotationPivot,
                isRotateMode = extra?.isRotateMode ?: false,
            ),
        )
    }

    private data class GraphicSelectionExtra(
        val isChartOrOle: Boolean,
        val handles: Map<GraphicHandleRole, TwipPoint>,
        val rotationPivot: TwipPoint?,
        val isRotateMode: Boolean,
    )

    private fun parseGraphicSelectionExtra(rawJson: String): GraphicSelectionExtra? {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return null
        val isMath = (root["isMathObject"] as? JsonPrimitive)?.booleanOrNull == true
        val handles = LinkedHashMap<GraphicHandleRole, TwipPoint>(8)
        val kinds = (root["handles"] as? JsonObject)?.get("kinds") as? JsonObject
        val rectangle = kinds?.get("rectangle") as? JsonObject
        if (rectangle != null) {
            for ((kindKey, role) in SDR_RECTANGLE_HANDLE_ROLES) {
                parseFirstHandlePoint(rectangle[kindKey])?.let { handles[role] = it }
            }
        }
        val others = kinds?.get("others") as? JsonObject
        // SdrHdlKind::Ref1 = 12 (rotation pivot); Mirror mode also emits Ref2 = 13.
        val hasRef2 = others?.get(SDR_HDL_KIND_REF2) != null
        val rotationPivot = if (!hasRef2) parseFirstHandlePoint(others?.get(SDR_HDL_KIND_REF1)) else null
        // Writer images (SwGrfNode, bLimitedRotation=true in svdmrkv.cxx) omit Ref1 and edge handles
        // in SdrDragMode::Rotate, emitting strictly the 4 corner handles (1, 3, 6, 8).
        val isLimitedRotationCornersOnly = handles.keys == ROTATION_CORNER_ROLES
        return GraphicSelectionExtra(
            isChartOrOle = isMath,
            handles = handles,
            rotationPivot = rotationPivot,
            isRotateMode = rotationPivot != null || isLimitedRotationCornersOnly,
        )
    }

    private fun parseFirstHandlePoint(kindEntry: kotlinx.serialization.json.JsonElement?): TwipPoint? {
        val arr = kindEntry as? JsonArray ?: return null
        val first = arr.firstOrNull() as? JsonObject ?: return null
        val point = first["point"] as? JsonObject ?: return null
        val x = (point["x"] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull() }
        val y = (point["y"] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull() }
        return if (x != null && y != null) TwipPoint(Twip(x), Twip(y)) else null
    }

    // Matches upstream include/svx/svdhdl.hxx SdrHdlKind::UpperLeft (1) .. LowerRight (8), Ref1 (12), Ref2 (13).
    private const val SDR_HDL_KIND_REF1 = "12"
    private const val SDR_HDL_KIND_REF2 = "13"
    private val ROTATION_CORNER_ROLES: Set<GraphicHandleRole> = setOf(
        GraphicHandleRole.NW,
        GraphicHandleRole.NE,
        GraphicHandleRole.SW,
        GraphicHandleRole.SE,
    )
    private val SDR_RECTANGLE_HANDLE_ROLES: List<Pair<String, GraphicHandleRole>> = listOf(
        "1" to GraphicHandleRole.NW,
        "2" to GraphicHandleRole.N,
        "3" to GraphicHandleRole.NE,
        "4" to GraphicHandleRole.W,
        "5" to GraphicHandleRole.E,
        "6" to GraphicHandleRole.SW,
        "7" to GraphicHandleRole.S,
        "8" to GraphicHandleRole.SE,
    )

    /**
     * Parses `LOK_CALLBACK_CELL_CURSOR` or `getCommandValues(".uno:CellCursor")`:
     * `"x, y, width, height, column, row"` (or 4-element `"x, y, width, height"`),
     * optional JSON wrapper `{"commandValues": "..."}` / `{"rectangle": "..."}`, or `"EMPTY"`.
     */
    fun parseCellCursor(payload: String, formulaText: String): CellCursorParseResult {
        val rawTrimmed = payload.trim()
        val trimmed = if (rawTrimmed.startsWith("{")) {
            extractJsonCellCursorField(rawTrimmed)?.trim() ?: return CellCursorParseResult.Ignored
        } else {
            rawTrimmed
        }
        if (trimmed.isEmpty() || trimmed.equals("EMPTY", ignoreCase = true)) {
            return CellCursorParseResult.Clear
        }
        val nums = parseLongs(trimmed)
        if (nums.size < 4 || nums[2] <= 0L || nums[3] <= 0L) {
            return CellCursorParseResult.Ignored
        }
        val column = nums.getOrNull(4)?.toInt()?.coerceAtLeast(0) ?: 0
        val row = nums.getOrNull(5)?.toInt()?.coerceAtLeast(0) ?: 0
        val addressLabel = "${CalcSpreadsheetState.columnIndexToLabel(column)}${row + 1}"
        return CellCursorParseResult.Cursor(
            CellCursorState(
                bounds = TwipRect(Twip(nums[0]), Twip(nums[1]), Twip(nums[2]), Twip(nums[3])),
                column = column,
                row = row,
                addressLabel = addressLabel,
                formulaText = formulaText,
            ),
        )
    }

    /**
     * Parses `LOK_CALLBACK_SEARCH_RESULT_SELECTION` JSON payload, returning highlights for [activePartIndex].
     * Returns `emptyList()` when cleared, or `null` when malformed.
     */
    fun parseSearchResultSelection(payload: String, activePartIndex: Int): List<TwipRect>? {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || trimmed.equals("EMPTY", ignoreCase = true)) {
            return emptyList()
        }
        val root = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return null
        val selections = root["searchResultSelection"] as? JsonArray ?: return emptyList()
        val result = mutableListOf<TwipRect>()
        for (element in selections) {
            val obj = element as? JsonObject ?: continue
            val entryPart = (obj["part"] as? JsonPrimitive)?.let { prim ->
                prim.intOrNull ?: prim.contentOrNull?.trim()?.toIntOrNull()
            }
            if (entryPart != null && entryPart != activePartIndex) continue
            val rectsStr = (obj["rectangles"] as? JsonPrimitive)?.contentOrNull ?: continue
            result += parseSemicolonRectList(rectsStr)
        }
        return result
    }

    /**
     * Parses `LOK_CALLBACK_CELL_SELECTION_AREA` or `LOK_CALLBACK_CELL_AUTO_FILL_AREA`
     * (`"x, y, width, height"` or `"EMPTY"`).
     */
    fun parseCellAreaRect(payload: String): RectParseResult {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || trimmed.equals("EMPTY", ignoreCase = true)) {
            return RectParseResult.Clear
        }
        val nums = parseLongs(trimmed)
        if (nums.size < 4 || nums[2] <= 0L || nums[3] <= 0L) {
            return RectParseResult.Ignored
        }
        return RectParseResult.Rect(
            TwipRect(Twip(nums[0]), Twip(nums[1]), Twip(nums[2]), Twip(nums[3])),
        )
    }

    /** Parses `LOK_CALLBACK_VALIDITY_LIST_BUTTON` (`"column, row, visible"`): the cell and whether it has the button. */
    fun parseListButton(payload: String): Pair<CalcCell, Boolean>? {
        val nums = parseLongs(payload)
        if (nums.size < 3) return null
        return CalcCell(column = nums[0].toInt(), row = nums[1].toInt()) to (nums[2] != 0L)
    }

    /** Parses `LOK_CALLBACK_CELL_ADDRESS` (e.g. `"B4"`, `"A1:C5"`, or `"EMPTY"`). */
    fun parseCellAddress(payload: String): String? {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || trimmed.equals("EMPTY", ignoreCase = true)) {
            return ""
        }
        return trimmed
    }

    private fun extractJsonRectangleField(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return null
        return (root["rectangle"] as? JsonPrimitive)?.contentOrNull
    }

    private fun extractJsonCellCursorField(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return null
        return (root["commandValues"] as? JsonPrimitive)?.contentOrNull
            ?: (root["rectangle"] as? JsonPrimitive)?.contentOrNull
    }

    private fun parseZeroWidthAllowedRect(raw: String): RectParseResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("EMPTY", ignoreCase = true)) {
            return RectParseResult.Clear
        }
        val nums = parseLongs(trimmed)
        if (nums.size < 4 || nums[2] < 0L || nums[3] <= 0L) {
            return RectParseResult.Ignored
        }
        return RectParseResult.Rect(
            TwipRect(Twip(nums[0]), Twip(nums[1]), Twip(nums[2]), Twip(nums[3])),
        )
    }

    private fun parseSemicolonRectList(raw: String): List<TwipRect> {
        val rects = mutableListOf<TwipRect>()
        for (segment in raw.split(';')) {
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) continue
            val nums = parseLongs(trimmed)
            if (nums.size >= 4 && nums[2] > 0L && nums[3] > 0L) {
                rects += TwipRect(Twip(nums[0]), Twip(nums[1]), Twip(nums[2]), Twip(nums[3]))
            }
        }
        return rects
    }

    private fun parseLongs(csv: String): List<Long> {
        val parts = csv.split(',')
        val out = ArrayList<Long>(parts.size)
        for (part in parts) {
            val parsed = part.trim().toLongOrNull() ?: return emptyList()
            out += parsed
        }
        return out
    }
}

/**
 * Thread-safe per-view accumulator merging incremental LibreOfficeKit cursor/selection callbacks
 * into immutable [SelectionOverlayState] snapshots.
 */
internal class ViewSelectionStateReducer {

    private val lock = Any()
    private var state = SelectionOverlayState()
    private var explicitCursorVisible: Boolean? = null
    private var pendingCellFormula: String = ""
    private var pendingCellAddress: String? = null
    private var mutationCount: Long = 0L

    fun currentState(): SelectionOverlayState = synchronized(lock) { state }

    fun reduce(callbackType: Int, payload: String, activePartIndex: Int): SelectionOverlayState? =
        synchronized(lock) {
            val next: SelectionOverlayState = when (callbackType) {
                LokSelectionCallbackParser.CALLBACK_INVALIDATE_VISIBLE_CURSOR -> {
                    when (val parsed = LokSelectionCallbackParser.parseVisibleCursor(payload)) {
                        LokSelectionCallbackParser.RectParseResult.Clear -> {
                            state.copy(caretRect = null, isCaretVisible = false)
                        }
                        is LokSelectionCallbackParser.RectParseResult.Rect -> {
                            state.copy(
                                caretRect = parsed.rect,
                                isCaretVisible = explicitCursorVisible ?: true,
                            )
                        }
                        LokSelectionCallbackParser.RectParseResult.Ignored -> return null
                    }
                }

                LokSelectionCallbackParser.CALLBACK_CURSOR_VISIBLE -> {
                    val visible = LokSelectionCallbackParser.parseCursorVisible(payload) ?: return null
                    explicitCursorVisible = visible
                    state.copy(isCaretVisible = visible)
                }

                LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION -> {
                    val rects = LokSelectionCallbackParser.parseTextSelectionRects(payload) ?: return null
                    if (rects.isEmpty()) {
                        state.copy(
                            textSelectionRects = emptyList(),
                            handleStart = null,
                            handleEnd = null,
                        )
                    } else {
                        state.copy(textSelectionRects = rects)
                    }
                }

                LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION_START -> {
                    when (val parsed = LokSelectionCallbackParser.parseHandleRect(payload)) {
                        LokSelectionCallbackParser.RectParseResult.Clear -> state.copy(handleStart = null)
                        is LokSelectionCallbackParser.RectParseResult.Rect -> state.copy(handleStart = parsed.rect)
                        LokSelectionCallbackParser.RectParseResult.Ignored -> return null
                    }
                }

                LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION_END -> {
                    when (val parsed = LokSelectionCallbackParser.parseHandleRect(payload)) {
                        LokSelectionCallbackParser.RectParseResult.Clear -> state.copy(handleEnd = null)
                        is LokSelectionCallbackParser.RectParseResult.Rect -> state.copy(handleEnd = parsed.rect)
                        LokSelectionCallbackParser.RectParseResult.Ignored -> return null
                    }
                }

                LokSelectionCallbackParser.CALLBACK_GRAPHIC_SELECTION -> {
                    when (val parsed = LokSelectionCallbackParser.parseGraphicSelection(payload)) {
                        LokSelectionCallbackParser.GraphicParseResult.Clear -> {
                            state.copy(graphicSelection = null)
                        }
                        is LokSelectionCallbackParser.GraphicParseResult.Graphic -> {
                            state.copy(graphicSelection = parsed.selection)
                        }
                        LokSelectionCallbackParser.GraphicParseResult.Ignored -> return null
                    }
                }

                LokSelectionCallbackParser.CALLBACK_SEARCH_RESULT_SELECTION -> {
                    val rects = LokSelectionCallbackParser.parseSearchResultSelection(payload, activePartIndex)
                        ?: return null
                    state.copy(searchHighlightRects = rects)
                }

                LokSelectionCallbackParser.CALLBACK_CELL_CURSOR -> {
                    val existingFormula = state.cellCursor?.formulaText ?: pendingCellFormula
                    when (val parsed = LokSelectionCallbackParser.parseCellCursor(payload, existingFormula)) {
                        LokSelectionCallbackParser.CellCursorParseResult.Clear -> {
                            state.copy(cellCursor = null, cellAutoFillArea = null)
                        }
                        is LokSelectionCallbackParser.CellCursorParseResult.Cursor -> {
                            val resolvedCursor = pendingCellAddress?.takeIf { it.isNotBlank() }?.let { addr ->
                                parsed.cursor.copy(addressLabel = addr)
                            } ?: parsed.cursor
                            pendingCellAddress = null
                            state.copy(cellCursor = resolvedCursor, cellAutoFillArea = null)
                        }
                        LokSelectionCallbackParser.CellCursorParseResult.Ignored -> return null
                    }
                }

                LokSelectionCallbackParser.CALLBACK_CELL_FORMULA -> {
                    pendingCellFormula = payload
                    val existingCell = state.cellCursor ?: return null
                    state.copy(cellCursor = existingCell.copy(formulaText = payload))
                }

                LokSelectionCallbackParser.CALLBACK_CELL_ADDRESS -> {
                    val parsedAddr = LokSelectionCallbackParser.parseCellAddress(payload) ?: return null
                    if (parsedAddr.isEmpty()) {
                        pendingCellAddress = null
                        return null
                    }
                    pendingCellAddress = parsedAddr
                    val existingCell = state.cellCursor ?: return null
                    state.copy(cellCursor = existingCell.copy(addressLabel = parsedAddr))
                }

                LokSelectionCallbackParser.CALLBACK_CELL_SELECTION_AREA -> {
                    when (val parsed = LokSelectionCallbackParser.parseCellAreaRect(payload)) {
                        LokSelectionCallbackParser.RectParseResult.Clear -> state.copy(cellSelectionArea = null)
                        is LokSelectionCallbackParser.RectParseResult.Rect -> state.copy(cellSelectionArea = parsed.rect)
                        LokSelectionCallbackParser.RectParseResult.Ignored -> return null
                    }
                }

                LokSelectionCallbackParser.CALLBACK_CELL_AUTO_FILL_AREA -> {
                    when (val parsed = LokSelectionCallbackParser.parseCellAreaRect(payload)) {
                        LokSelectionCallbackParser.RectParseResult.Clear -> state.copy(cellAutoFillArea = null)
                        is LokSelectionCallbackParser.RectParseResult.Rect -> state.copy(cellAutoFillArea = parsed.rect)
                        LokSelectionCallbackParser.RectParseResult.Ignored -> return null
                    }
                }

                LokSelectionCallbackParser.CALLBACK_VALIDITY_LIST_BUTTON -> {
                    val (cell, isShown) = LokSelectionCallbackParser.parseListButton(payload) ?: return null
                    when {
                        isShown -> state.copy(listButtonCell = cell)
                        // The button of the new cell is reported before the old one's end.
                        state.listButtonCell == cell -> state.copy(listButtonCell = null)
                        else -> return null
                    }
                }

                else -> return null
            }

            state = next
            mutationCount += 1L
            next
        }

    /**
     * Clears stale selection state ahead of a native part switch without emitting immediately.
     * Returns `(hadNonEmptyState, resetMutationCount)` so the caller can emit a clear event after
     * `setPart` only if the engine did not already deliver fresh selection callbacks for the new part.
     */
    fun prepareForPartSwitch(): Pair<Boolean, Long> = synchronized(lock) {
        val empty = SelectionOverlayState()
        val hadNonEmpty = state != empty
        state = empty
        explicitCursorVisible = null
        pendingCellFormula = ""
        pendingCellAddress = null
        mutationCount += 1L
        hadNonEmpty to mutationCount
    }

    fun emptyStateIfUnchangedSince(hadNonEmpty: Boolean, expectedMutationCount: Long): SelectionOverlayState? =
        synchronized(lock) {
            if (hadNonEmpty && mutationCount == expectedMutationCount) SelectionOverlayState() else null
        }
}
