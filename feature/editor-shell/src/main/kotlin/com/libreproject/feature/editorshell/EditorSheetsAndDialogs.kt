package com.libreproject.feature.editorshell

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.libreproject.core.jsdialog.JsDialogModalHost
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.calc.CalcFunctionWizardSheet

/** Holds which editor dialogs and sheets are open; they outlive the slideshow, like the editor state. */
@Stable
internal class EditorDialogState {
    var showCalcFunctionWizard by mutableStateOf(false)
    var showEncryptDialog by mutableStateOf(false)
    var showSignatureSheet by mutableStateOf(false)
    var showMacroSandboxSheet by mutableStateOf(false)
}

/** Function wizard, engine (JSDialog) modal, encryption, signature, macro sandbox and save-conflict dialogs. */
@Composable
internal fun EditorSheetsAndDialogs(
    uiState: EditorUiState,
    isCompact: Boolean,
    dialogs: EditorDialogState,
    onIntent: (EditorIntent) -> Unit,
) {
    val isCalc = uiState.session?.family == DocumentFamily.CALC

    if (dialogs.showCalcFunctionWizard && isCalc) {
        CalcFunctionWizardSheet(
            onSelectFunction = { spec ->
                onIntent(EditorIntent.InsertCalcFunctionTemplate(spec.name))
            },
            onOpenNativeFunctionDialog = {
                onIntent(EditorIntent.ExecuteUno(UnoCommand.CALC_FUNCTION_DIALOG))
            },
            onDismiss = { dialogs.showCalcFunctionWizard = false },
        )
    }

    uiState.activeModalJsDialog?.let { payload ->
        JsDialogModalHost(
            payload = payload,
            isCompact = isCompact,
            onWidgetAction = { dialogId, widgetId, action, data ->
                onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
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
        )
    }

    if (dialogs.showSignatureSheet) {
        DigitalSignatureSheet(
            securityState = uiState.securityState,
            isReadOnly = uiState.session?.isReadOnly == true,
            onSignDocument = { signer ->
                onIntent(EditorIntent.SignDocumentWithX509(signer))
            },
            onOpenNativeSignatureDialog = {
                dialogs.showSignatureSheet = false
                onIntent(EditorIntent.ExecuteUno(UnoCommand.SIGNATURE_DIALOG))
            },
            onDismiss = { dialogs.showSignatureSheet = false },
        )
    }

    if (dialogs.showMacroSandboxSheet) {
        MacroSandboxSheet(
            macros = uiState.detectedMacros,
            policy = uiState.macroPolicy,
            signatureState = uiState.securityState.signatureState,
            onChangePolicy = { onIntent(EditorIntent.SetMacroPolicy(it)) },
            onApproveAndRun = { macro ->
                dialogs.showMacroSandboxSheet = false
                onIntent(EditorIntent.ApproveAndRunMacro(macro))
            },
            onDismiss = { dialogs.showMacroSandboxSheet = false },
        )
    }

    uiState.activeConflict?.let { conflict ->
        SyncConflictDialog(
            conflict = conflict,
            onCompareNow = { onIntent(EditorIntent.ResolveConflictByCompare) },
            onDismiss = { onIntent(EditorIntent.DismissConflictDialog) },
        )
    }
}

@Composable
internal fun PasswordPromptDialog(
    isToModify: Boolean,
    wrongPassword: Boolean,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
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
            Button(onClick = { onSubmit(password) }) {
                Text(text = stringResource(R.string.editor_password_confirm))
            }
        },
    )
}
