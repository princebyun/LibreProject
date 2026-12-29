package com.libreproject.core.lok

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.LibreTrace
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.model.CsvExportEncoding
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.ViewId
import java.io.File

/**
 * Extracted working-copy save and PDF/CSV/format export helper for [DefaultLokEngineGateway] (#59).
 */
internal class LokDocumentSaver(
    private val dispatcher: LokCommandDispatcher,
    private val nativeBackend: LokNativeBackend,
    private val runtimeMode: () -> EngineRuntimeMode?,
    private val findRecord: (SessionId) -> LokSessionRecord?,
    private val redrawFormula: (SessionId, LokSessionRecord) -> Boolean,
    private val onFormulaRedrawn: (SessionId, ViewId, LokSessionRecord) -> Unit,
) {
    suspend fun save(
        sessionId: SessionId,
        exportFormatFilter: String?,
        targetPath: String?,
        filterOptions: String,
        csvOptions: CsvExportOptions?,
    ): Result<Unit> = suspendRunCatching {
        val record = findRecord(sessionId) ?: error("Session not found: ${sessionId.value}")
        val destination = targetPath ?: record.workingFilePath
        if (runtimeMode() == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE) {
            if (!exportFormatFilter.isNullOrBlank()) {
                throw UnsupportedOperationException("Export to $exportFormatFilter needs the full LibreOffice engine")
            }
            if (destination != record.workingFilePath) {
                File(record.workingFilePath).copyTo(File(destination), overwrite = true)
            }
            return@suspendRunCatching
        }

        val formula = record.formula
        if (formula != null) {
            if (exportFormatFilter.isNullOrBlank() || exportFormatFilter.equals("odf", ignoreCase = true)) {
                formula.writeTo(File(destination))
                return@suspendRunCatching
            }
            val redrawn = dispatcher.execute(
                priority = LokCommandPriority.P0_REALTIME,
                taskKind = "formula_redraw",
            ) { redrawFormula(sessionId, record) }
            if (redrawn) onFormulaRedrawn(sessionId, ViewId(0), record)
        }

        val workingFile = File(record.workingFilePath)
        val isInPlaceWorkingSave = targetPath == null ||
            File(targetPath).absoluteFile == workingFile.absoluteFile
        if (!isInPlaceWorkingSave) {
            val saved = saveNative(record, File(destination), exportFormatFilter.orEmpty(), filterOptions, csvOptions)
            if (!saved) throw engineSaveFailure("Failed to persist document working copy to $destination")
            return@suspendRunCatching
        }

        val ext = workingFile.extension.ifBlank { "tmp" }
        val stagingFile = File(workingFile.parentFile ?: File("."), ".save_${System.nanoTime()}.$ext")
        try {
            val saved = saveNative(record, stagingFile, exportFormatFilter.orEmpty(), filterOptions, csvOptions)
            if (!saved) throw engineSaveFailure("Failed to persist document working copy to ${workingFile.absolutePath}")
            check(stagingFile.isFile && stagingFile.length() > 0L) {
                "Engine saveAs did not produce a non-empty staging file at ${stagingFile.absolutePath}"
            }
            AtomicFiles.replaceAtomically(stagingFile, workingFile)
        } finally {
            if (stagingFile.exists()) {
                runCatching { stagingFile.delete() }
            }
        }
    }

    private suspend fun saveNative(
        record: LokSessionRecord,
        target: File,
        format: String,
        filterOptions: String,
        csvOptions: CsvExportOptions?,
    ): Boolean {
        val isExplicitCsv = format.equals("csv", ignoreCase = true)
        val ownText = record.delimitedText.takeIf { format.isBlank() }
        val effectiveCsvFormat = when {
            ownText != null -> ownText
            csvOptions != null -> csvOptions.toDelimitedTextFormat()
            isExplicitCsv -> record.delimitedText ?: NEW_CSV_DEFAULT_FORMAT
            else -> null
        }
        val saved = dispatcher.execute(
            priority = LokCommandPriority.P0_REALTIME,
            taskKind = if (format.isBlank()) "save" else "export_$format",
            stallThresholdMs = LokCommandDispatcher.HEAVY_OP_STALL_THRESHOLD_MS,
        ) {
            if (ownText != null && nativeBackend.getPartsCount(record.docHandle) > 1) {
                throw DelimitedTextMultipleSheetsException()
            }
            val requestedSheet = csvOptions?.sheetIndex
            val previousPart = if (requestedSheet != null) nativeBackend.getCurrentPart(record.docHandle) else -1
            val switchedSheet = requestedSheet != null &&
                requestedSheet >= 0 &&
                requestedSheet != previousPart &&
                requestedSheet < nativeBackend.getPartsCount(record.docHandle)
            if (switchedSheet) {
                nativeBackend.setPart(record.docHandle, requestedSheet!!)
            }
            try {
                LibreTrace.section(LibreTrace.DOCUMENT_SAVE) {
                    nativeBackend.saveAs(
                        record.docHandle,
                        target.path,
                        if (ownText != null) "csv" else format,
                        filterOptions,
                    )
                }
            } finally {
                if (switchedSheet && previousPart >= 0) {
                    nativeBackend.setPart(record.docHandle, previousPart)
                }
            }
        }
        if (saved && effectiveCsvFormat != null && target.isFile) {
            effectiveCsvFormat.applyTo(target)
        }
        return saved
    }

    private fun engineSaveFailure(fallback: String): LokEngineOperationException {
        val nativeMsg = nativeBackend.lastNativeError()?.takeIf { it.isNotBlank() }
        return LokEngineOperationException(nativeMsg ?: fallback)
    }

    private fun CsvExportOptions.toDelimitedTextFormat(): DelimitedTextFormat = DelimitedTextFormat(
        separator = separator.char,
        encoding = when (encoding) {
            CsvExportEncoding.UTF8_BOM, CsvExportEncoding.UTF8 -> DelimitedTextFormat.Encoding.UTF_8
            CsvExportEncoding.CP949 -> DelimitedTextFormat.Encoding.WINDOWS_949
        },
        hasBom = encoding == CsvExportEncoding.UTF8_BOM,
        usesCrLf = encoding == CsvExportEncoding.CP949,
    )

    private companion object {
        val NEW_CSV_DEFAULT_FORMAT = DelimitedTextFormat(
            separator = ',',
            encoding = DelimitedTextFormat.Encoding.UTF_8,
            hasBom = true,
            usesCrLf = false,
        )
    }
}
