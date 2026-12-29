package com.libreproject.core.lok.testing

import com.libreproject.core.lok.DelimitedTextMultipleSheetsException
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared realistic fake [LokEngineGateway] for cross-module data-loss regression tests (G2).
 * Enforces real gateway invariants: commands or saves against closed sessions fail, CSV sessions
 * reject multi-sheet saves, and exported files are written cleanly.
 */
class FakeLokEngineGateway(
    var family: DocumentFamily = DocumentFamily.WRITER,
    var runtimeMode: EngineRuntimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT,
    var isDelimitedText: Boolean = false,
    var initialParts: List<DocumentPart> = listOf(DocumentPart(0, "Page 1", "h0")),
) : LokEngineGateway {

    val eventsFlow = MutableSharedFlow<LokCallbackEvent>(extraBufferCapacity = 64)
    override val events: Flow<LokCallbackEvent> = eventsFlow

    private val openWorkingPaths = ConcurrentHashMap<SessionId, String>()
    private val openPartsCount = ConcurrentHashMap<SessionId, Int>()

    data class KeyEventCall(val type: LokEngineGateway.KeyAction, val charCode: Int, val keyCode: Int)

    val unoCalls = mutableListOf<Pair<UnoCommand, Map<String, UnoArgValue>>>()
    val keyEvents = mutableListOf<KeyEventCall>()
    val savedFiles = mutableListOf<String>()
    val closedSessions = mutableListOf<SessionId>()
    var lastCsvOptions: CsvExportOptions? = null
    var lastPdfOptions: PdfExportOptions? = null
    var onWriteWorkingCopy: ((File) -> Unit)? = null
    var exportPayload: String = "EXPORTED"

    fun setSheetCount(sessionId: SessionId, count: Int) {
        openPartsCount[sessionId] = count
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
        openWorkingPaths[sessionId] = workingFilePath
        openPartsCount[sessionId] = initialParts.size
        DocumentSession(
            sessionId = sessionId,
            primaryViewId = ViewId(0),
            originUri = DocumentUri(originUriRaw),
            workingFilePath = workingFilePath,
            displayName = displayName,
            mimeType = mimeType,
            family = family,
            pageOrPartCount = initialParts.size,
            currentPartIndex = 0,
            parts = initialParts,
            documentSizeTwips = TwipRect.A4_PAGE,
            isReadOnly = readOnly,
            isModified = false,
            signatureState = SignatureState.NONE,
            runtimeMode = runtimeMode,
            isDelimitedText = isDelimitedText,
        )
    }

    override suspend fun closeSession(sessionId: SessionId) {
        openWorkingPaths.remove(sessionId)
        openPartsCount.remove(sessionId)
        closedSessions += sessionId
    }

    override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> = runCatching {
        requireOpen(sessionId)
    }

    override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: List<TwipRect>) = Unit

    override suspend fun postUnoCommand(
        sessionId: SessionId,
        viewId: ViewId,
        command: UnoCommand,
        args: Map<String, UnoArgValue>,
        notifyWhenFinished: Boolean,
    ) {
        requireOpen(sessionId)
        unoCalls += command to args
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
        requireOpen(sessionId)
    }

    override suspend fun postImeExtTextInput(
        sessionId: SessionId,
        viewId: ViewId,
        phase: LokEngineGateway.ImeCompositionPhase,
        text: String,
    ) {
        requireOpen(sessionId)
    }

    override suspend fun postKeyEvent(
        sessionId: SessionId,
        viewId: ViewId,
        type: LokEngineGateway.KeyAction,
        charCode: Int,
        keyCode: Int,
    ) {
        requireOpen(sessionId)
        keyEvents += KeyEventCall(type, charCode, keyCode)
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
        requireOpen(sessionId)
    }

    override suspend fun exportPdf(
        sessionId: SessionId,
        targetPath: String,
        options: PdfExportOptions,
    ): Result<Unit> {
        lastPdfOptions = options
        return saveWorkingCopy(sessionId, exportFormatFilter = "pdf", targetPath = targetPath)
    }

    override suspend fun exportCsv(
        sessionId: SessionId,
        targetPath: String,
        options: CsvExportOptions,
    ): Result<Unit> {
        lastCsvOptions = options
        return saveWorkingCopy(sessionId, exportFormatFilter = "csv", targetPath = targetPath)
    }

    override suspend fun saveWorkingCopy(
        sessionId: SessionId,
        exportFormatFilter: String?,
        targetPath: String?,
    ): Result<Unit> = runCatching {
        val workingPath = requireOpen(sessionId)
        val isInPlaceCsv = isDelimitedText && exportFormatFilter.isNullOrBlank()
        if (isInPlaceCsv && (openPartsCount[sessionId] ?: 1) > 1) {
            throw DelimitedTextMultipleSheetsException()
        }
        val dest = File(targetPath ?: workingPath)
        savedFiles += dest.absolutePath
        if (exportFormatFilter == null) {
            if (targetPath != null && File(targetPath).canonicalPath != File(workingPath).canonicalPath) {
                File(workingPath).copyTo(dest, overwrite = true)
            }
            onWriteWorkingCopy?.invoke(dest)
        } else if (exportFormatFilter.equals("pdf", ignoreCase = true)) {
            dest.writeText("%PDF-1.7\n%%EOF\n")
        } else {
            dest.writeText(exportPayload)
        }
    }

    override suspend fun trimNativeMemory(level: Int) = Unit

    private fun requireOpen(sessionId: SessionId): String =
        openWorkingPaths[sessionId] ?: throw IllegalStateException("Session is closed: ${sessionId.value}")
}
