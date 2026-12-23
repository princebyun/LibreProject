package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.libreproject.core.designsystem.LibreFormDialog

/** Asks for the name of the template the document becomes; one with a password cannot become any. */
@Composable
internal fun SaveAsTemplateDialog(
    documentName: String,
    isDocumentEncrypted: Boolean,
    onConfirm: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(documentName.substringBeforeLast('.').take(MAX_NAME_CHARS)) }
    LibreFormDialog(
        title = stringResource(R.string.editor_template_dialog_title),
        confirmLabel = stringResource(R.string.editor_template_dialog_confirm),
        dismissLabel = stringResource(R.string.editor_dialog_cancel),
        confirmEnabled = name.isNotBlank() && !isDocumentEncrypted,
        onConfirm = { onConfirm(name.trim()) },
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(MAX_NAME_CHARS) },
            label = { Text(stringResource(R.string.editor_template_name)) },
            singleLine = true,
            enabled = !isDocumentEncrypted,
            isError = isDocumentEncrypted,
            supportingText = {
                Text(
                    stringResource(
                        if (isDocumentEncrypted) {
                            R.string.editor_error_template_encrypted
                        } else {
                            R.string.editor_template_hint
                        },
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private const val MAX_NAME_CHARS = 60
