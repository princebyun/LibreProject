package com.libreproject.feature.editorshell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.CsvExportEncoding
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.CsvExportSeparator
import com.libreproject.core.model.DocumentPart

/** Collects sheet, encoding, and delimiter before saving a CSV copy and explains what CSV omits. */
@Composable
internal fun CsvExportDialog(
    parts: List<DocumentPart>,
    currentPartIndex: Int,
    onConfirm: (CsvExportOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedSheet by remember(currentPartIndex) { mutableIntStateOf(currentPartIndex) }
    var encoding by remember { mutableStateOf(CsvExportEncoding.UTF8_BOM) }
    var separator by remember { mutableStateOf(CsvExportSeparator.COMMA) }

    LibreFormDialog(
        title = stringResource(R.string.editor_csv_dialog_title),
        confirmLabel = stringResource(R.string.editor_csv_txt_confirm),
        dismissLabel = stringResource(R.string.editor_dialog_cancel),
        onConfirm = {
            onConfirm(
                CsvExportOptions(
                    sheetIndex = selectedSheet.takeIf { parts.size > 1 },
                    encoding = encoding,
                    separator = separator,
                ),
            )
        },
        onDismiss = onDismiss,
    ) {
        Text(
            text = stringResource(R.string.editor_csv_dialog_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (parts.size > 1) {
            Text(
                text = stringResource(R.string.editor_csv_dialog_sheet),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                items(parts, key = { it.index }) { part ->
                    FilterChip(
                        selected = selectedSheet == part.index,
                        onClick = { selectedSheet = part.index },
                        label = { Text(part.name) },
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.editor_csv_dialog_encoding),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs)) {
            listOf(
                CsvExportEncoding.UTF8_BOM to R.string.editor_csv_encoding_utf8_bom,
                CsvExportEncoding.CP949 to R.string.editor_csv_encoding_cp949,
                CsvExportEncoding.UTF8 to R.string.editor_csv_encoding_utf8,
            ).forEach { (option, labelRes) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { encoding = option },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    RadioButton(selected = encoding == option, onClick = { encoding = option })
                    Text(text = stringResource(labelRes), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Text(
            text = stringResource(R.string.editor_csv_dialog_separator),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
            listOf(
                CsvExportSeparator.COMMA to R.string.editor_csv_sep_comma,
                CsvExportSeparator.SEMICOLON to R.string.editor_csv_sep_semicolon,
                CsvExportSeparator.TAB to R.string.editor_csv_sep_tab,
            ).forEach { (option, labelRes) ->
                FilterChip(
                    selected = separator == option,
                    onClick = { separator = option },
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }
    }
}

/** Warns what plain text omits before choosing where to save a `.txt` copy. */
@Composable
internal fun TxtExportDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    LibreFormDialog(
        title = stringResource(R.string.editor_txt_dialog_title),
        confirmLabel = stringResource(R.string.editor_csv_txt_confirm),
        dismissLabel = stringResource(R.string.editor_dialog_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    ) {
        Text(
            text = stringResource(R.string.editor_txt_dialog_warning),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
