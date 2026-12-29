package com.libreproject.core.lok

import com.libreproject.core.common.JsDialogJsonDecoder
import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Turns raw native callbacks (type + string payload) into typed [LokCallbackEvent]s. Selection
 * callbacks go through the view's [ViewSelectionStateReducer]; size changes update [LokSessionRecord].
 */
internal class LokNativeCallbackRouter(
    private val emit: (LokCallbackEvent) -> Unit,
    private val nextInvalidation: () -> Long,
) {
    private val lastStatusPercent = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** [record] is `null` for a callback that arrives after (or before) its session is known. */
    fun route(
        sessionId: SessionId,
        viewId: ViewId,
        record: LokSessionRecord?,
        callbackType: Int,
        payload: String,
    ) {
        if (LokSelectionCallbackParser.isSelectionCallback(callbackType)) {
            if (record != null) routeSelection(sessionId, viewId, record, callbackType, payload)
            return
        }

        when (callbackType) {
            LokCallbackType.INVALIDATE_TILES -> {
                val (partIndex, dirtyRect) = parseInvalidateTilesPayload(
                    payload = payload,
                    fallbackPartIndex = record?.currentPartIndex ?: 0,
                )
                emit(
                    LokCallbackEvent.InvalidateTiles(
                        sessionId = sessionId,
                        viewId = viewId,
                        partIndex = partIndex,
                        dirtyRect = dirtyRect,
                        sequence = nextInvalidation(),
                    ),
                )
            }
            LokCallbackType.STATE_CHANGED -> {
                val splitIdx = payload.indexOf('=')
                if (splitIdx <= 0) return
                val cmd = UnoCommand(payload.substring(0, splitIdx).trim())
                if (cmd !in UnoCommand.REPORTED_STATES) return
                val stateVal = payload.substring(splitIdx + 1).trim()
                emit(LokCallbackEvent.UnoStateChanged(sessionId, viewId, cmd, stateVal))
            }
            LokCallbackType.DOCUMENT_SIZE_CHANGED -> {
                val parts = payload.split(',').mapNotNull { it.trim().toLongOrNull() }
                if (parts.size >= 2 && record != null) {
                    val newSize = TwipRect(Twip.ZERO, Twip.ZERO, Twip(parts[0]), Twip(parts[1]))
                    record.sizeTwips = newSize
                    emit(record.sizeOrPartsEvent(sessionId, viewId))
                }
            }
            LokCallbackType.SET_PART -> {
                val partIdx = payload.trim().toIntOrNull()
                if (partIdx != null && record != null) {
                    val bounded = partIdx.coerceIn(0, (record.parts.size - 1).coerceAtLeast(0))
                    record.currentPartIndex = bounded
                    emit(record.sizeOrPartsEvent(sessionId, viewId))
                }
            }
            LokCallbackType.STATUS_INDICATOR_START -> {
                lastStatusPercent[sessionId.value] = 0
                emit(
                    LokCallbackEvent.StatusIndicatorChanged(
                        sessionId = sessionId,
                        viewId = viewId,
                        percent = 0,
                        label = payload.trim().ifEmpty { null },
                    ),
                )
            }
            LokCallbackType.STATUS_INDICATOR_SET_VALUE -> {
                val percent = payload.trim().toIntOrNull()?.coerceIn(0, 100) ?: return
                val prev = lastStatusPercent[sessionId.value] ?: -100
                // Throttle UI progress updates to >=5% jumps (or boundary 0/100) to avoid chatter (G4).
                if (percent == 0 || percent == 100 || kotlin.math.abs(percent - prev) >= 5) {
                    lastStatusPercent[sessionId.value] = percent
                    emit(
                        LokCallbackEvent.StatusIndicatorChanged(
                            sessionId = sessionId,
                            viewId = viewId,
                            percent = percent,
                        ),
                    )
                }
            }
            LokCallbackType.STATUS_INDICATOR_FINISH -> {
                lastStatusPercent.remove(sessionId.value)
                emit(
                    LokCallbackEvent.StatusIndicatorChanged(
                        sessionId = sessionId,
                        viewId = viewId,
                        percent = null,
                    ),
                )
            }
            LokCallbackType.UNO_COMMAND_RESULT -> {
                parseUnoCommandResult(sessionId, viewId, payload)?.let(emit)
            }
            LokCallbackType.CONTEXT_CHANGED -> {
                emit(LokCallbackEvent.ContextChanged(sessionId, viewId, mapContextName(payload)))
            }
            LokCallbackType.SEARCH_NOT_FOUND -> {
                emit(LokCallbackEvent.SearchNotFound(sessionId, viewId, payload))
            }
            LokCallbackType.REDLINE_TABLE_SIZE_CHANGED, LokCallbackType.REDLINE_TABLE_ENTRY_MODIFIED ->
                emit(LokCallbackEvent.TrackedChangesChanged(sessionId, viewId))
            LokCallbackType.CONTENT_CONTROL -> {
                if (record == null) return
                val control = parseContentControl(payload)
                // Reported again with every cursor move inside the same field.
                if (control == record.contentControl) return
                record.contentControl = control
                emit(LokCallbackEvent.ContentControlChanged(sessionId, viewId, control))
            }
            LokCallbackType.COMMENT -> {
                val updated = record?.commentStore?.applyPayload(payload) ?: return
                emit(LokCallbackEvent.CommentsUpdated(sessionId, viewId, updated))
            }
            LokCallbackType.INVALIDATE_HEADER -> {
                // Handled directly in DefaultLokEngineGateway.scheduleGeometryRefresh (#58).
            }
            LokCallbackType.JSDIALOG -> {
                JsDialogJsonDecoder.parse(payload).onSuccess { dialogPayload ->
                    emit(LokCallbackEvent.JsDialogUpdated(sessionId, viewId, dialogPayload))
                }
            }
        }
    }

    private fun routeSelection(
        sessionId: SessionId,
        viewId: ViewId,
        record: LokSessionRecord,
        callbackType: Int,
        payload: String,
    ) {
        if (callbackType == LokSelectionCallbackParser.CALLBACK_CELL_FORMULA) {
            emit(
                LokCallbackEvent.CalcFormulaOrAddressChanged(
                    sessionId = sessionId,
                    viewId = viewId,
                    formulaText = payload,
                ),
            )
        } else if (callbackType == LokSelectionCallbackParser.CALLBACK_CELL_ADDRESS) {
            val parsedAddr = LokSelectionCallbackParser.parseCellAddress(payload)
            if (!parsedAddr.isNullOrEmpty()) {
                emit(
                    LokCallbackEvent.CalcFormulaOrAddressChanged(
                        sessionId = sessionId,
                        viewId = viewId,
                        addressLabel = parsedAddr,
                    ),
                )
            }
        }
        val reducer = record.selectionReducers.computeIfAbsent(viewId) { ViewSelectionStateReducer() }
        val updatedOverlay = reducer.reduce(
            callbackType = callbackType,
            payload = payload,
            // To the engine a text is a single part; the current one is only the page of the cursor.
            activePartIndex = if (record.family == DocumentFamily.WRITER) 0 else record.currentPartIndex,
        )
        if (updatedOverlay != null) {
            emit(LokCallbackEvent.SelectionChanged(sessionId = sessionId, viewId = viewId, overlay = updatedOverlay))
        }
    }

    /**
     * Parses `LOK_CALLBACK_INVALIDATE_TILES` with or without `LOK_FEATURE_PART_IN_INVALIDATION_CALLBACK`:
     * - `"EMPTY"` / `"EMPTY, part"` / `"EMPTY, part, mode"`
     * - `"x, y, w, h"` / `"x, y, w, h, part"` / `"x, y, w, h, part, mode"`
     * A negative part index (e.g. Writer's `-1`) falls back to [fallbackPartIndex].
     */
    internal fun parseInvalidateTilesPayload(
        payload: String,
        fallbackPartIndex: Int,
    ): Pair<Int, TwipRect?> {
        val tokens = payload.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return fallbackPartIndex to null
        if (tokens[0].equals("EMPTY", ignoreCase = true)) {
            val part = tokens.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 } ?: fallbackPartIndex
            return part to null
        }
        val nums = tokens.mapNotNull { it.toLongOrNull() }
        if (nums.size < 4) return fallbackPartIndex to null
        val rect = TwipRect(Twip(nums[0]), Twip(nums[1]), Twip(nums[2]), Twip(nums[3]))
        val part = nums.getOrNull(4)?.toInt()?.takeIf { it >= 0 } ?: fallbackPartIndex
        return part to rect
    }

    private fun mapContextName(raw: String): EditingContext {
        val lower = raw.lowercase()
        return when {
            "table" in lower -> EditingContext.WRITER_TABLE
            "cell" in lower -> EditingContext.CALC_CELL
            "pivot" in lower -> EditingContext.CALC_PIVOT
            "chart" in lower -> EditingContext.EMBEDDED_CHART
            "math" in lower -> EditingContext.EMBEDDED_MATH
            "graphic" in lower -> EditingContext.GRAPHIC_IMAGE
            "draw" in lower -> EditingContext.DRAW_SHAPE
            "master" in lower -> EditingContext.MASTER_PAGE
            "annotation" in lower -> EditingContext.ANNOTATION_COMMENT
            "text" in lower -> EditingContext.WRITER_TEXT
            else -> EditingContext.DEFAULT
        }
    }

    /** `null` when the cursor left the field, or is in one that is filled by typing or tapping. */
    private fun parseContentControl(payload: String): ContentControl? {
        val obj = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return null
        fun text(name: String) = (obj[name] as? JsonPrimitive)?.contentOrNull
        if (text("action") != "show") return null
        return ContentControl(
            title = text("alias").orEmpty(),
            choices = (obj["items"] as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() },
            isDate = text("date") == "true",
        ).takeIf { it.choices.isNotEmpty() || it.isDate }
    }

    private fun parseUnoCommandResult(
        sessionId: SessionId,
        viewId: ViewId,
        payload: String,
    ): LokCallbackEvent.UnoCommandResult? {
        val obj = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return null
        val commandName = obj["commandName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (commandName.isEmpty()) return null
        val successPrim = obj["success"]?.jsonPrimitive
        val success = successPrim?.booleanOrNull
            ?: successPrim?.contentOrNull?.equals("true", ignoreCase = true)
            ?: false
        val resultJson = obj["result"]?.toString().orEmpty()
        return LokCallbackEvent.UnoCommandResult(
            sessionId = sessionId,
            viewId = viewId,
            commandName = commandName,
            success = success,
            resultJson = resultJson,
        )
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}
