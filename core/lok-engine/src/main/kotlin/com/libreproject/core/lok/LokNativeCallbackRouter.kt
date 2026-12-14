package com.libreproject.core.lok

import com.libreproject.core.common.JsDialogJsonDecoder
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Turns raw native callbacks (type + string payload) into typed [LokCallbackEvent]s. Selection
 * callbacks go through the view's [ViewSelectionStateReducer]; size changes update [LokSessionRecord].
 */
internal class LokNativeCallbackRouter(
    private val emit: (LokCallbackEvent) -> Unit,
) {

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
                    ),
                )
            }
            LokCallbackType.STATE_CHANGED -> {
                val splitIdx = payload.indexOf('=')
                if (splitIdx > 0) {
                    val cmd = UnoCommand(payload.substring(0, splitIdx).trim())
                    val stateVal = payload.substring(splitIdx + 1).trim()
                    emit(LokCallbackEvent.UnoStateChanged(sessionId, viewId, cmd, stateVal))
                }
            }
            LokCallbackType.DOCUMENT_SIZE_CHANGED -> {
                val parts = payload.split(',').mapNotNull { it.trim().toLongOrNull() }
                if (parts.size >= 2 && record != null) {
                    val newSize = TwipRect(Twip.ZERO, Twip.ZERO, Twip(parts[0]), Twip(parts[1]))
                    record.sizeTwips = newSize
                    emit(
                        LokCallbackEvent.DocumentSizeOrPartsChanged(
                            sessionId = sessionId,
                            viewId = viewId,
                            sizeTwips = newSize,
                            currentPart = record.currentPartIndex,
                            parts = record.parts,
                        ),
                    )
                }
            }
            LokCallbackType.SET_PART -> {
                val partIdx = payload.trim().toIntOrNull()
                if (partIdx != null && record != null) {
                    val bounded = partIdx.coerceIn(0, (record.parts.size - 1).coerceAtLeast(0))
                    record.currentPartIndex = bounded
                    emit(
                        LokCallbackEvent.DocumentSizeOrPartsChanged(
                            sessionId = sessionId,
                            viewId = viewId,
                            sizeTwips = record.sizeTwips,
                            currentPart = bounded,
                            parts = record.parts,
                        ),
                    )
                }
            }
            LokCallbackType.UNO_COMMAND_RESULT -> {
                parseUnoCommandResult(sessionId, viewId, payload)?.let(emit)
            }
            LokCallbackType.DOCUMENT_PASSWORD, LokCallbackType.DOCUMENT_PASSWORD_TO_MODIFY -> {
                emit(
                    LokCallbackEvent.PasswordRequired(
                        sessionId = sessionId,
                        viewId = viewId,
                        isToModify = callbackType == LokCallbackType.DOCUMENT_PASSWORD_TO_MODIFY,
                    ),
                )
            }
            LokCallbackType.CONTEXT_CHANGED -> {
                emit(LokCallbackEvent.ContextChanged(sessionId, viewId, mapContextName(payload)))
            }
            LokCallbackType.SEARCH_NOT_FOUND -> {
                emit(LokCallbackEvent.SearchNotFound(sessionId, viewId, payload))
            }
            LokCallbackType.COMMENT -> {
                val updated = record?.commentStore?.applyPayload(payload) ?: return
                emit(LokCallbackEvent.CommentsUpdated(sessionId, viewId, updated))
            }
            LokCallbackType.INVALIDATE_HEADER -> {
                val axis = payload.trim().ifEmpty { "all" }
                emit(LokCallbackEvent.CalcHeadersInvalidated(sessionId, viewId, axis))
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
            activePartIndex = record.currentPartIndex,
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
