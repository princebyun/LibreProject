package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibrePasswordField
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.jsdialog.JsDialogModalHost
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.BookmarkInsertDialog
import com.libreproject.feature.suite.HyperlinkInsertDialog
import com.libreproject.feature.suite.InsertTableDialog
import com.libreproject.feature.suite.SpecialCharacterDialog
import com.libreproject.feature.suite.calc.CalcFunctionWizardSheet
import com.libreproject.feature.suite.calc.CalcSortDialog
import com.libreproject.feature.suite.writer.PageSetupDialog
import java.io.File

/** Holds which editor dialogs and sheets are open; they outlive the slideshow, like the editor state. */
@Stable
internal class EditorDialogState {
    var showCalcFunctionWizard by mutableStateOf(false)
        private set

    /** Where the chosen function goes in the formula; `null` = its end (opened from the menu). */
    var functionWizardCursor: Int? = null
        private set

    var showEncryptDialog by mutableStateOf(false)
    var showRemovePasswordDialog by mutableStateOf(false)
    var showSignatureSheet by mutableStateOf(false)
    var pendingPkcs12Uri by mutableStateOf<DocumentUri?>(null)
    var pendingUnencryptedExport by mutableStateOf<Pair<ExportFormat, Boolean>?>(null)
    var showSaveAsSheet by mutableStateOf(false)
    var showRenameDialog by mutableStateOf(false)
    var showSaveAsTemplateDialog by mutableStateOf(false)

    /** What the PDF is for whose options are being chosen; `null` = the dialog is closed. */
    var pdfPurpose by mutableStateOf<PdfPurpose?>(null)
    var showLibreMenuSheet by mutableStateOf(false)

    // Native replacements for desktop dialogs (UnoCommandPolicy).
    var showInsertTableDialog by mutableStateOf(false)
    var showHyperlinkDialog by mutableStateOf(false)
    var showSpecialCharacterDialog by mutableStateOf(false)
    var showBookmarkDialog by mutableStateOf(false)
    var showCalcSortDialog by mutableStateOf(false)
    var showPageSetupDialog by mutableStateOf(false)
    var showShortcutHelp by mutableStateOf(false)
    var showCsvExportDialog by mutableStateOf(false)
    var showTxtExportDialog by mutableStateOf(false)

    fun openFunctionWizard(formulaCursor: Int? = null) {
        functionWizardCursor = formulaCursor
        showCalcFunctionWizard = true
    }

    fun closeFunctionWizard() {
        showCalcFunctionWizard = false
    }
}

/** Function wizard, engine (JSDialog) modal, encryption, signature, Save As and menu sheets. */
@Composable
internal fun EditorSheetsAndDialogs(
    uiState: EditorUiState,
    isCompact: Boolean,
    dialogs: EditorDialogState,
    onIntent: (EditorIntent) -> Unit,
    onSelectSaveAs: (ExportFormat) -> Unit = {},
    onSelectExport: (ExportFormat) -> Unit = {},
    onPickPdfTarget: () -> Unit = {},
    onPickPkcs12Certificate: () -> Unit = {},
    onPickKeyChainCertificate: () -> Unit = {},
    onMenuAction: (LibreMenuAction) -> Unit = {},
) {
    val activeSession = uiState.session
    val isCalc = activeSession?.family == DocumentFamily.CALC
    val executeUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit = { command, args ->
        onIntent(EditorIntent.ExecuteUno(command, args))
    }
    val canEdit = activeSession?.isReadOnly == false
    if (dialogs.showInsertTableDialog && canEdit) {
        InsertTableDialog(onExecuteUno = executeUno, onDismiss = { dialogs.showInsertTableDialog = false })
    }
    if (dialogs.showHyperlinkDialog && canEdit) {
        HyperlinkInsertDialog(
            onExecuteUno = executeUno,
            onDismiss = { dialogs.showHyperlinkDialog = false },
            hasTextSelection = uiState.selectionOverlay.hasTextSelection,
            // Writer keeps the selected words (and their formatting) when no text is given; the other
            // apps insert a link field in their place.
            linksSelection = activeSession.family == DocumentFamily.WRITER,
        )
    }
    if (dialogs.showSpecialCharacterDialog && canEdit) {
        SpecialCharacterDialog(onExecuteUno = executeUno, onDismiss = { dialogs.showSpecialCharacterDialog = false })
    }
    if (dialogs.showBookmarkDialog && canEdit) {
        BookmarkInsertDialog(onExecuteUno = executeUno, onDismiss = { dialogs.showBookmarkDialog = false })
    }
    if (dialogs.showPageSetupDialog && canEdit) {
        PageSetupDialog(
            currentLandscape = uiState.isPageLandscape,
            onExecuteUno = executeUno,
            onDismiss = { dialogs.showPageSetupDialog = false },
        )
    }
    if (dialogs.showCalcSortDialog && canEdit && isCalc) {
        CalcSortDialog(
            selectedAddress = uiState.calcState.activeAddressLabel,
            onExecuteUno = executeUno,
            onDismiss = { dialogs.showCalcSortDialog = false },
        )
    }
    val isOpenDocument = activeSession?.let {
        File(it.workingFilePath).extension.lowercase() in OdfFormats.OPEN_DOCUMENT_EXTENSIONS
    } ?: true

    if (dialogs.showCalcFunctionWizard && isCalc) {
        CalcFunctionWizardSheet(
            onSelectFunction = { spec ->
                onIntent(EditorIntent.InsertCalcFunctionTemplate(spec.name, dialogs.functionWizardCursor))
            },
            onDismiss = dialogs::closeFunctionWizard,
        )
    }

    uiState.activeModalJsDialog?.let { payload ->
        JsDialogModalHost(
            payload = payload,
            isCompact = isCompact,
            onWidgetAction = { dialogId, widgetId, widgetType, action, data ->
                onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data, widgetType))
            },
            onDismiss = { dialogId -> onIntent(EditorIntent.DismissJsDialog(dialogId)) },
        )
    }

    uiState.activePopupJsDialog?.let { popupPayload ->
        JsDialogModalHost(
            payload = popupPayload,
            isCompact = isCompact,
            onWidgetAction = { dialogId, widgetId, widgetType, action, data ->
                onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data, widgetType))
            },
            onDismiss = { dialogId -> onIntent(EditorIntent.DismissJsDialog(dialogId)) },
        )
    }

    if (dialogs.showEncryptDialog) {
        EncryptDocumentDialog(
            onConfirmPassword = { pw ->
                dialogs.showEncryptDialog = false
                onIntent(EditorIntent.SaveEncryptedCopy(pw))
            },
            onDismiss = { dialogs.showEncryptDialog = false },
            isOpenDocument = isOpenDocument,
            isAlreadyEncrypted = uiState.securityState.isPasswordEncrypted,
        )
    }

    if (dialogs.showRemovePasswordDialog) {
        RemovePasswordDialog(
            onConfirm = {
                dialogs.showRemovePasswordDialog = false
                onIntent(EditorIntent.RemovePasswordProtection)
            },
            onDismiss = { dialogs.showRemovePasswordDialog = false },
        )
    }

    dialogs.pendingPkcs12Uri?.let { certUri ->
        Pkcs12PasswordDialog(
            onConfirmPassword = { pw ->
                dialogs.pendingPkcs12Uri = null
                onIntent(EditorIntent.SignDocumentWithPkcs12(certUri, pw))
            },
            onDismiss = { dialogs.pendingPkcs12Uri = null },
        )
    }

    dialogs.pendingUnencryptedExport?.let { (format, isSaveAs) ->
        UnencryptedSaveAsConfirmDialog(
            format = format,
            onConfirm = {
                dialogs.pendingUnencryptedExport = null
                if (isSaveAs) {
                    when (format) {
                        ExportFormat.CSV -> dialogs.showCsvExportDialog = true
                        ExportFormat.TXT -> dialogs.showTxtExportDialog = true
                        else -> onSelectSaveAs(format)
                    }
                } else {
                    onSelectExport(format)
                }
            },
            onDismiss = { dialogs.pendingUnencryptedExport = null },
        )
    }

    val pdfPurpose = dialogs.pdfPurpose
    if (pdfPurpose != null && activeSession != null) {
        PdfExportDialog(
            purpose = pdfPurpose,
            pageCount = activeSession.knownPdfPageCount,
            isDocumentEncrypted = uiState.securityState.isPasswordEncrypted,
            onConfirm = { options ->
                dialogs.pdfPurpose = null
                when (pdfPurpose) {
                    PdfPurpose.SAVE -> {
                        onIntent(EditorIntent.ChoosePdfOptions(options))
                        onPickPdfTarget()
                    }
                    PdfPurpose.SHARE -> onIntent(EditorIntent.SharePdf(options))
                }
            },
            onDismiss = { dialogs.pdfPurpose = null },
        )
    }

    if (dialogs.showSignatureSheet) {
        DigitalSignatureSheet(
            securityState = uiState.securityState,
            isReadOnly = activeSession?.isReadOnly == true,
            onSignDocument = { signer ->
                dialogs.showSignatureSheet = false
                onIntent(EditorIntent.SignDocumentWithX509(signer))
            },
            onDismiss = { dialogs.showSignatureSheet = false },
            isOpenDocument = isOpenDocument,
            isSigning = uiState.isSigning,
            onPickPkcs12Certificate = {
                dialogs.showSignatureSheet = false
                onPickPkcs12Certificate()
            },
            onPickKeyChainCertificate = {
                dialogs.showSignatureSheet = false
                onPickKeyChainCertificate()
            },
        )
    }

    uiState.activeConflict?.let { conflict ->
        SyncConflictDialog(
            conflict = conflict,
            canCompare = uiState.session?.family?.supportsTrackedChanges == true,
            onKeepMine = { onIntent(EditorIntent.ResolveConflictKeepMine) },
            onReloadOrigin = { onIntent(EditorIntent.ResolveConflictReloadOrigin) },
            onCompareNow = { onIntent(EditorIntent.ResolveConflictByCompare) },
            onDismiss = { onIntent(EditorIntent.DismissConflictDialog) },
        )
    }

    if (dialogs.showSaveAsSheet && activeSession != null) {
        val encrypted = uiState.securityState.isPasswordEncrypted
        fun needsUnencryptedConfirm(format: ExportFormat): Boolean =
            encrypted &&
                format.extension.lowercase() !in OdfFormats.OPEN_DOCUMENT_EXTENSIONS &&
                format != ExportFormat.PDF
        SaveAsFormatSheet(
            family = activeSession.family,
            currentDisplayName = activeSession.displayName,
            isExporting = uiState.isExporting,
            isPasswordEncrypted = encrypted,
            onSelectSaveAs = { format ->
                if (needsUnencryptedConfirm(format)) {
                    dialogs.pendingUnencryptedExport = format to true
                } else {
                    when (format) {
                        ExportFormat.CSV -> dialogs.showCsvExportDialog = true
                        ExportFormat.TXT -> dialogs.showTxtExportDialog = true
                        else -> onSelectSaveAs(format)
                    }
                }
            },
            onSelectExport = { format ->
                if (needsUnencryptedConfirm(format)) {
                    dialogs.pendingUnencryptedExport = format to false
                } else {
                    onSelectExport(format)
                }
            },
            onDismiss = { dialogs.showSaveAsSheet = false },
        )
    }

    if (dialogs.showCsvExportDialog && activeSession != null) {
        CsvExportDialog(
            parts = activeSession.parts,
            currentPartIndex = activeSession.currentPartIndex,
            onConfirm = { options ->
                dialogs.showCsvExportDialog = false
                onIntent(EditorIntent.ChooseCsvOptions(options))
                onSelectExport(ExportFormat.CSV)
            },
            onDismiss = { dialogs.showCsvExportDialog = false },
        )
    }

    if (dialogs.showTxtExportDialog && activeSession != null) {
        TxtExportDialog(
            onConfirm = {
                dialogs.showTxtExportDialog = false
                onSelectExport(ExportFormat.TXT)
            },
            onDismiss = { dialogs.showTxtExportDialog = false },
        )
    }

    if (uiState.showPendingFormulaDiscardDialog) {
        AlertDialog(
            onDismissRequest = { onIntent(EditorIntent.DismissFormulaExitDialog) },
            title = { Text(stringResource(R.string.editor_formula_discard_title)) },
            text = { Text(stringResource(R.string.editor_formula_discard_message)) },
            confirmButton = {
                Button(onClick = { onIntent(EditorIntent.ConfirmApplyAndExitFormula) }) {
                    Text(stringResource(R.string.editor_formula_discard_apply))
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                    TextButton(onClick = { onIntent(EditorIntent.DiscardAndExitFormula) }) {
                        Text(stringResource(R.string.editor_formula_discard_drop))
                    }
                    TextButton(onClick = { onIntent(EditorIntent.DismissFormulaExitDialog) }) {
                        Text(stringResource(R.string.editor_formula_discard_keep))
                    }
                }
            },
        )
    }

    if (dialogs.showRenameDialog && activeSession != null) {
        RenameOpenDocumentDialog(
            displayName = activeSession.displayName,
            onRename = { newBaseName ->
                dialogs.showRenameDialog = false
                onIntent(EditorIntent.RenameDocument(newBaseName))
            },
            onDismiss = { dialogs.showRenameDialog = false },
        )
    }

    if (dialogs.showSaveAsTemplateDialog && activeSession != null) {
        SaveAsTemplateDialog(
            documentName = activeSession.displayName,
            isDocumentEncrypted = uiState.securityState.isPasswordEncrypted,
            onConfirm = { name ->
                dialogs.showSaveAsTemplateDialog = false
                onIntent(EditorIntent.SaveAsTemplate(name))
            },
            onDismiss = { dialogs.showSaveAsTemplateDialog = false },
        )
    }

    if (dialogs.showShortcutHelp && activeSession != null) {
        ShortcutHelpDialog(
            family = activeSession.family,
            isReadOnly = activeSession.isReadOnly,
            onDismiss = { dialogs.showShortcutHelp = false },
        )
    }

    uiState.readingView?.let { readingView ->
        ReadingViewDialog(
            state = readingView,
            onRetry = { onIntent(EditorIntent.OpenReadingView) },
            onDismiss = { onIntent(EditorIntent.CloseReadingView) },
        )
    }

    if (dialogs.showLibreMenuSheet && activeSession != null) {
        LibreMenuBottomSheet(
            family = activeSession.family,
            isReadOnly = activeSession.isReadOnly,
            isExporting = uiState.isExporting,
            isPrinting = uiState.isPrinting,
            onAction = onMenuAction,
            onDismiss = { dialogs.showLibreMenuSheet = false },
            isPasswordEncrypted = uiState.securityState.isPasswordEncrypted,
            isOriginRenameable = uiState.isOriginRenameable,
        )
    }
}

@Composable
private fun RenameOpenDocumentDialog(
    displayName: String,
    onRename: (newBaseName: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val currentBaseName = OfficeFormats.stripKnownOfficeExtension(displayName)
        .ifBlank { displayName.substringBeforeLast('.', displayName) }
    var baseName by rememberSaveable(displayName) { mutableStateOf(currentBaseName) }
    LibreFormDialog(
        title = stringResource(R.string.editor_rename_title),
        confirmLabel = stringResource(R.string.editor_rename_confirm),
        dismissLabel = stringResource(R.string.editor_dialog_cancel),
        confirmEnabled = baseName.isNotBlank() && baseName.trim() != currentBaseName,
        onConfirm = { onRename(baseName.trim()) },
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = baseName,
            onValueChange = { baseName = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun PasswordPromptDialog(
    isToModify: Boolean,
    wrongPassword: Boolean,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
    onOpenReadOnly: () -> Unit = {},
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                text = stringResource(
                    if (isToModify) R.string.editor_password_to_modify_title else R.string.editor_password_title,
                ),
            )
        },
        text = {
            LibrePasswordField(
                value = password,
                onValueChange = { password = it },
                placeholder = { Text(text = stringResource(R.string.editor_password_hint)) },
                isError = wrongPassword,
                supportingText = if (wrongPassword) {
                    { Text(text = stringResource(R.string.editor_password_wrong)) }
                } else {
                    null
                },
            )
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(password) },
                enabled = password.isNotEmpty(),
            ) {
                Text(text = stringResource(R.string.editor_password_confirm))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                if (isToModify) {
                    TextButton(onClick = onOpenReadOnly) {
                        Text(text = stringResource(R.string.editor_password_open_read_only))
                    }
                }
                TextButton(onClick = onCancel) {
                    Text(text = stringResource(R.string.editor_dialog_cancel))
                }
            }
        },
    )
}
