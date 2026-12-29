package com.libreproject.core.lok

import android.graphics.Bitmap
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.common.LibreTrace
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.ContentControlInput
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.StyleFamily
import com.libreproject.core.model.TrackedChange
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.UnoCommandPolicy
import com.libreproject.core.model.UnoEffect
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class DefaultLokEngineGateway @Inject constructor(
    private val dispatcher: LokCommandDispatcher,
    private val nativeBackend: LokNativeBackend,
    private val embeddedParser: EmbeddedDocumentParser,
    systemClipboard: SystemClipboard = SystemClipboard.None,
    private val userName: EngineUserName = EngineUserName { EngineUserName.DEFAULT },
) : LokEngineGateway {

    private val sessions = ConcurrentHashMap<SessionId, LokSessionRecord>()
    private val eventStream = LokEventStream(resync = ::resyncAfterDroppedEvents)
    override val events: Flow<LokCallbackEvent> = eventStream.events
    override val watchdogStalls: Flow<EngineWatchdogStall> = dispatcher.stalls

    private val documentSaver = LokDocumentSaver(
        dispatcher = dispatcher,
        nativeBackend = nativeBackend,
        runtimeMode = { initializedMode },
        findRecord = sessions::get,
        redrawFormula = ::redrawFormula,
        onFormulaRedrawn = { sessionId, viewId, record -> emitPartsChanged(sessionId, viewId, record) },
    )

    private fun emitEvent(event: LokCallbackEvent) = eventStream.emit(event)

    private val partsReader = LokPartsReader(nativeBackend)
    private val clipboard = LokClipboardExchange(dispatcher, nativeBackend, systemClipboard, ::emitEvent)

    /**
     * Number of the latest tile invalidation. Taken where the engine reports it, not where it is
     * collected: the collector runs later, when tiles painted after the change may already be done.
     */
    private val invalidationSequence = AtomicLong()

    /** What a collector that missed events needs: every open document's size, parts and a full repaint. */
    private fun resyncAfterDroppedEvents(): List<LokCallbackEvent> = sessions.entries
        .filter { it.value.isOpen }
        .flatMap { (sessionId, record) ->
            listOf(
                record.sizeOrPartsEvent(sessionId),
                LokCallbackEvent.InvalidateTiles(
                    sessionId = sessionId,
                    viewId = ViewId(0),
                    partIndex = LokCallbackEvent.InvalidateTiles.ALL_PARTS,
                    dirtyRect = null,
                    sequence = invalidationSequence.incrementAndGet(),
                ),
            )
        }

    override val lastInitDiagnostic: String?
        get() = nativeBackend.lastInitDiagnostic()

    private val callbackRouter = LokNativeCallbackRouter(
        emit = ::emitEvent,
        nextInvalidation = invalidationSequence::incrementAndGet,
    )

    /** Sessions showing an `.odf`, known before their record exists: the engine reports while loading. */
    private val formulaSessions = ConcurrentHashMap.newKeySet<SessionId>()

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
    ): Result<DocumentSession> = openSessionFromSource(
        sessionId = sessionId,
        workingFilePath = workingFilePath,
        loadFilePath = workingFilePath,
        displayName = displayName,
        mimeType = mimeType,
        originUriRaw = originUriRaw,
        password = password,
        readOnly = readOnly,
    )

    override suspend fun openSessionFromSource(
        sessionId: SessionId,
        workingFilePath: String,
        loadFilePath: String,
        displayName: String,
        mimeType: String,
        originUriRaw: String,
        password: String?,
        readOnly: Boolean,
    ): Result<DocumentSession> = suspendRunCatching {
        val file = File(loadFilePath)
        require(file.exists() && file.isFile) { "Working file does not exist: $loadFilePath" }

        try {
            loadDocument(sessionId, workingFilePath, loadFilePath, displayName, mimeType, originUriRaw, password, readOnly, file)
        } catch (cancelled: CancellationException) {
            // The engine thread may still be loading the document for this cancelled caller. The
            // close is queued behind that load (same priority, later sequence), so it closes the
            // document once loaded instead of leaving it open with nobody holding its session.
            withContext(NonCancellable) { closeSession(sessionId) }
            throw cancelled
        }
    }.onFailure { formulaSessions.remove(sessionId) }

    private suspend fun loadDocument(
        sessionId: SessionId,
        workingFilePath: String,
        loadFilePath: String,
        displayName: String,
        mimeType: String,
        originUriRaw: String,
        password: String?,
        readOnly: Boolean,
        file: File,
    ): DocumentSession {
        // Reads the whole file: done here, not on the engine thread that also draws other documents.
        val detectedText = DelimitedTextFormat.detect(file)
        val formula = if (TwipConverter.inferDocumentFamily(displayName, mimeType) == DocumentFamily.MATH) {
            FormulaDocument.read(file)
        } else {
            null
        }
        val author = userName.engineUserName()
        if (formula != null) formulaSessions.add(sessionId)
        return dispatcher.execute(
            priority = LokCommandPriority.P0_REALTIME,
            taskKind = "open",
            stallThresholdMs = LokCommandDispatcher.HEAVY_OP_STALL_THRESHOLD_MS,
        ) {
            val runtimeMode = initializedMode
                ?: LibreTrace.section(LibreTrace.ENGINE_INIT) { nativeBackend.initialize("", "") }.also { mode ->
                    // Never permanently cache fallback preview mode when the full engine IS bundled
                    // so retrying after a transient unpack/storage error works without process kill (#48).
                    if (mode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT || !nativeBackend.isEngineBundled()) {
                        initializedMode = mode
                    }
                }

            // In FULL_LIBREOFFICE_KIT mode, LibreOffice parses any supported format natively
            // (including encrypted files and legacy binary .doc/.xls/.ppt/.rtf that EmbeddedDocumentParser
            // cannot read), so only require embeddedParser in preview mode.
            val parsed = if (runtimeMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE) {
                embeddedParser.parse(file, displayName, mimeType).getOrThrow()
            } else {
                null
            }

            val inferredFamily = parsed?.family ?: TwipConverter.inferDocumentFamily(displayName, mimeType)
            val fallbackSize = parsed?.sizeTwips ?: partsReader.defaultSizeForFamily(inferredFamily)
            val partNames = parsed?.parts?.map { it.part.name }?.toTypedArray() ?: emptyArray()
            val partLineBlocks = parsed?.parts?.map { it.lines.joinToString("\n") }?.toTypedArray() ?: emptyArray()

            val delimitedText = detectedText.takeIf { runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT }

            val showsFormula = formula != null && runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            val handle = LibreTrace.section(LibreTrace.DOCUMENT_OPEN) {
                if (formula != null && showsFormula) {
                    openFormulaView(sessionId, workingFilePath, formula)
                } else {
                    nativeBackend.openDocument(
                        sessionId = sessionId.value,
                        filePath = loadFilePath,
                        title = parsed?.title ?: displayName,
                        familyOrdinal = inferredFamily.ordinal,
                        widthTwips = fallbackSize.width.value,
                        heightTwips = fallbackSize.height.value,
                        partNames = partNames,
                        partLineBlocks = partLineBlocks,
                        password = password,
                        readOnly = readOnly,
                        loadOptions = delimitedText?.loadOptions(),
                        renderOptions = LokJson.unoArgs(mapOf(".uno:Author" to UnoArgValue.Str(author))),
                    )
                }
            }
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
            if (handle <= 0L) {
                val nativeErr = nativeBackend.lastNativeError()?.takeIf { it.isNotBlank() }
                throw LokEngineOperationException(nativeErr ?: "Native engine failed to load document: $displayName")
            }
            // From here on the document is loaded: any failure must close it, or it stays open
            // in the engine with nobody holding its handle.
            try {
                LibreTrace.section(LibreTrace.DOCUMENT_READ) {
                    registerLoadedDocument(
                        LoadedDocument(
                            sessionId = sessionId,
                            handle = handle,
                            runtimeMode = runtimeMode,
                            inferredFamily = inferredFamily,
                            fallbackSize = fallbackSize,
                            previewParts = parsed?.parts?.map { it.part },
                            delimitedText = delimitedText,
                            formula = formula,
                            showsFormula = showsFormula,
                        ),
                        workingFilePath = workingFilePath,
                        displayName = displayName,
                        mimeType = mimeType,
                        originUriRaw = originUriRaw,
                        readOnly = readOnly,
                    )
                }
            } catch (failure: Throwable) {
                sessions.remove(sessionId)
                formulaSessions.remove(sessionId)
                nativeBackend.closeDocument(handle)
                throw failure
            }
        }
    }

    /** What [loadDocument] knows about the document it just loaded into the engine. */
    private class LoadedDocument(
        val sessionId: SessionId,
        val handle: Long,
        val runtimeMode: EngineRuntimeMode,
        val inferredFamily: DocumentFamily,
        val fallbackSize: TwipRect,
        val previewParts: List<DocumentPart>?,
        val delimitedText: DelimitedTextFormat?,
        val formula: FormulaDocument?,
        val showsFormula: Boolean,
    )

    /** Reads the loaded document's kind, parts and size and makes it a session. Engine thread only. */
    private fun registerLoadedDocument(
        loaded: LoadedDocument,
        workingFilePath: String,
        displayName: String,
        mimeType: String,
        originUriRaw: String,
        readOnly: Boolean,
    ): DocumentSession {
        val sessionId = loaded.sessionId
        val handle = loaded.handle
        val runtimeMode = loaded.runtimeMode
        val family = if (runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT && !loaded.showsFormula) {
            val nativeType = nativeBackend.getDocumentType(handle)
            // The engine loads such a document but can neither paint nor save it: better an
            // error than an empty page whose edits are lost.
            check(nativeType != LokDocumentType.OTHER) { "The engine cannot show or save this kind of document" }
            partsReader.resolveNativeFamily(nativeType, loaded.inferredFamily)
        } else {
            loaded.inferredFamily
        }

        val parts = if (runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            partsReader.queryNativeParts(handle, family)?.parts
                ?: loaded.previewParts
                ?: listOf(DocumentPart(index = 0, name = partsReader.defaultPartName(family, 0), hash = "lok-0"))
        } else {
            checkNotNull(loaded.previewParts)
        }

        val currentPartIndex = if (runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            nativeBackend.getCurrentPart(handle)
                .takeIf { it >= 0 }
                ?.coerceIn(0, (parts.size - 1).coerceAtLeast(0))
                ?: 0
        } else {
            0
        }

        // The full engine knows the real laid-out size; the parser's size is only an estimate.
        val sizeTwips = partsReader.readDocumentSize(handle) ?: loaded.fallbackSize

        val effectiveReadOnly = readOnly ||
            runtimeMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE ||
            // The view of a formula is always read-only; the formula itself need not be.
            (runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT && !loaded.showsFormula && nativeBackend.isDocumentReadOnly(handle))

        val record = LokSessionRecord(
            nativeHandle = handle,
            workingFilePath = workingFilePath,
            family = family,
            sizeTwips = sizeTwips,
            parts = parts,
            currentPartIndex = currentPartIndex,
            isReadOnly = effectiveReadOnly,
            delimitedText = loaded.delimitedText,
            formula = loaded.formula,
        )
        sessions[sessionId] = record

        val defaultContext = when (family) {
            DocumentFamily.WRITER -> EditingContext.WRITER_TEXT
            DocumentFamily.CALC -> EditingContext.CALC_CELL
            DocumentFamily.IMPRESS -> EditingContext.SLIDE_PAGE
            DocumentFamily.DRAW -> EditingContext.DRAW_SHAPE
            DocumentFamily.MATH -> EditingContext.EMBEDDED_MATH
            DocumentFamily.BASE -> EditingContext.DEFAULT
        }

        emitEvent(LokCallbackEvent.ContextChanged(sessionId, ViewId(0), defaultContext))
        if (runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            if (partsReader.rereadSheetGeometry(record)) emitEvent(record.sizeOrPartsEvent(sessionId))
            emitExistingComments(sessionId, record)
        }

        return DocumentSession(
            sessionId = sessionId,
            primaryViewId = ViewId(0),
            originUri = DocumentUri(originUriRaw),
            workingFilePath = workingFilePath,
            displayName = displayName,
            mimeType = mimeType,
            family = family,
            pageOrPartCount = parts.size,
            currentPartIndex = currentPartIndex,
            parts = parts,
            documentSizeTwips = sizeTwips,
            // The embedded preview runtime cannot edit or save documents, and LibreOffice
            // also opens modify-password-protected documents read-only when no modify
            // password was supplied.
            isReadOnly = effectiveReadOnly,
            isModified = false,
            signatureState = SignatureState.NONE,
            runtimeMode = runtimeMode,
            isDelimitedText = loaded.delimitedText != null,
        )
    }

    /**
     * Loads a page showing [formula] and returns its handle. The file is needed only while loading:
     * the engine keeps it open, as it does a working copy that a save replaces. Engine thread only.
     */
    private fun openFormulaView(sessionId: SessionId, workingFilePath: String, formula: FormulaDocument): Long {
        val view = File(
            File(workingFilePath).absoluteFile.parentFile,
            "${LokEngineGateway.FORMULA_VIEW_PREFIX}${System.nanoTime()}.odt",
        )
        val size = partsReader.defaultSizeForFamily(DocumentFamily.WRITER)
        val handle = try {
            formula.writeView(view)
            nativeBackend.openDocument(
                sessionId = sessionId.value,
                filePath = view.path,
                title = view.name,
                familyOrdinal = DocumentFamily.WRITER.ordinal,
                widthTwips = size.width.value,
                heightTwips = size.height.value,
                partNames = emptyArray(),
                partLineBlocks = emptyArray(),
                password = null,
                // Typing into the page around the formula would go nowhere.
                readOnly = true,
                loadOptions = null,
            )
        } finally {
            view.delete()
        }
        check(handle > 0L) { "Native engine failed to show the formula" }
        return handle
    }

    /** Repaints a formula changed since it was last drawn; `false` when there was nothing to do. Engine thread only. */
    private fun redrawFormula(sessionId: SessionId, record: LokSessionRecord): Boolean {
        val formula = record.formula ?: return false
        if (!record.isOpen || formula === record.drawnFormula) return false
        // The old view stays until the new one is loaded, so a failure leaves something to show.
        val handle = openFormulaView(sessionId, record.workingFilePath, formula)
        nativeBackend.closeDocument(record.replaceFormulaView(handle, formula))
        partsReader.readDocumentSize(handle)?.let { record.sizeTwips = it }
        return true
    }

    override suspend fun formulaMarkup(sessionId: SessionId): String? = sessions[sessionId]?.formula?.markup

    override suspend fun setFormulaMarkup(sessionId: SessionId, markup: String, redraw: Boolean): Result<Unit> =
        suspendRunCatching {
            val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
            val formula = checkNotNull(record.formula) { "Not a formula document" }
            check(!record.isReadOnly) { "The document is read-only" }
            // Before anything suspends: a save right after this call already writes the new formula.
            record.formula = formula.withMarkup(markup)
            if (!redraw) return@suspendRunCatching
            val redrawn = dispatcher.execute(LokCommandPriority.P0_REALTIME) { redrawFormula(sessionId, record) }
            if (redrawn) emitPartsChanged(sessionId, ViewId(0), record)
        }

    override suspend fun closeSession(sessionId: SessionId) {
        // Not cancellable, and the record leaves the map only on the engine thread right before the
        // native close: a caller cancelled midway can no longer drop the record and leak the document.
        withContext(NonCancellable) {
            dispatcher.execute(LokCommandPriority.P0_REALTIME, taskKind = "close") {
                formulaSessions.remove(sessionId)
                val record = sessions.remove(sessionId) ?: return@execute
                nativeBackend.closeDocument(record.markClosed())
            }
        }
    }

    override suspend fun setReadOnly(sessionId: SessionId, readOnly: Boolean): Result<Boolean> = suspendRunCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        if (initializedMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            return@suspendRunCatching record.isReadOnly
        }
        dispatcher.execute(LokCommandPriority.P0_REALTIME, taskKind = "set_read_only") {
            if (!record.isOpen) return@execute record.isReadOnly
            if (nativeBackend.setViewReadOnly(record.docHandle, readOnly)) {
                record.isReadOnly = readOnly
            }
            record.isReadOnly
        }
    }

    override suspend fun getPartPageRectangles(sessionId: SessionId): List<TwipRect> {
        val record = sessions[sessionId] ?: return emptyList()
        if (initializedMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT) return emptyList()
        val raw = runCatching {
            dispatcher.execute(LokCommandPriority.P0_REALTIME, taskKind = "page_rects") {
                if (!record.isOpen) null else nativeBackend.getPartPageRectangles(record.docHandle)
            }
        }.getOrNull() ?: return emptyList()
        return raw.split(';').mapNotNull { entry ->
            val nums = entry.split(',').mapNotNull { it.trim().toLongOrNull() }
            if (nums.size >= 4 && nums[2] > 0L && nums[3] > 0L) {
                TwipRect(Twip(nums[0]), Twip(nums[1]), Twip(nums[2]), Twip(nums[3]))
            } else {
                null
            }
        }
    }

    override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> = runCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        val boundedIndex = partIndex.coerceIn(0, (record.parts.size - 1).coerceAtLeast(0))
        var resetSnapshots = emptyMap<ViewId, Pair<Boolean, Long>>()
        var fallbackCellCursorPayload: String? = null
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            val partChanged = boundedIndex != record.currentPartIndex
            // Clear stale selection state BEFORE native setPart so synchronous callbacks emitted
            // by LibreOffice for the target part (e.g. Calc CELL_CURSOR) are preserved rather than wiped.
            resetSnapshots = prepareSelectionsForSwitch(record)
            record.currentPartIndex = boundedIndex
            nativeBackend.setPart(record.docHandle, boundedIndex)
            if (partChanged && initializedMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
                partsReader.readDocumentSize(record.docHandle)?.let { record.sizeTwips = it }
                // Never keep another sheet's sizes: without its own, the headers show the defaults.
                record.sheetGeometry = null
                partsReader.rereadSheetGeometry(record)
            }
            // Calc may omit a fresh CELL_CURSOR callback when switching sheets (e.g. identical A1
            // geometry deduplicated by LOK's callback flush handler); query the active cell cursor directly.
            if (record.family == DocumentFamily.CALC && initializedMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
                val primaryCursor = record.selectionReducers[ViewId(0)]?.currentState()?.cellCursor
                if (primaryCursor == null) {
                    fallbackCellCursorPayload = nativeBackend.getCommandValues(
                        record.docHandle,
                        CALC_CELL_CURSOR_COMMAND,
                    )
                }
            }
        }
        emitEvent(record.sizeOrPartsEvent(sessionId))
        emitEvent(
            LokCallbackEvent.InvalidateTiles(
                sessionId = sessionId,
                viewId = ViewId(0),
                partIndex = boundedIndex,
                dirtyRect = null,
                sequence = invalidationSequence.incrementAndGet(),
            ),
        )
        fallbackCellCursorPayload?.let { payload ->
            callbackRouter.route(
                sessionId = sessionId,
                viewId = ViewId(0),
                record = record,
                callbackType = LokCallbackType.CELL_CURSOR,
                payload = payload,
            )
        }
        emitClearedSelections(sessionId, record, resetSnapshots)
    }

    /** Clears every view's selection before the engine shows another part. Engine thread only. */
    private fun prepareSelectionsForSwitch(record: LokSessionRecord): Map<ViewId, Pair<Boolean, Long>> =
        record.selectionReducers.mapValues { (_, reducer) -> reducer.prepareForPartSwitch() }

    /** Reports the selections [prepareSelectionsForSwitch] cleared, unless the engine set new ones since. */
    private fun emitClearedSelections(
        sessionId: SessionId,
        record: LokSessionRecord,
        resetSnapshots: Map<ViewId, Pair<Boolean, Long>>,
    ) {
        resetSnapshots.forEach { (viewId, snapshot) ->
            val (hadNonEmpty, resetMutation) = snapshot
            record.selectionReducers[viewId]
                ?.emptyStateIfUnchangedSince(hadNonEmpty, resetMutation)
                ?.let { cleared ->
                    emitEvent(LokCallbackEvent.SelectionChanged(sessionId, viewId, cleared))
                }
        }
    }

    override suspend fun setSlideViewMode(sessionId: SessionId, mode: SlideViewMode): Result<Unit> = suspendRunCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        if (initializedMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT || !record.family.hasSlides) {
            throw UnsupportedOperationException("No slide views in this document")
        }
        var resetSnapshots = emptyMap<ViewId, Pair<Boolean, Long>>()
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            if (mode == record.slideViewMode) return@execute
            resetSnapshots = prepareSelectionsForSwitch(record)
            // Always by way of the slides: `.uno:NotesMode` would only take effect later, on an event
            // loop the app does not have, while the part mode switches at once but knows no masters.
            when (record.slideViewMode) {
                SlideViewMode.NORMAL -> Unit
                SlideViewMode.MASTER -> postViewCommand(record, UnoCommand.IMPRESS_NORMAL_VIEW)
                SlideViewMode.NOTES -> nativeBackend.setPartMode(record.docHandle, PART_MODE_SLIDES)
            }
            partsReader.refreshNativeParts(record)
            when (mode) {
                SlideViewMode.NORMAL -> Unit
                SlideViewMode.MASTER -> postViewCommand(record, UnoCommand.IMPRESS_SLIDE_MASTER_PAGE)
                SlideViewMode.NOTES -> nativeBackend.setPartMode(record.docHandle, PART_MODE_NOTES)
            }
            partsReader.refreshNativeParts(record)
        }
        emitPartsChanged(sessionId, ViewId(0), record, PartsChange.VIEW)
        emitClearedSelections(sessionId, record, resetSnapshots)
    }

    private fun postViewCommand(record: LokSessionRecord, command: UnoCommand) =
        nativeBackend.postUnoCommand(record.docHandle, command.command, "", notifyWhenFinished = false)

    override suspend fun movePart(sessionId: SessionId, fromIndex: Int, toIndex: Int): Result<Unit> = runCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        val count = record.parts.size
        require(fromIndex in 0 until count && toIndex in 0 until count) {
            "Part move out of range: $fromIndex -> $toIndex (count=$count)"
        }
        if (fromIndex == toIndex) return@runCatching
        if (initializedMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            throw UnsupportedOperationException("Reordering slides requires the full LibreOffice engine")
        }
        // SdDrawDocument::MovePages(nTargetPage, ...) inserts AFTER nTargetPage (-1 = before slide 0).
        val targetPosition = if (toIndex < fromIndex) toIndex - 1 else toIndex
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            for (idx in 0 until count) {
                nativeBackend.selectPart(record.docHandle, idx, 0)
            }
            nativeBackend.selectPart(record.docHandle, fromIndex, 1)
            nativeBackend.moveSelectedParts(record.docHandle, targetPosition, duplicate = false)
            nativeBackend.setPart(record.docHandle, toIndex)
            record.currentPartIndex = toIndex
            partsReader.refreshNativeParts(record)
        }
        emitPartsChanged(sessionId, ViewId(0), record)
    }

    override suspend fun setClientZoom(
        sessionId: SessionId,
        tilePixelWidth: Int,
        tilePixelHeight: Int,
        tileTwipWidth: Int,
        tileTwipHeight: Int,
    ) {
        if (initializedMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT) return
        if (tilePixelWidth <= 0 || tilePixelHeight <= 0 || tileTwipWidth <= 0 || tileTwipHeight <= 0) return
        val record = sessions[sessionId] ?: return
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            if (!record.isOpen) return@execute
            nativeBackend.setClientZoom(
                docHandle = record.docHandle,
                tilePixelWidth = tilePixelWidth,
                tilePixelHeight = tilePixelHeight,
                tileTwipWidth = tileTwipWidth,
                tileTwipHeight = tileTwipHeight,
            )
            if (record.family == DocumentFamily.CALC) {
                if (partsReader.rereadDocumentSize(record)) emitEvent(record.sizeOrPartsEvent(sessionId))
                if (record.selectionReducers[ViewId(0)]?.currentState()?.cellCursor != null) {
                    // Handed on right here: later it could overwrite a cursor the engine moved meanwhile.
                    nativeBackend.getCommandValues(record.docHandle, CALC_CELL_CURSOR_COMMAND)?.let { payload ->
                        callbackRouter.route(sessionId, ViewId(0), record, LokCallbackType.CELL_CURSOR, payload)
                    }
                }
            }
        }
    }

    override suspend fun setClientVisibleArea(sessionId: SessionId, visibleRect: TwipRect) {
        if (initializedMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT) return
        if (visibleRect.width.value <= 0L || visibleRect.height.value <= 0L) return
        val record = sessions[sessionId] ?: return
        val x = visibleRect.x.value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val y = visibleRect.y.value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val w = visibleRect.width.value.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        val h = visibleRect.height.value.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        var sizeExpanded = false
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            if (!record.isOpen) return@execute
            nativeBackend.setClientVisibleArea(record.docHandle, x, y, w, h)
            if (record.family == DocumentFamily.CALC) {
                val curWidth = record.sizeTwips.width.value
                val curHeight = record.sizeTwips.height.value
                val nearRightEdge = x.toLong() + w.toLong() >= (curWidth - w.toLong() / 2L).coerceAtLeast(0L)
                val nearBottomEdge = y.toLong() + h.toLong() >= (curHeight - h.toLong() / 2L).coerceAtLeast(0L)
                if (nearRightEdge || nearBottomEdge) {
                    // Without sc_print_twips_msgs, ScTabView::getRowColumnHeaders is the path that
                    // calls lcl_ExtendTiledDimension to grow MaxTiledCol/MaxTiledRow past ~20x50.
                    nativeBackend.getCommandValues(
                        record.docHandle,
                        "$VIEW_ROW_COLUMN_HEADERS_COMMAND?x=$x&y=$y&width=$w&height=$h",
                    )
                    sizeExpanded = partsReader.rereadDocumentSize(record)
                }
            }
        }
        if (sizeExpanded) {
            emitEvent(record.sizeOrPartsEvent(sessionId))
        }
    }

    override suspend fun renderTileToBitmap(
        sessionId: SessionId,
        key: TileKey,
        bitmap: Bitmap,
        isSpeculativePrefetch: Boolean,
    ): Result<Long> = renderTileToBitmap(
        sessionId = sessionId,
        key = key,
        bitmapProvider = { bitmap },
        isSpeculativePrefetch = isSpeculativePrefetch,
    ).map { it.second }

    override suspend fun renderTileToBitmap(
        sessionId: SessionId,
        key: TileKey,
        bitmapProvider: () -> Bitmap,
        isSpeculativePrefetch: Boolean,
    ): Result<Pair<Bitmap, Long>> = suspendRunCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        val priority = if (isSpeculativePrefetch) {
            LokCommandPriority.P2_BACKGROUND
        } else {
            LokCommandPriority.P1_UI_COMMAND
        }
        val waiting = if (isSpeculativePrefetch) LibreTrace.TILE_WAIT_PREFETCH else LibreTrace.TILE_WAIT_VISIBLE
        LibreTrace.asyncSection(waiting) {
            dispatcher.execute(
                priority = priority,
                tileTag = LokCommandDispatcher.TileTaskTag(sessionId, key),
            ) {
                // Allocate bitmap only at execution start so cancelled queued tiles allocate nothing (#53).
                val bitmap = bitmapProvider()
                // Before painting: a change made meanwhile may be missing from the tile.
                val paintedAt = invalidationSequence.get()
                val rendered = LibreTrace.section(LibreTrace.TILE_PAINT) {
                    nativeBackend.paintTileToBitmap(
                        docHandle = record.docHandle,
                        partIndex = key.partIndex,
                        editMode = record.slideViewMode.engineMode,
                        tilePosXTwips = key.tileTwipRect.x.value,
                        tilePosYTwips = key.tileTwipRect.y.value,
                        tileWidthTwips = key.tileTwipRect.width.value,
                        tileHeightTwips = key.tileTwipRect.height.value,
                        bitmap = bitmap,
                    )
                }
                check(rendered) { "Native bitmap tile rendering returned false for part=${key.partIndex}" }
                bitmap to paintedAt
            }
        }
    }

    override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: List<TwipRect>) {
        dispatcher.cancelPendingTiles(sessionId, keepZoomMilli, visibleBounds)
    }

    override fun promoteTile(sessionId: SessionId, key: TileKey) {
        dispatcher.promoteTile(LokCommandDispatcher.TileTaskTag(sessionId, key))
    }

    override suspend fun postUnoCommand(
        sessionId: SessionId,
        viewId: ViewId,
        command: UnoCommand,
        args: Map<String, UnoArgValue>,
        notifyWhenFinished: Boolean,
    ) {
        // The bundled engine has no .ui layout for dialogs/sidebar decks; never ask it for one.
        if (UnoCommandPolicy.opensUnbundledDialog(command, args)) return
        val record = editedByEngine(sessionId) ?: return
        if (initializedMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            when (command) {
                UnoCommand.COPY, UnoCommand.CUT -> clipboard.copyToSystemClipboard(sessionId, viewId, record)
                UnoCommand.PASTE, UnoCommand.PASTE_UNFORMATTED -> {
                    val paste = clipboard.takeFromSystemClipboard(sessionId, viewId, record, command) ?: return
                    execute(sessionId, viewId, record, paste.command, serializeUnoArgs(paste.args), notifyWhenFinished)
                    return
                }
                else -> Unit
            }
        }
        execute(sessionId, viewId, record, command, serializeUnoArgs(args), notifyWhenFinished)
    }

    private suspend fun execute(
        sessionId: SessionId,
        viewId: ViewId,
        record: LokSessionRecord,
        command: UnoCommand,
        argsJson: String,
        notifyWhenFinished: Boolean,
    ) {
        // Undo/Redo can bring back or remove a sheet/slide too; Writer's parts are its pages,
        // which its own size-change callback already covers.
        val refreshParts = initializedMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT &&
            when (UnoCommandPolicy.ruleOf(command).effect) {
                UnoEffect.EDIT_PARTS -> true
                UnoEffect.UNDO_REDO -> record.family != DocumentFamily.WRITER
                UnoEffect.EDIT, UnoEffect.NONE -> false
            }
        var change = PartsChange.NONE
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            nativeBackend.postUnoCommand(record.docHandle, command.command, argsJson, notifyWhenFinished)
            if (refreshParts) {
                change = partsReader.refreshNativeParts(record)
                // Comments name their sheet by position, which any of these commands may have changed.
                if (change != PartsChange.NONE && record.family == DocumentFamily.CALC) {
                    emitExistingComments(sessionId, record)
                }
            }
        }
        if (change != PartsChange.NONE) emitPartsChanged(sessionId, viewId, record, change)
        // Hiding, filtering and the like change sizes without always reporting it.
        if (!refreshParts && UnoCommandPolicy.ruleOf(command).effect == UnoEffect.EDIT) {
            scheduleGeometryRefresh(sessionId, record)
        }
    }

    /** Also repaints the whole part: for a changed part list only, never for a mere size change. */
    private fun emitPartsChanged(
        sessionId: SessionId,
        viewId: ViewId,
        record: LokSessionRecord,
        change: PartsChange = PartsChange.PARTS,
    ) {
        emitEvent(record.sizeOrPartsEvent(sessionId, viewId))
        emitEvent(
            LokCallbackEvent.InvalidateTiles(
                sessionId = sessionId,
                viewId = viewId,
                partIndex = if (change == PartsChange.VIEW) {
                    LokCallbackEvent.InvalidateTiles.ALL_PARTS
                } else {
                    record.currentPartIndex
                },
                dirtyRect = null,
                sequence = invalidationSequence.incrementAndGet(),
            ),
        )
    }

    /**
     * LibreOffice reports a changed sheet/slide/page count only as a document size change (paste of
     * slides, slide sorter drag, sheet copies, Writer page breaks). The callback thread must not wait
     * for the engine thread, so the count is checked there afterwards, once per burst of callbacks.
     */
    private fun schedulePartCountCheck(sessionId: SessionId, record: LokSessionRecord) {
        if (initializedMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT) return
        if (!record.partsRefreshQueued.compareAndSet(false, true)) return
        dispatcher.submit(LokCommandPriority.P0_REALTIME) {
            record.partsRefreshQueued.set(false)
            if (!record.isOpen) return@submit
            val change = runCatching { partsReader.refreshNativeParts(record, onlyIfCountChanged = true) }
                .getOrDefault(PartsChange.NONE)
            if (change != PartsChange.NONE) emitPartsChanged(sessionId, ViewId(0), record, change)
        }
    }

    /** Columns or rows were resized, hidden or moved: read the sizes once per burst of callbacks. */
    private fun scheduleGeometryRefresh(sessionId: SessionId, record: LokSessionRecord) {
        if (initializedMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT || record.family != DocumentFamily.CALC) return
        if (!record.geometryRefreshQueued.compareAndSet(false, true)) return
        dispatcher.submit(LokCommandPriority.P0_REALTIME) {
            record.geometryRefreshQueued.set(false)
            if (record.isOpen && partsReader.rereadSheetGeometry(record)) emitEvent(record.sizeOrPartsEvent(sessionId))
        }
    }

    /**
     * Comments already in the document: with LOK_FEATURE_NO_TILED_ANNOTATIONS the engine reports
     * only later changes through LOK_CALLBACK_COMMENT, so the list is asked for on opening.
     */
    private fun emitExistingComments(sessionId: SessionId, record: LokSessionRecord) {
        val payload = runCatching { nativeBackend.getCommandValues(record.docHandle, VIEW_ANNOTATIONS_COMMAND) }
            .getOrNull()
            ?: return
        val known = record.commentStore.currentComments()
        val comments = record.commentStore.applyPayload(payload) ?: return
        if (comments != known) {
            emitEvent(LokCallbackEvent.CommentsUpdated(sessionId, ViewId(0), comments))
        }
    }

    override suspend fun getCommandValues(
        sessionId: SessionId,
        command: String,
    ): Result<String> = suspendRunCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        val raw = dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            nativeBackend.getCommandValues(record.docHandle, command)
        }
        checkNotNull(raw) { "getCommandValues($command) unavailable in current runtime" }
    }

    override suspend fun styleNames(sessionId: SessionId): Result<Map<StyleFamily, List<String>>> =
        getCommandValues(sessionId, StyleNamesParser.COMMAND).mapCatching(StyleNamesParser::parse)

    override suspend fun trackedChanges(sessionId: SessionId): Result<List<TrackedChange>> = suspendRunCatching {
        val record = sessions[sessionId] ?: error("Session not found: ${sessionId.value}")
        dispatcher.execute(LokCommandPriority.P0_REALTIME) { readTrackedChanges(record) }
    }

    override suspend fun settleTrackedChange(
        sessionId: SessionId,
        changeId: Long,
        accept: Boolean,
    ): Result<Boolean> = suspendRunCatching {
        val record = editedByEngine(sessionId) ?: error("Session not found: ${sessionId.value}")
        val command = if (accept) UnoCommand.ACCEPT_TRACKED_CHANGE else UnoCommand.REJECT_TRACKED_CHANGE
        val args = serializeUnoArgs(mapOf(command.command.removePrefix(".uno:") to UnoArgValue.Int32(changeId.toInt())))
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            val exists = readTrackedChanges(record).any { it.id == changeId }
            (exists && record.settledChangeIds.add(changeId)).also { send ->
                if (send) nativeBackend.postUnoCommand(record.docHandle, command.command, args, false)
            }
        }
    }

    override suspend fun fillContentControl(
        sessionId: SessionId,
        control: ContentControl,
        input: ContentControlInput,
    ): Result<Boolean> = suspendRunCatching {
        val record = editedByEngine(sessionId) ?: error("Session not found: ${sessionId.value}")
        val args = LokJson.contentControlEvent(input)
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            (record.contentControl == control && control.accepts(input)).also { send ->
                if (send) nativeBackend.sendContentControlEvent(record.docHandle, args)
            }
        }
    }

    /** Engine thread only. */
    private fun readTrackedChanges(record: LokSessionRecord): List<TrackedChange> =
        nativeBackend.getCommandValues(record.docHandle, TrackedChangesParser.COMMAND)
            ?.let(TrackedChangesParser::parse)
            .orEmpty()

    /** The session if the engine holds its document; an `.odf` is changed only by [setFormulaMarkup]. */
    private fun editedByEngine(sessionId: SessionId): LokSessionRecord? =
        sessions[sessionId]?.takeIf { it.formula == null }

    override suspend fun postTouchEvent(
        sessionId: SessionId,
        viewId: ViewId,
        action: LokEngineGateway.TouchAction,
        xTwip: Twip,
        yTwip: Twip,
        clickCount: Int,
        modifiers: Int,
    ) {
        val record = editedByEngine(sessionId) ?: return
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
        val record = editedByEngine(sessionId) ?: return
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
        val record = editedByEngine(sessionId) ?: return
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
        val record = editedByEngine(sessionId) ?: return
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
        val record = editedByEngine(sessionId) ?: return
        val lokType = if (type == LokEngineGateway.KeyAction.PRESS) 0 else 1
        LibreTrace.asyncSection(LibreTrace.KEY_INPUT_WAIT) {
            dispatcher.execute(LokCommandPriority.P0_REALTIME, taskKind = "key") {
                nativeBackend.postKeyEvent(record.docHandle, lokType, charCode, keyCode)
            }
        }
    }

    /** Merges PRESS + RELEASE into a single engine-thread dispatch to halve key latency (G19, #51). */
    override suspend fun postKeyStroke(
        sessionId: SessionId,
        viewId: ViewId,
        charCode: Int,
        keyCode: Int,
    ) {
        val record = editedByEngine(sessionId) ?: return
        LibreTrace.asyncSection(LibreTrace.KEY_INPUT_WAIT) {
            dispatcher.execute(LokCommandPriority.P0_REALTIME, taskKind = "key_stroke") {
                nativeBackend.postKeyEvent(record.docHandle, 0, charCode, keyCode)
                nativeBackend.postKeyEvent(record.docHandle, 1, charCode, keyCode)
            }
        }
    }

    override suspend fun sendJsDialogAction(
        sessionId: SessionId,
        viewId: ViewId,
        dialogId: String,
        widgetId: String,
        action: String,
        data: String?,
        widgetType: String,
    ) {
        val windowId = dialogId.toLongOrNull() ?: 0L
        val argsJson = LokJson.dialogEvent(widgetId, action, data, widgetType)
        dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            // Read on the engine thread, where a session is never half-closed.
            val docHandle = sessions[sessionId]?.docHandle ?: 0L
            nativeBackend.sendDialogEvent(docHandle, windowId, argsJson)
        }
        // An autofilter popup hides rows.
        sessions[sessionId]?.let { scheduleGeometryRefresh(sessionId, it) }
    }

    override suspend fun saveWorkingCopy(
        sessionId: SessionId,
        exportFormatFilter: String?,
        targetPath: String?,
    ): Result<Unit> = documentSaver.save(sessionId, exportFormatFilter, targetPath, filterOptions = "", csvOptions = null)

    override suspend fun exportPdf(sessionId: SessionId, targetPath: String, options: PdfExportOptions): Result<Unit> =
        documentSaver.save(sessionId, "pdf", targetPath, LokJson.pdfExportOptions(options), csvOptions = null)

    override suspend fun exportCsv(sessionId: SessionId, targetPath: String, options: CsvExportOptions): Result<Unit> =
        documentSaver.save(sessionId, "csv", targetPath, filterOptions = "", csvOptions = options)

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
        // The page around a formula has a cursor, a context and a modified state of its own, none of
        // which say anything about the `.odf`.
        if (sessionId in formulaSessions && callbackType !in FORMULA_VIEW_CALLBACKS) return
        val record = sessions[sessionId]
        callbackRouter.route(sessionId, viewId, record, callbackType, payload)
        if (callbackType == LokCallbackType.DOCUMENT_SIZE_CHANGED && record != null) {
            schedulePartCountCheck(sessionId, record)
        }
        if (record != null && (callbackType == LokCallbackType.INVALIDATE_HEADER || callbackType == LokCallbackType.SET_PART)) {
            scheduleGeometryRefresh(sessionId, record)
        }
    }

    private fun serializeUnoArgs(args: Map<String, UnoArgValue>): String = LokJson.unoArgs(args)

    private companion object {
        val FORMULA_VIEW_CALLBACKS = setOf(LokCallbackType.INVALIDATE_TILES, LokCallbackType.DOCUMENT_SIZE_CHANGED)
        const val CALC_CELL_CURSOR_COMMAND = ".uno:CellCursor"
        const val VIEW_ROW_COLUMN_HEADERS_COMMAND = ".uno:ViewRowColumnHeaders"
        const val VIEW_ANNOTATIONS_COMMAND = ".uno:ViewAnnotations"

        /** `LOK_PARTMODE_SLIDES` and `LOK_PARTMODE_NOTES`, which differ from [SlideViewMode.engineMode]. */
        const val PART_MODE_SLIDES = 0
        const val PART_MODE_NOTES = 1
    }
}
