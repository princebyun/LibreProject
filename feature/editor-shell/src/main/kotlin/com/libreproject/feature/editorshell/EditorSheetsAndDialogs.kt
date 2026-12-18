package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.jsdialog.JsDialogModalHost
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.BookmarkInsertDialog
import com.libreproject.feature.suite.HyperlinkInsertDialog
import com.libreproject.feature.suite.InsertTableDialog
import com.libreproject.feature.suite.SpecialCharacterDialog
import com.libreproject.feature.suite.calc.CalcFunctionWizardSheet
import java.io.File

/** Holds which editor dialogs and sheets are open; they outlive the slideshow, like the editor state. */
@Stable
internal class EditorDialogState {
    var showCalcFunctionWizard by mutableStateOf(false)
    var showEncryptDialog by mutableStateOf(false)
    var showSignatureSheet by mutableStateOf(false)
    var showMacroSandboxSheet by mutableStateOf(false)
    var showSaveAsSheet by mutableStateOf(false)
    var showLibreMenuSheet by mutableStateOf(false)

    // Native replacements for desktop dialogs (UnoDialogPolicy).
    var showInsertTableDialog by mutableStateOf(false)
    var showHyperlinkDialog by mutableStateOf(false)
    var showSpecialCharacterDialog by mutableStateOf(false)
    var showBookmarkDialog by mutableStateOf(false)
}

/** Function wizard, engine (JSDialog) modal, encryption, signature, macro sandbox, Save As and menu sheets. */
@Composable
internal fun EditorSheetsAndDialogs(
    uiState: EditorUiState,
    isCompact: Boolean,
    dialogs: EditorDialogState,
    onIntent: (EditorIntent) -> Unit,
    onSelectSaveAs: (ExportFormat) -> Unit = {},
    onSelectExport: (ExportFormat) -> Unit = {},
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
        HyperlinkInsertDialog(onExecuteUno = executeUno, onDismiss = { dialogs.showHyperlinkDialog = false })
    }
    if (dialogs.showSpecialCharacterDialog && canEdit) {
        SpecialCharacterDialog(onExecuteUno = executeUno, onDismiss = { dialogs.showSpecialCharacterDialog = false })
    }
    if (dialogs.showBookmarkDialog && canEdit) {
        BookmarkInsertDialog(onExecuteUno = executeUno, onDismiss = { dialogs.showBookmarkDialog = false })
    }
    val isOpenDocument = activeSession?.let {
        File(it.workingFilePath).extension.lowercase() in OdfFormats.OPEN_DOCUMENT_EXTENSIONS
    } ?: true

    if (dialogs.showCalcFunctionWizard && isCalc) {
        CalcFunctionWizardSheet(
            onSelectFunction = { spec ->
                onIntent(EditorIntent.InsertCalcFunctionTemplate(spec.name))
            },
            onDismiss = { dialogs.showCalcFunctionWizard = false },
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
        )
    }

    if (dialogs.showSignatureSheet) {
        DigitalSignatureSheet(
            securityState = uiState.securityState,
            isReadOnly = activeSession?.isReadOnly == true,
            onSignDocument = { signer ->
                onIntent(EditorIntent.SignDocumentWithX509(signer))
            },
            onDismiss = { dialogs.showSignatureSheet = false },
            isOpenDocument = isOpenDocument,
        )
    }

    if (dialogs.showMacroSandboxSheet) {
        MacroSandboxSheet(
            macros = uiState.detectedMacros,
            policy = uiState.macroPolicy,
            signatureState = uiState.securityState.signatureState,
            isReadOnly = uiState.session?.isReadOnly == true,
            onChangePolicy = { onIntent(EditorIntent.SetMacroPolicy(it)) },
            onApproveAndRun = { macro ->
                dialogs.showMacroSandboxSheet = false
                onIntent(EditorIntent.ApproveAndRunMacro(macro))
            },
            onDismiss = { dialogs.showMacroSandboxSheet = false },
        )
    }

    uiState.activeConflict?.let { conflict ->
        val family = uiState.session?.family
        val canCompare = family == DocumentFamily.WRITER || family == DocumentFamily.CALC
        SyncConflictDialog(
            conflict = conflict,
            canCompare = canCompare,
            onKeepMine = { onIntent(EditorIntent.ResolveConflictKeepMine) },
            onReloadOrigin = { onIntent(EditorIntent.ResolveConflictReloadOrigin) },
            onCompareNow = { onIntent(EditorIntent.ResolveConflictByCompare) },
            onDismiss = { onIntent(EditorIntent.DismissConflictDialog) },
        )
    }

    if (dialogs.showSaveAsSheet && activeSession != null) {
        SaveAsFormatSheet(
            family = activeSession.family,
            currentDisplayName = activeSession.displayName,
            isExporting = uiState.isExporting,
            onSelectSaveAs = onSelectSaveAs,
            onSelectExport = onSelectExport,
            onDismiss = { dialogs.showSaveAsSheet = false },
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
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                placeholder = { Text(text = stringResource(R.string.editor_password_hint)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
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
