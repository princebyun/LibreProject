package com.libreproject.feature.editorshell

import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.SharedFile
import com.libreproject.core.data.TemplateStore
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.PdfExportOptions
import kotlinx.coroutines.flow.update

/** Everything that writes the open document somewhere else, and leaves what is unsaved unsaved. */
internal class EditorCopies(
    private val host: EditorHost,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    private val templateStore: TemplateStore,
    private val commitPendingFormula: suspend () -> Boolean,
    private val checkpointEdits: suspend (DocumentSession) -> Result<Unit>,
    /** Runs a block with the open session once no other write goes on. */
    private val runExclusiveWrite: (block: suspend (DocumentSession) -> Unit) -> Unit,
) {
    private val uiState = host.uiState
    private val sideEffects = host.sideEffects

    /** What the user chose for the PDF whose target is being picked. */
    private var chosenPdfOptions: PdfExportOptions? = null

    /** What the user chose for the CSV copy whose target is being picked. */
    private var chosenCsvOptions: CsvExportOptions? = null

    fun forgetChoices() {
        chosenPdfOptions = null
        chosenCsvOptions = null
    }

    fun choosePdfOptions(options: PdfExportOptions) {
        chosenPdfOptions = options
    }

    fun chooseCsvOptions(options: CsvExportOptions) {
        chosenCsvOptions = options
    }

    fun export(format: ExportFormat, targetUri: DocumentUri) {
        val chosen = chosenPdfOptions
        chosenPdfOptions = null
        val chosenCsv = if (format == ExportFormat.CSV) chosenCsvOptions.also { chosenCsvOptions = null } else null
        if (format == ExportFormat.PDF && chosen == null) {
            // The app was restarted while the target was picked. The choice may have been a password,
            // so the document must not be written without asking again.
            host.emitError(R.string.editor_error_pdf_options_lost)
            return
        }
        runExclusiveWrite { activeSession ->
            if (!activeSession.isReadOnly && !commitPendingFormula()) return@runExclusiveWrite
            uiState.update { it.copy(isExporting = true) }
            workingCopyCoordinator.exportWorkingCopy(
                session = activeSession,
                targetUri = targetUri,
                formatFilter = format.lokFilterFormat,
                pdfOptions = chosen ?: PdfExportOptions(),
                csvOptions = chosenCsv,
            ).onSuccess {
                uiState.update { it.copy(isExporting = false) }
                sideEffects.trySend(EditorSideEffect.ShowExportedToast(format))
            }.onFailure { err ->
                uiState.update { it.copy(isExporting = false) }
                host.emitError(R.string.editor_error_export, err)
            }
        }
    }

    fun saveAsTemplate(name: String) {
        if (name.isBlank() || uiState.value.session?.family?.templateExtension == null) return
        runExclusiveWrite { activeSession ->
            // Neither the template nor the documents made from it would ask for the password.
            if (uiState.value.securityState.isPasswordEncrypted) {
                host.emitError(R.string.editor_error_template_encrypted)
                return@runExclusiveWrite
            }
            if (!activeSession.isReadOnly && !commitPendingFormula()) return@runExclusiveWrite
            uiState.update { it.copy(isExporting = true) }
            val saved = templateStore.addTemplate(name, activeSession.family) { target ->
                workingCopyCoordinator.writeTemplate(activeSession, target).getOrThrow()
            }
            uiState.update { it.copy(isExporting = false) }
            saved
                .onSuccess { sideEffects.trySend(EditorSideEffect.ShowTemplateSavedToast(it.displayName)) }
                .onFailure { host.emitError(R.string.editor_error_template, it) }
        }
    }

    fun sharePdf(options: PdfExportOptions) = share { session ->
        workingCopyCoordinator.prepareSharedPdf(session, options)
    }

    fun shareDocument() = share { session ->
        checkpointEdits(session).getOrThrow()
        workingCopyCoordinator.prepareSharedDocument(session)
    }

    private fun share(prepare: suspend (DocumentSession) -> Result<SharedFile>) {
        runExclusiveWrite { activeSession ->
            if (!activeSession.isReadOnly && !commitPendingFormula()) return@runExclusiveWrite
            uiState.update { it.copy(isExporting = true) }
            val prepared = suspendRunCatching { prepare(activeSession).getOrThrow() }
            uiState.update { it.copy(isExporting = false) }
            prepared
                .onSuccess { sideEffects.trySend(EditorSideEffect.ShareFile(it.file.path, it.needsPassword)) }
                .onFailure { host.emitError(R.string.editor_error_share, it) }
        }
    }
}
