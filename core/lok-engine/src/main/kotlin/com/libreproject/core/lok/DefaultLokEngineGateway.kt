package com.libreproject.core.lok

import android.hardware.HardwareBuffer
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
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class DefaultLokEngineGateway @Inject constructor(
    private val dispatcher: LokCommandDispatcher,
    private val nativeBackend: LokNativeBackend,
    private val embeddedParser: EmbeddedDocumentParser,
) : LokEngineGateway {


    private val sessions = ConcurrentHashMap<SessionId, LokSessionRecord>()
    private val _events = MutableSharedFlow<LokCallbackEvent>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: Flow<LokCallbackEvent> = _events.asSharedFlow()

    private val callbackRouter = LokNativeCallbackRouter(emit = { _events.tryEmit(it) })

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
                password = password,
            )
            when (handle) {
                LokOpenResult.PASSWORD_REQUIRED, LokOpenResult.PASSWORD_TO_MODIFY_REQUIRED ->
                    throw DocumentPasswordRequiredException(
                        isToModify = handle == LokOpenResult.PASSWORD_TO_MODIFY_REQUIRED,
                        wrongPassword = false,
                    )
                LokOpenResult.WRONG_PASSWORD, LokOpenResult.WRONG_PASSWORD_TO_MODIFY ->
                    throw DocumentPasswordRequiredException(
                        isToModify = handle == LokOpenResult.WRONG_PASSWORD_TO_MODIFY,
                        wrongPassword = true,
                    )
            }
            require(handle > 0L) { "Native engine failed to load document: $displayName" }

            // The full engine knows the real laid-out size; the parser's size is only an estimate.
            val sizeTwips = nativeBackend.getDocumentSizeTwips(handle)
                ?.takeIf { it.size >= 2 && it[0] > 0L && it[1] > 0L }
                ?.let { TwipRect(Twip.ZERO, Twip.ZERO, Twip(it[0]), Twip(it[1])) }
                ?: parsed.sizeTwips

            val parts = parsed.parts.map { it.part }
            sessions[sessionId] = LokSessionRecord(
                docHandle = handle,
                workingFilePath = workingFilePath,
                family = parsed.family,
                sizeTwips = sizeTwips,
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
                documentSizeTwips = sizeTwips,
                // The embedded preview runtime cannot edit or save documents: it is a viewer, and
                // presenting it as editable would silently lose every change.
                isReadOnly = readOnly || runtimeMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE,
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
        if (initializedMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE) {
            applyEmbeddedPartCommand(sessionId, viewId, record, command, args)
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

    override suspend fun setTextSelection(
        sessionId: SessionId,
        viewId: ViewId,
        type: LokEngineGateway.TextSelectionType,
        xTwip: Twip,
        yTwip: Twip,
    ) {
        val record = sessions[sessionId] ?: return
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            nativeBackend.setTextSelection(
                docHandle = record.docHandle,
                type = type.lokValue,
                xTwip = xTwip.value.toInt(),
                yTwip = yTwip.value.toInt(),
            )
        }
    }

    override suspend fun setGraphicSelection(
        sessionId: SessionId,
        viewId: ViewId,
        type: LokEngineGateway.GraphicSelectionType,
        xTwip: Twip,
        yTwip: Twip,
    ) {
        val record = sessions[sessionId] ?: return
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            nativeBackend.setGraphicSelection(
                docHandle = record.docHandle,
                type = type.lokValue,
                xTwip = xTwip.value.toInt(),
                yTwip = yTwip.value.toInt(),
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
        val argsJson = LokJson.dialogEvent(widgetId, action, data)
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
        if (initializedMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE) {
            // The preview runtime never changes the document: "saving" it is copying the working
            // file, and converting it to another format is impossible without the full engine.
            if (!exportFormatFilter.isNullOrBlank()) {
                throw UnsupportedOperationException("Export to $exportFormatFilter needs the full LibreOffice engine")
            }
            if (destination != record.workingFilePath) {
                File(record.workingFilePath).copyTo(File(destination), overwrite = true)
            }
            return@runCatching
        }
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
        callbackRouter.route(sessionId, viewId, sessions[sessionId], callbackType, payload)
    }

    /**
     * Embedded preview mode only: mirrors sheet tab / slide sorter commands onto the session's part
     * list ([EmbeddedPartEditor]) and announces the new parts with a full repaint.
     */
    private fun applyEmbeddedPartCommand(
        sessionId: SessionId,
        viewId: ViewId,
        record: LokSessionRecord,
        command: UnoCommand,
        args: Map<String, UnoArgValue>,
    ) {
        val edit = synchronized(record.partsLock) {
            val result = when (record.family) {
                DocumentFamily.CALC ->
                    EmbeddedPartEditor.applyCalcSheetCommand(record.parts, record.currentPartIndex, command, args)
                DocumentFamily.IMPRESS, DocumentFamily.DRAW ->
                    EmbeddedPartEditor.applySlideCommand(record.family, record.parts, record.currentPartIndex, command, args)
                else -> null
            }
            result?.also {
                record.parts = it.parts
                record.currentPartIndex = it.currentPartIndex
            }
        } ?: return
        _events.tryEmit(
            LokCallbackEvent.DocumentSizeOrPartsChanged(
                sessionId = sessionId,
                viewId = viewId,
                sizeTwips = record.sizeTwips,
                currentPart = edit.currentPartIndex,
                parts = edit.parts,
            ),
        )
        _events.tryEmit(
            LokCallbackEvent.InvalidateTiles(
                sessionId = sessionId,
                viewId = viewId,
                partIndex = edit.currentPartIndex,
                dirtyRect = null,
            ),
        )
    }

    private fun serializeUnoArgs(args: Map<String, UnoArgValue>): String = LokJson.unoArgs(args)
}
