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
        /** Follows LOK_CALLBACK_DOCUMENT_SIZE_CHANGED, so part switches never report a stale size. */
        @Volatile var sizeTwips: TwipRect,
        @Volatile var parts: List<DocumentPart>,
        @Volatile var currentPartIndex: Int = 0,
        val partsLock: Any = Any(),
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
            sessions[sessionId] = ActiveSessionRecord(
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
            when (record.family) {
                DocumentFamily.CALC -> {
                    applyEmbeddedCalcSheetCommandIfApplicable(sessionId, viewId, record, command, args)
                }
                DocumentFamily.IMPRESS, DocumentFamily.DRAW -> {
                    applyEmbeddedImpressSlideCommandIfApplicable(sessionId, viewId, record, command, args)
                }
                else -> Unit
            }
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
        val record = sessions[sessionId]
        if (LokSelectionCallbackParser.isSelectionCallback(callbackType)) {
            if (record == null) return
            if (callbackType == LokSelectionCallbackParser.CALLBACK_CELL_FORMULA) {
                _events.tryEmit(
                    LokCallbackEvent.CalcFormulaOrAddressChanged(
                        sessionId = sessionId,
                        viewId = viewId,
                        formulaText = payload,
                    ),
                )
            } else if (callbackType == LokSelectionCallbackParser.CALLBACK_CELL_ADDRESS) {
                val parsedAddr = LokSelectionCallbackParser.parseCellAddress(payload)
                if (!parsedAddr.isNullOrEmpty()) {
                    _events.tryEmit(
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
                    val newSize = TwipRect(Twip.ZERO, Twip.ZERO, Twip(parts[0]), Twip(parts[1]))
                    record.sizeTwips = newSize
                    _events.tryEmit(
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
            CALLBACK_INVALIDATE_HEADER -> {
                val axis = payload.trim().ifEmpty { "all" }
                _events.tryEmit(LokCallbackEvent.CalcHeadersInvalidated(sessionId, viewId, axis))
            }
            CALLBACK_JSDIALOG -> {
                JsDialogJsonDecoder.parse(payload).onSuccess { dialogPayload ->
                    _events.tryEmit(LokCallbackEvent.JsDialogUpdated(sessionId, viewId, dialogPayload))
                }
            }
        }
    }

    private fun applyEmbeddedCalcSheetCommandIfApplicable(
        sessionId: SessionId,
        viewId: ViewId,
        record: ActiveSessionRecord,
        command: UnoCommand,
        args: Map<String, UnoArgValue>,
    ) {
        val updated = synchronized(record.partsLock) {
            val mutable = record.parts.toMutableList()
            when (command) {
                UnoCommand.CALC_INSERT_SHEET -> {
                    val requestedName = (args["Name"] as? UnoArgValue.Str)?.value?.trim().orEmpty()
                        .ifEmpty { "Sheet${mutable.size + 1}" }
                    val insertAt = ((args["Index"] as? UnoArgValue.Int32)?.value?.minus(1) ?: mutable.size)
                        .coerceIn(0, mutable.size)
                    mutable.add(
                        insertAt,
                        DocumentPart(
                            index = insertAt,
                            name = requestedName,
                            hash = "sheet_${System.nanoTime()}",
                        ),
                    )
                    record.parts = mutable.mapIndexed { idx, part -> part.copy(index = idx) }
                    record.currentPartIndex = insertAt
                    true
                }
                UnoCommand.CALC_DELETE_SHEET -> {
                    if (mutable.size <= 1) return
                    val removeAt = ((args["Index"] as? UnoArgValue.Int32)?.value?.minus(1)
                        ?: record.currentPartIndex).coerceIn(0, mutable.lastIndex)
                    mutable.removeAt(removeAt)
                    record.parts = mutable.mapIndexed { idx, part -> part.copy(index = idx) }
                    record.currentPartIndex = removeAt.coerceIn(0, record.parts.lastIndex)
                    true
                }
                UnoCommand.CALC_RENAME_SHEET -> {
                    val newName = (args["Name"] as? UnoArgValue.Str)?.value?.trim().orEmpty()
                    if (newName.isEmpty()) return
                    val targetIdx = ((args["Index"] as? UnoArgValue.Int32)?.value?.minus(1)
                        ?: record.currentPartIndex).coerceIn(0, mutable.lastIndex)
                    mutable[targetIdx] = mutable[targetIdx].copy(name = newName)
                    record.parts = mutable.toList()
                    true
                }
                UnoCommand.CALC_MOVE_OR_COPY_SHEET -> {
                    val copy = (args["Copy"] as? UnoArgValue.Bool)?.value ?: false
                    val srcIdx = record.currentPartIndex.coerceIn(0, mutable.lastIndex)
                    val targetIdx = ((args["Index"] as? UnoArgValue.Int32)?.value?.minus(1)
                        ?: (srcIdx + 1)).coerceIn(0, if (copy) mutable.size else mutable.lastIndex)
                    if (copy) {
                        val source = mutable[srcIdx]
                        mutable.add(
                            targetIdx,
                            source.copy(
                                name = "${source.name}_2",
                                hash = "sheet_copy_${System.nanoTime()}",
                            ),
                        )
                        record.parts = mutable.mapIndexed { idx, part -> part.copy(index = idx) }
                        record.currentPartIndex = targetIdx
                    } else if (srcIdx != targetIdx) {
                        val moved = mutable.removeAt(srcIdx)
                        mutable.add(targetIdx.coerceIn(0, mutable.size), moved)
                        record.parts = mutable.mapIndexed { idx, part -> part.copy(index = idx) }
                        record.currentPartIndex = targetIdx.coerceIn(0, record.parts.lastIndex)
                    }
                    true
                }
                UnoCommand.CALC_SET_TAB_BG_COLOR -> {
                    val rgb = (args["TabBgColor"] as? UnoArgValue.Int32)?.value
                    val colorHex = if (rgb != null && rgb >= 0) {
                        String.format("#%06X", rgb and 0xFFFFFF)
                    } else {
                        null
                    }
                    val idx = record.currentPartIndex.coerceIn(0, mutable.lastIndex)
                    mutable[idx] = mutable[idx].copy(tabColorHex = colorHex)
                    record.parts = mutable.toList()
                    true
                }
                UnoCommand.CALC_PROTECT_SHEET -> {
                    val protect = (args["Protect"] as? UnoArgValue.Bool)?.value
                    val idx = record.currentPartIndex.coerceIn(0, mutable.lastIndex)
                    val nextProtected = protect ?: !mutable[idx].isProtected
                    mutable[idx] = mutable[idx].copy(isProtected = nextProtected)
                    record.parts = mutable.toList()
                    true
                }
                else -> false
            }
        }
        if (updated) {
            _events.tryEmit(
                LokCallbackEvent.DocumentSizeOrPartsChanged(
                    sessionId = sessionId,
                    viewId = viewId,
                    sizeTwips = record.sizeTwips,
                    currentPart = record.currentPartIndex,
                    parts = record.parts,
                ),
            )
            _events.tryEmit(
                LokCallbackEvent.InvalidateTiles(
                    sessionId = sessionId,
                    viewId = viewId,
                    partIndex = record.currentPartIndex,
                    dirtyRect = null,
                ),
            )
        }
    }

    private fun applyEmbeddedImpressSlideCommandIfApplicable(
        sessionId: SessionId,
        viewId: ViewId,
        record: ActiveSessionRecord,
        command: UnoCommand,
        args: Map<String, UnoArgValue>,
    ) {
        val labelPrefix = if (record.family == DocumentFamily.IMPRESS) "Slide" else "Page"
        val updated = synchronized(record.partsLock) {
            val mutable = record.parts.toMutableList()
            val activeIdx = record.currentPartIndex.coerceIn(0, mutable.lastIndex.coerceAtLeast(0))
            when (command) {
                UnoCommand.IMPRESS_INSERT_SLIDE -> {
                    val insertAt = (activeIdx + 1).coerceIn(0, mutable.size)
                    val requestedName = (args["Name"] as? UnoArgValue.Str)?.value?.trim().orEmpty()
                        .ifEmpty { "$labelPrefix ${mutable.size + 1}" }
                    mutable.add(
                        insertAt,
                        DocumentPart(
                            index = insertAt,
                            name = requestedName,
                            hash = "slide_${System.nanoTime()}",
                        ),
                    )
                    record.parts = mutable.mapIndexed { idx, part -> part.copy(index = idx) }
                    record.currentPartIndex = insertAt
                    true
                }
                UnoCommand.IMPRESS_DUPLICATE_SLIDE -> {
                    val src = mutable.getOrNull(activeIdx) ?: return
                    val insertAt = (activeIdx + 1).coerceIn(0, mutable.size)
                    mutable.add(
                        insertAt,
                        src.copy(
                            name = "${src.name} (Copy)",
                            hash = "slide_dup_${System.nanoTime()}",
                        ),
                    )
                    record.parts = mutable.mapIndexed { idx, part -> part.copy(index = idx) }
                    record.currentPartIndex = insertAt
                    true
                }
                UnoCommand.IMPRESS_DELETE_SLIDE -> {
                    if (mutable.size <= 1) return
                    val targetIdx = ((args["Index"] as? UnoArgValue.Int32)?.value ?: activeIdx)
                        .coerceIn(0, mutable.lastIndex)
                    mutable.removeAt(targetIdx)
                    record.parts = mutable.mapIndexed { idx, part -> part.copy(index = idx) }
                    record.currentPartIndex = targetIdx.coerceIn(0, record.parts.lastIndex)
                    true
                }
                UnoCommand.IMPRESS_RENAME_SLIDE -> {
                    val newName = (args["Name"] as? UnoArgValue.Str)?.value?.trim().orEmpty()
                    if (newName.isEmpty()) return
                    mutable[activeIdx] = mutable[activeIdx].copy(name = newName)
                    record.parts = mutable.toList()
                    true
                }
                UnoCommand.IMPRESS_HIDE_SLIDE -> {
                    mutable[activeIdx] = mutable[activeIdx].copy(isVisible = false)
                    record.parts = mutable.toList()
                    true
                }
                UnoCommand.IMPRESS_SHOW_SLIDE -> {
                    mutable[activeIdx] = mutable[activeIdx].copy(isVisible = true)
                    record.parts = mutable.toList()
                    true
                }
                UnoCommand.IMPRESS_MOVE_SLIDE -> {
                    val targetIdx = ((args["TargetIndex"] as? UnoArgValue.Int32)?.value ?: activeIdx)
                        .coerceIn(0, mutable.lastIndex)
                    if (targetIdx == activeIdx) return
                    val moved = mutable.removeAt(activeIdx)
                    mutable.add(targetIdx, moved)
                    record.parts = mutable.mapIndexed { idx, part -> part.copy(index = idx) }
                    record.currentPartIndex = targetIdx
                    true
                }
                else -> false
            }
        }
        if (updated) {
            _events.tryEmit(
                LokCallbackEvent.DocumentSizeOrPartsChanged(
                    sessionId = sessionId,
                    viewId = viewId,
                    sizeTwips = record.sizeTwips,
                    currentPart = record.currentPartIndex,
                    parts = record.parts,
                ),
            )
            _events.tryEmit(
                LokCallbackEvent.InvalidateTiles(
                    sessionId = sessionId,
                    viewId = viewId,
                    partIndex = record.currentPartIndex,
                    dirtyRect = null,
                ),
            )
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

    private fun serializeUnoArgs(args: Map<String, UnoArgValue>): String = LokJson.unoArgs(args)

    companion object {
        private const val CALLBACK_INVALIDATE_TILES = 0
        private const val CALLBACK_STATE_CHANGED = 8
        private const val CALLBACK_DOCUMENT_SIZE_CHANGED = 13
        private const val CALLBACK_SEARCH_NOT_FOUND = 12
        private const val CALLBACK_DOCUMENT_PASSWORD = 20
        private const val CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY = 21
        private const val CALLBACK_CONTEXT_CHANGED = 39
        private const val CALLBACK_INVALIDATE_HEADER = 33
        private const val CALLBACK_JSDIALOG = 50
    }
}
