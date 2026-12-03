package com.libreproject.core.lok

import android.hardware.HardwareBuffer
import com.libreproject.core.common.JsDialogJsonDecoder
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class DefaultLokEngineGateway @Inject constructor(
    private val dispatcher: LokCommandDispatcher,
    private val nativeBackend: LokNativeBackend,
    private val embeddedParser: EmbeddedDocumentParser,
) : LokEngineGateway {

    private data class ActiveSessionRecord(
        val docHandle: Long,
        val workingFilePath: String,
        val family: DocumentFamily,
        val sizeTwips: TwipRect,
        val parts: List<DocumentPart>,
        @Volatile var currentPartIndex: Int = 0,
        val nextViewId: AtomicInteger = AtomicInteger(1),
        val selectionReducers: ConcurrentHashMap<ViewId, ViewSelectionStateReducer> = ConcurrentHashMap(),
        val commentStore: SessionCommentStore = SessionCommentStore(),
    )

    private val sessions = ConcurrentHashMap<SessionId, ActiveSessionRecord>()
    private val _events = MutableSharedFlow<LokCallbackEvent>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: Flow<LokCallbackEvent> = _events.asSharedFlow()

    @Volatile
    private var initializedMode: EngineRuntimeMode? = null

    init {
        nativeBackend.setCallbackListener { sessionIdRaw, viewIdRaw, callbackType, payload ->
            handleNativeCallback(SessionId(sessionIdRaw), ViewId(viewIdRaw), callbackType, payload)
        }
    }

    override suspend fun openSession(
        sessionId: SessionId,
        workingFilePath: String,
        displayName: String,
        mimeType: String,
        originUriRaw: String,
        password: String?,
        readOnly: Boolean,
    ): Result<DocumentSession> = runCatching {
        val file = File(workingFilePath)
        val parsed = embeddedParser.parse(file, displayName, mimeType).getOrThrow()

        dispatcher.execute(LokCommandPriority.P1_UI_COMMAND) {
            val runtimeMode = initializedMode ?: nativeBackend.initialize("", "").also {
                initializedMode = it
            }

            val partNames = parsed.parts.map { it.part.name }.toTypedArray()
            val partLineBlocks = parsed.parts.map { it.lines.joinToString("\n") }.toTypedArray()

            val handle = nativeBackend.openDocument(
                sessionId = sessionId.value,
                filePath = workingFilePath,
                title = parsed.title,
                familyOrdinal = parsed.family.ordinal,
                widthTwips = parsed.sizeTwips.width.value,
                heightTwips = parsed.sizeTwips.height.value,
                partNames = partNames,
                partLineBlocks = partLineBlocks,
            )
            require(handle > 0L) { "Native engine failed to load document: $displayName" }

            val parts = parsed.parts.map { it.part }
            sessions[sessionId] = ActiveSessionRecord(
                docHandle = handle,
                workingFilePath = workingFilePath,
                family = parsed.family,
                sizeTwips = parsed.sizeTwips,
                parts = parts,
            )

            val defaultContext = when (parsed.family) {
                DocumentFamily.WRITER -> EditingContext.WRITER_TEXT
                DocumentFamily.CALC -> EditingContext.CALC_CELL
                DocumentFamily.IMPRESS -> EditingContext.SLIDE_PAGE
                DocumentFamily.DRAW -> EditingContext.DRAW_SHAPE
                DocumentFamily.MATH -> EditingContext.EMBEDDED_MATH
                DocumentFamily.BASE -> EditingContext.DEFAULT
            }

            _events.tryEmit(LokCallbackEvent.ContextChanged(sessionId, ViewId(0), defaultContext))

            DocumentSession(
                sessionId = sessionId,
                primaryViewId = ViewId(0),
                originUri = DocumentUri(originUriRaw),
                workingFilePath = workingFilePath,
                displayName = displayName,
                mimeType = mimeType,
                family = parsed.family,
                pageOrPartCount = parts.size,
                currentPartIndex = 0,
                parts = parts,
                documentSizeTwips = parsed.sizeTwips,
                isReadOnly = readOnly,
                isModified = false,
                signatureState = SignatureState.NONE,
                runtimeMode = runtimeMode,
            )
        }
    }

    override suspend fun createSecondaryView(sessionId: SessionId): Result<ViewId> = runCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        ViewId(record.nextViewId.getAndIncrement())
    }

    override suspend fun closeView(sessionId: SessionId, viewId: ViewId) {
        // Secondary views share the native document handle until closeSession is called.
    }

    override suspend fun closeSession(sessionId: SessionId) {
        val record = sessions.remove(sessionId) ?: return
        dispatcher.execute(LokCommandPriority.P1_UI_COMMAND) {
            nativeBackend.closeDocument(record.docHandle)
        }
    }

    override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> = runCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        val boundedIndex = partIndex.coerceIn(0, (record.parts.size - 1).coerceAtLeast(0))
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            nativeBackend.setPart(record.docHandle, boundedIndex)
            record.currentPartIndex = boundedIndex
        }
        _events.tryEmit(
            LokCallbackEvent.DocumentSizeOrPartsChanged(
                sessionId = sessionId,
                viewId = ViewId(0),
                sizeTwips = record.sizeTwips,
                currentPart = boundedIndex,
                parts = record.parts,
            ),
        )
        _events.tryEmit(
            LokCallbackEvent.InvalidateTiles(
                sessionId = sessionId,
                viewId = ViewId(0),
                partIndex = boundedIndex,
                dirtyRect = null,
            ),
        )
        record.selectionReducers.forEach { (viewId, reducer) ->
            reducer.resetIfNonEmpty()?.let { cleared ->
                _events.tryEmit(LokCallbackEvent.SelectionChanged(sessionId, viewId, cleared))
            }
        }
    }

    override suspend fun renderTileToHardwareBuffer(
        sessionId: SessionId,
        key: TileKey,
        buffer: HardwareBuffer,
        isSpeculativePrefetch: Boolean,
    ): Result<Unit> = runCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        val priority = if (isSpeculativePrefetch) {
            LokCommandPriority.P2_BACKGROUND
        } else {
            LokCommandPriority.P0_REALTIME
        }
        val rendered = dispatcher.execute(
            priority = priority,
            tileTag = LokCommandDispatcher.TileTaskTag(sessionId, key),
        ) {
            nativeBackend.paintTileToHardwareBuffer(
                docHandle = record.docHandle,
                partIndex = key.partIndex,
                tilePosXTwips = key.tileTwipRect.x.value,
                tilePosYTwips = key.tileTwipRect.y.value,
                tileWidthTwips = key.tileTwipRect.width.value,
                tileHeightTwips = key.tileTwipRect.height.value,
                buffer = buffer,
            )
        }
        check(rendered) { "Native tile rendering returned false for part=${key.partIndex}" }
    }

    override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: TwipRect) {
        dispatcher.cancelPendingTiles(sessionId, keepZoomMilli, visibleBounds)
    }

    override suspend fun postUnoCommand(
        sessionId: SessionId,
        viewId: ViewId,
        command: UnoCommand,
        args: Map<String, UnoArgValue>,
        notifyWhenFinished: Boolean,
    ) {
        val record = sessions[sessionId] ?: return
        val argsJson = serializeUnoArgs(args)
        dispatcher.execute(LokCommandPriority.P1_UI_COMMAND) {
            nativeBackend.postUnoCommand(record.docHandle, command.command, argsJson, notifyWhenFinished)
        }
    }

    override suspend fun postTouchEvent(
        sessionId: SessionId,
        viewId: ViewId,
        action: LokEngineGateway.TouchAction,
        xTwip: Twip,
        yTwip: Twip,
        clickCount: Int,
        modifiers: Int,
    ) {
        val record = sessions[sessionId] ?: return
        val lokType = when (action) {
            LokEngineGateway.TouchAction.DOWN -> 0
            LokEngineGateway.TouchAction.UP -> 1
            LokEngineGateway.TouchAction.MOVE -> 2
        }
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            nativeBackend.postMouseEvent(
                docHandle = record.docHandle,
                type = lokType,
                xTwip = xTwip.value.toInt(),
                yTwip = yTwip.value.toInt(),
                count = clickCount,
                buttons = 1,
                modifier = modifiers,
            )
        }
    }

    override suspend fun postImeExtTextInput(
        sessionId: SessionId,
        viewId: ViewId,
        phase: LokEngineGateway.ImeCompositionPhase,
        text: String,
    ) {
        val record = sessions[sessionId] ?: return
        val phaseCode = if (phase == LokEngineGateway.ImeCompositionPhase.COMPOSING) 0 else 1
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            nativeBackend.postExtTextInput(record.docHandle, phaseCode, text)
        }
    }

    override suspend fun postKeyEvent(
        sessionId: SessionId,
        viewId: ViewId,
        type: LokEngineGateway.KeyAction,
        charCode: Int,
        keyCode: Int,
    ) {
        val record = sessions[sessionId] ?: return
        val lokType = if (type == LokEngineGateway.KeyAction.PRESS) 0 else 1
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            nativeBackend.postKeyEvent(record.docHandle, lokType, charCode, keyCode)
        }
    }

    override suspend fun sendJsDialogAction(
        sessionId: SessionId,
        viewId: ViewId,
        dialogId: String,
        widgetId: String,
        action: String,
        data: String?,
    ) {
        val windowId = dialogId.toLongOrNull() ?: 0L
        val escapedData = data?.replace("\"", "\\\"")
        val argsJson = buildString {
            append("{\"id\":\"")
            append(widgetId.replace("\"", "\\\""))
            append("\",\"cmd\":\"")
            append(action.replace("\"", "\\\""))
            append("\"")
            if (escapedData != null) {
                append(",\"data\":\"")
                append(escapedData)
                append("\"")
            }
            append("}")
        }
        dispatcher.execute(LokCommandPriority.P1_UI_COMMAND) {
            nativeBackend.sendDialogEvent(windowId, argsJson)
        }
    }

    override suspend fun saveWorkingCopy(
        sessionId: SessionId,
        exportFormatFilter: String?,
        targetPath: String?,
    ): Result<Unit> = runCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        val destination = targetPath ?: record.workingFilePath
        val saved = dispatcher.execute(LokCommandPriority.P2_BACKGROUND) {
            nativeBackend.saveAs(record.docHandle, destination, exportFormatFilter.orEmpty())
        }
        check(saved) { "Failed to persist document working copy to $destination" }
    }

    override suspend fun trimNativeMemory(level: Int) {
        dispatcher.execute(LokCommandPriority.P2_BACKGROUND) {
            nativeBackend.trimMemory(level)
        }
    }

    private fun handleNativeCallback(
        sessionId: SessionId,
        viewId: ViewId,
        callbackType: Int,
        payload: String,
    ) {
        val record = sessions[sessionId]
        if (LokSelectionCallbackParser.isSelectionCallback(callbackType)) {
            if (record == null) return
            val reducer = record.selectionReducers.computeIfAbsent(viewId) { ViewSelectionStateReducer() }
            val updatedOverlay = reducer.reduce(
                callbackType = callbackType,
                payload = payload,
                activePartIndex = record.currentPartIndex,
            )
            if (updatedOverlay != null) {
                _events.tryEmit(
                    LokCallbackEvent.SelectionChanged(
                        sessionId = sessionId,
                        viewId = viewId,
                        overlay = updatedOverlay,
                    ),
                )
            }
            return
        }

        when (callbackType) {
            CALLBACK_INVALIDATE_TILES -> {
                val rect = parseTwipRectOrNull(payload)
                _events.tryEmit(
                    LokCallbackEvent.InvalidateTiles(
                        sessionId = sessionId,
                        viewId = viewId,
                        partIndex = record?.currentPartIndex ?: 0,
                        dirtyRect = rect,
                    ),
                )
            }
            CALLBACK_STATE_CHANGED -> {
                val splitIdx = payload.indexOf('=')
                if (splitIdx > 0) {
                    val cmd = UnoCommand(payload.substring(0, splitIdx).trim())
                    val stateVal = payload.substring(splitIdx + 1).trim()
                    _events.tryEmit(LokCallbackEvent.UnoStateChanged(sessionId, viewId, cmd, stateVal))
                }
            }
            CALLBACK_DOCUMENT_SIZE_CHANGED -> {
                val parts = payload.split(',').mapNotNull { it.trim().toLongOrNull() }
                if (parts.size >= 2 && record != null) {
                    _events.tryEmit(
                        LokCallbackEvent.DocumentSizeOrPartsChanged(
                            sessionId = sessionId,
                            viewId = viewId,
                            sizeTwips = TwipRect(Twip.ZERO, Twip.ZERO, Twip(parts[0]), Twip(parts[1])),
                            currentPart = record.currentPartIndex,
                            parts = record.parts,
                        ),
                    )
                }
            }
            CALLBACK_DOCUMENT_PASSWORD, CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY -> {
                _events.tryEmit(
                    LokCallbackEvent.PasswordRequired(
                        sessionId = sessionId,
                        viewId = viewId,
                        isToModify = callbackType == CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY,
                    ),
                )
            }
            CALLBACK_CONTEXT_CHANGED -> {
                val mapped = mapContextName(payload)
                _events.tryEmit(LokCallbackEvent.ContextChanged(sessionId, viewId, mapped))
            }
            CALLBACK_SEARCH_NOT_FOUND -> {
                _events.tryEmit(LokCallbackEvent.SearchNotFound(sessionId, viewId, payload))
            }
            SessionCommentStore.CALLBACK_COMMENT -> {
                val updated = record?.commentStore?.applyPayload(payload) ?: return
                _events.tryEmit(LokCallbackEvent.CommentsUpdated(sessionId, viewId, updated))
            }
            CALLBACK_JSDIALOG -> {
                JsDialogJsonDecoder.parse(payload).onSuccess { dialogPayload ->
                    _events.tryEmit(LokCallbackEvent.JsDialogUpdated(sessionId, viewId, dialogPayload))
                }
            }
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

    private fun serializeUnoArgs(args: Map<String, UnoArgValue>): String {
        if (args.isEmpty()) return ""
        return args.entries.joinToString(prefix = "{", postfix = "}") { (key, value) ->
            val (typeName, serializedVal) = when (value) {
                is UnoArgValue.Str -> "string" to "\"${value.value.replace("\"", "\\\"")}\""
                is UnoArgValue.Int32 -> "long" to value.value.toString()
                is UnoArgValue.Float64 -> "double" to value.value.toString()
                is UnoArgValue.Bool -> "boolean" to value.value.toString()
                is UnoArgValue.UnsignedInt32 -> "unsigned long" to value.value.toString()
            }
            "\"$key\":{\"type\":\"$typeName\",\"value\":$serializedVal}"
        }
    }

    companion object {
        private const val CALLBACK_INVALIDATE_TILES = 0
        private const val CALLBACK_STATE_CHANGED = 8
        private const val CALLBACK_DOCUMENT_SIZE_CHANGED = 13
        private const val CALLBACK_SEARCH_NOT_FOUND = 15
        private const val CALLBACK_DOCUMENT_PASSWORD = 23
        private const val CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY = 24
        private const val CALLBACK_CONTEXT_CHANGED = 25
        private const val CALLBACK_JSDIALOG = 50
    }
}
