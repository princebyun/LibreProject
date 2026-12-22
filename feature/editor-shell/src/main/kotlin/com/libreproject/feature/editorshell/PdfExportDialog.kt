package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.PdfImageQuality
import com.libreproject.core.model.normalizePdfPageRange

/** What happens with the PDF once its options are chosen. */
internal enum class PdfPurpose { SAVE, SHARE }

/** Pages the document prints on, where they are known: a sheet or a formula says nothing about them. */
internal val DocumentSession.knownPdfPageCount: Int?
    get() = when (family) {
        DocumentFamily.WRITER, DocumentFamily.IMPRESS, DocumentFamily.DRAW -> pageOrPartCount.takeIf { it > 0 }
        else -> null
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PdfExportDialog(
    purpose: PdfPurpose,
    pageCount: Int?,
    isDocumentEncrypted: Boolean,
    onConfirm: (PdfExportOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    var pages by remember { mutableStateOf("") }
    var quality by remember { mutableStateOf(PdfImageQuality.STANDARD) }
    var isArchive by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    val pageRange = normalizePdfPageRange(pages, pageCount)

    LibreFormDialog(
        title = stringResource(if (purpose == PdfPurpose.SAVE) R.string.editor_pdf_title_save else R.string.editor_pdf_title_share),
        confirmLabel = stringResource(if (purpose == PdfPurpose.SAVE) R.string.editor_pdf_confirm_save else R.string.editor_pdf_confirm_share),
        dismissLabel = stringResource(R.string.editor_dialog_cancel),
        confirmEnabled = pageRange != null,
        onConfirm = {
            pageRange?.let { onConfirm(PdfExportOptions(it, quality, isArchive, if (isArchive) "" else password)) }
        },
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = pages,
            onValueChange = { pages = it },
            label = { Text(stringResource(R.string.editor_pdf_pages)) },
            placeholder = { Text(stringResource(R.string.editor_pdf_pages_hint)) },
            isError = pageRange == null,
            supportingText = {
                Text(
                    when {
                        pageRange == null && pageCount != null -> stringResource(R.string.editor_pdf_pages_invalid_count, pageCount)
                        pageRange == null -> stringResource(R.string.editor_pdf_pages_invalid)
                        else -> stringResource(R.string.editor_pdf_pages_all)
                    },
                )
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.editor_pdf_quality), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
            PdfImageQuality.entries.forEach { option ->
                FilterChip(
                    selected = quality == option,
                    onClick = { quality = option },
                    label = { Text(stringResource(option.labelRes)) },
                )
            }
        }
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            enabled = !isArchive,
            label = { Text(stringResource(R.string.editor_pdf_password)) },
            supportingText = when {
                isArchive -> R.string.editor_pdf_password_archive
                isDocumentEncrypted && password.isEmpty() -> R.string.editor_pdf_password_document_encrypted
                else -> null
            }?.let { res -> { Text(stringResource(res)) } },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = isArchive, role = Role.Checkbox, onValueChange = { isArchive = it }),
        ) {
            Checkbox(checked = isArchive, onCheckedChange = null)
            Text(
                stringResource(R.string.editor_pdf_archive),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private val PdfImageQuality.labelRes: Int
    get() = when (this) {
        PdfImageQuality.SMALL -> R.string.editor_pdf_quality_small
        PdfImageQuality.STANDARD -> R.string.editor_pdf_quality_standard
        PdfImageQuality.ORIGINAL -> R.string.editor_pdf_quality_original
    }

@Preview
@Composable
private fun PdfExportDialogPreview() {
    LibreTheme {
        PdfExportDialog(PdfPurpose.SAVE, pageCount = 12, isDocumentEncrypted = true, onConfirm = {}, onDismiss = {})
    }
}
