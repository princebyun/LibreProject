package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.DocumentHeading
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.ReadingText
import com.libreproject.core.model.SessionId
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Handles print PDF spooling, format export (preserving ODF password sealing), reading the text and headings,
 * and comparison-file staging + cleanup for [WorkingCopyCoordinator].
 */
internal class WorkingCopyAuxiliaryExporter(
    private val originConnector: DocumentOriginConnector,
    private val lokEngineGateway: LokEngineGateway,
    private val sealingStore: SessionSealingStore,
) {
    /** Auxiliary staged files (compare docs, dropped images) per session, deleted when the session closes. */
    private val stagedCompareFiles = ConcurrentHashMap<String, MutableSet<File>>()

    suspend fun preparePrintablePdf(session: DocumentSession): Result<File> = suspendRunCatching {
        val printDir = File(originConnector.workingSessionsRootDir(), WorkingCopyCoordinator.PRINT_SPOOL_DIR)
            .apply { mkdirs() }
        val pdfFile = File(printDir, "print_${session.sessionId.value}_${System.nanoTime()}.pdf")
        val exported = lokEngineGateway.saveWorkingCopy(
            sessionId = session.sessionId,
            exportFormatFilter = "pdf",
            targetPath = pdfFile.absolutePath,
        )
        val previewOnly = session.runtimeMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE
        if (!previewOnly) exported.getOrThrow()
        val hasPdfHeader = pdfFile.exists() && pdfFile.length() >= 5L &&
            pdfFile.inputStream().use { s ->
                val hdr = ByteArray(5)
                s.read(hdr) == 5 && String(hdr, Charsets.US_ASCII) == "%PDF-"
            }
        if (!hasPdfHeader) {
            if (!previewOnly) {
                pdfFile.delete()
                error("The engine did not produce a PDF for printing")
            }
            writeMinimalValidPdf(pdfFile, session.displayName, session.parts.map { it.name })
        }
        pdfFile
    }

    suspend fun exportWorkingCopy(
        session: DocumentSession,
        targetUri: DocumentUri,
        formatFilter: String?,
        pdfOptions: PdfExportOptions,
        csvOptions: CsvExportOptions? = null,
    ): Result<Unit> = suspendRunCatching {
        val safeExt = formatFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "odt"
        val exportTemp = File(
            File(session.workingFilePath).parentFile,
            "export_${System.nanoTime()}.$safeExt",
        )
        try {
            // Once the engine starts writing exportTemp, wait for it to finish before deleting
            // exportTemp so cancellation never leaves a plaintext file written after cleanup (#45).
            withContext(NonCancellable) {
                when {
                    safeExt == "pdf" -> exportPdf(session, exportTemp, pdfOptions)
                    safeExt == "csv" && csvOptions != null -> lokEngineGateway.exportCsv(
                        sessionId = session.sessionId,
                        targetPath = exportTemp.absolutePath,
                        options = csvOptions,
                    ).getOrThrow()
                    else -> lokEngineGateway.saveWorkingCopy(
                        sessionId = session.sessionId,
                        exportFormatFilter = formatFilter,
                        targetPath = exportTemp.absolutePath,
                    ).getOrThrow()
                }
            }
            sealingStore.sealExportIfNeeded(session.sessionId, exportTemp, safeExt)
            // Never substitute the working copy: it has another format and may be sealed.
            if (!exportTemp.isFile || exportTemp.length() == 0L) {
                error("The engine did not produce the exported file")
            }
            originConnector.writeFromWorkingFile(exportTemp, targetUri).getOrThrow()
        } finally {
            exportTemp.delete()
        }
    }

    suspend fun writeTemplate(session: DocumentSession, target: File): Result<Unit> = suspendRunCatching {
        check(!sealingStore.isPasswordSealed(session.sessionId)) { "A template cannot keep the document's password" }
        val extension = requireNotNull(session.family.templateExtension) { "${session.family} has no templates" }
        // A save that has begun goes on when nobody waits for it: whoever owns the target could not clean up.
        withContext(NonCancellable) {
            lokEngineGateway.saveWorkingCopy(
                sessionId = session.sessionId,
                exportFormatFilter = extension,
                targetPath = target.absolutePath,
            ).getOrThrow()
        }
        if (!target.isFile || target.length() == 0L) error("The engine did not produce the template")
    }

    suspend fun readHeadings(session: DocumentSession): Result<List<DocumentHeading>> =
        readThroughCopy(session, OdtOutlineParser::read)

    suspend fun readText(session: DocumentSession): Result<ReadingText> =
        readThroughCopy(session) { OdtReadingParser.read(it) }

    /** Through a copy the engine writes: it has no command that lists the headings or paragraphs. */
    private suspend fun <T> readThroughCopy(session: DocumentSession, read: (File) -> T): Result<T> = suspendRunCatching {
        val copy = File(
            File(session.workingFilePath).parentFile,
            "${WorkingCopyCoordinator.OUTLINE_PREFIX}${System.nanoTime()}.odt",
        )
        // A save that has begun goes on when nobody waits for it, and would write the copy after its deletion.
        withContext(NonCancellable) {
            try {
                lokEngineGateway.saveWorkingCopy(
                    sessionId = session.sessionId,
                    exportFormatFilter = "odt",
                    targetPath = copy.absolutePath,
                ).getOrThrow()
                read(copy)
            } finally {
                copy.delete()
            }
        }
    }

    suspend fun prepareSharedPdf(session: DocumentSession, options: PdfExportOptions): Result<SharedFile> = suspendRunCatching {
        val target = ShareOutbox.newFile(originConnector, ExportFormat.PDF.suggestedFileName(session.displayName))
        try {
            exportPdf(session, target, options)
            SharedFile(target, needsPassword = options.password.isNotEmpty())
        } catch (failure: Throwable) {
            target.parentFile?.deleteRecursively()
            throw failure
        }
    }

    /** The working copy as it is on disk: it is sealed when the document has a password. */
    fun prepareSharedDocument(session: DocumentSession): SharedFile {
        val target = ShareOutbox.newFile(originConnector, session.displayName)
        AtomicFiles.copyFileAtomically(File(session.workingFilePath), target)
        return SharedFile(target, needsPassword = sealingStore.isPasswordSealed(session.sessionId))
    }

    private suspend fun exportPdf(session: DocumentSession, target: File, options: PdfExportOptions) {
        lokEngineGateway.exportPdf(session.sessionId, target.absolutePath, options).getOrThrow()
        if (!target.isFile || target.length() == 0L) error("The engine did not produce a PDF")
        if (options.password.isNotEmpty() && !isEncryptedPdf(target)) {
            target.delete()
            error("The engine did not encrypt the PDF")
        }
    }

    /** Whether the trailer at the end of [pdf] names an encryption dictionary. */
    private fun isEncryptedPdf(pdf: File): Boolean = RandomAccessFile(pdf, "r").use { file ->
        val tail = ByteArray(minOf(file.length(), PDF_TRAILER_MAX_BYTES).toInt())
        file.seek(file.length() - tail.size)
        file.readFully(tail)
        PDF_ENCRYPT_ENTRY.containsMatchIn(String(tail, Charsets.ISO_8859_1))
    }

    suspend fun stageComparisonFile(
        originUri: DocumentUri,
        sessionId: SessionId?,
    ): Result<StagedAuxiliaryFile> = suspendRunCatching {
        val metadata = originConnector.resolveMetadata(originUri).getOrThrow()
        val safeExt = OfficeFormats.resolveExtension(metadata.displayName, metadata.mimeType)
        val compareDir = File(originConnector.workingSessionsRootDir(), WorkingCopyCoordinator.COMPARE_CACHE_DIR)
            .apply { mkdirs() }
        val dest = File(compareDir, "compare_${UUID.randomUUID()}.$safeExt")
        originConnector.copyToWorkingFile(originUri, dest).getOrThrow()
        if (sessionId != null) {
            stagedCompareFiles.computeIfAbsent(sessionId.value) {
                Collections.newSetFromMap(ConcurrentHashMap())
            }.add(dest)
        }
        StagedAuxiliaryFile(
            displayName = metadata.displayName,
            localFilePath = dest.absolutePath,
        )
    }

    fun cleanupSessionAuxiliaryFiles(sessionId: SessionId) {
        stagedCompareFiles.remove(sessionId.value)?.forEach { staged ->
            runCatching { staged.delete() }
        }
        val printDir = File(originConnector.workingSessionsRootDir(), WorkingCopyCoordinator.PRINT_SPOOL_DIR)
        if (printDir.isDirectory) {
            val prefix = "print_${sessionId.value}_"
            printDir.listFiles().orEmpty()
                .filter { it.isFile && it.name.startsWith(prefix) }
                .forEach { runCatching { it.delete() } }
        }
    }

    private fun writeMinimalValidPdf(target: File, title: String, partNames: List<String>) {
        val safeTitle = title.replace("(", "[").replace(")", "]").replace("\\", "/")
        val bodyLines = buildString {
            append("BT /F1 16 Tf 54 760 Td ($safeTitle) Tj 0 -24 Td /F1 11 Tf ")
            val items = partNames.ifEmpty { listOf("Page 1") }.take(20)
            items.forEachIndexed { idx, name ->
                val clean = name.replace("(", "[").replace(")", "]").replace("\\", "/")
                append("(${idx + 1}. $clean) Tj 0 -16 Td ")
            }
            append("ET")
        }
        val streamBytes = bodyLines.toByteArray(Charsets.US_ASCII)
        val objs = listOf(
            "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n",
            "2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n",
            "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >> endobj\n",
            "4 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n",
            "5 0 obj << /Length ${streamBytes.size} >> stream\n$bodyLines\nendstream endobj\n",
        )
        val sb = StringBuilder("%PDF-1.4\n")
        val offsets = mutableListOf<Int>()
        for (obj in objs) {
            offsets += sb.length
            sb.append(obj)
        }
        val xrefStart = sb.length
        sb.append("xref\n0 ${objs.size + 1}\n0000000000 65535 f \n")
        for (off in offsets) {
            sb.append(String.format("%010d 00000 n \n", off))
        }
        sb.append("trailer << /Size ${objs.size + 1} /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")
        val bytes = sb.toString().toByteArray(Charsets.US_ASCII)
        AtomicFiles.writeAtomically(target) { fos -> fos.write(bytes) }
    }

    private companion object {
        /** Far more than the cross-reference data between the start of the trailer and the end of the file. */
        const val PDF_TRAILER_MAX_BYTES = 1024L * 1024L
        val PDF_ENCRYPT_ENTRY = Regex("""/Encrypt\s+\d+\s+\d+\s+R""")
    }
}
