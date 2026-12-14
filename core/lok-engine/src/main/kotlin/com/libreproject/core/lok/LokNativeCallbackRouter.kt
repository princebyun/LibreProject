package com.libreproject.core.lok

import com.libreproject.core.common.JsDialogJsonDecoder
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId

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
            CALLBACK_INVALIDATE_TILES -> {
                emit(
                    LokCallbackEvent.InvalidateTiles(
                        sessionId = sessionId,
                        viewId = viewId,
                        partIndex = record?.currentPartIndex ?: 0,
                        dirtyRect = parseTwipRectOrNull(payload),
                    ),
                )
            }
            CALLBACK_STATE_CHANGED -> {
                val splitIdx = payload.indexOf('=')
                if (splitIdx > 0) {
                    val cmd = UnoCommand(payload.substring(0, splitIdx).trim())
                    val stateVal = payload.substring(splitIdx + 1).trim()
                    emit(LokCallbackEvent.UnoStateChanged(sessionId, viewId, cmd, stateVal))
                }
            }
            CALLBACK_DOCUMENT_SIZE_CHANGED -> {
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
            CALLBACK_SET_PART -> {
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
            CALLBACK_DOCUMENT_PASSWORD, CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY -> {
                emit(
                    LokCallbackEvent.PasswordRequired(
                        sessionId = sessionId,
                        viewId = viewId,
                        isToModify = callbackType == CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY,
                    ),
                )
            }
            CALLBACK_CONTEXT_CHANGED -> {
                emit(LokCallbackEvent.ContextChanged(sessionId, viewId, mapContextName(payload)))
            }
            CALLBACK_SEARCH_NOT_FOUND -> {
                emit(LokCallbackEvent.SearchNotFound(sessionId, viewId, payload))
            }
            SessionCommentStore.CALLBACK_COMMENT -> {
                val updated = record?.commentStore?.applyPayload(payload) ?: return
                emit(LokCallbackEvent.CommentsUpdated(sessionId, viewId, updated))
            }
            CALLBACK_INVALIDATE_HEADER -> {
                val axis = payload.trim().ifEmpty { "all" }
                emit(LokCallbackEvent.CalcHeadersInvalidated(sessionId, viewId, axis))
            }
            CALLBACK_JSDIALOG -> {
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

    private fun parseTwipRectOrNull(payload: String): TwipRect? {
        if (payload.isBlank() || payload.equals("EMPTY", ignoreCase = true)) return null
        val nums = payload.split(',').mapNotNull { it.trim().toLongOrNull() }
        if (nums.size < 4) return null
        return TwipRect(Twip(nums[0]), Twip(nums[1]), Twip(nums[2]), Twip(nums[3]))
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

    private companion object {
        const val CALLBACK_INVALIDATE_TILES = 0
        const val CALLBACK_STATE_CHANGED = 8
        const val CALLBACK_SEARCH_NOT_FOUND = 12
        const val CALLBACK_DOCUMENT_SIZE_CHANGED = 13
        const val CALLBACK_SET_PART = 14
        const val CALLBACK_DOCUMENT_PASSWORD = 20
        const val CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY = 21
        const val CALLBACK_INVALIDATE_HEADER = 33
        const val CALLBACK_CONTEXT_CHANGED = 39
        // Upstream LibreOfficeKitEnums.h (libreoffice-26.2.7.3): LOK_CALLBACK_JSDIALOG = 46 (50 is INVALIDATE_SHEET_GEOMETRY).
        const val CALLBACK_JSDIALOG = 46
    }
}
