package com.libreproject.feature.basestudio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.data.CsvContent
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbTableData

private const val PREVIEW_ROWS = 3

/** Asks where the records of [content] go. [activeTable] is the table they can be added to. */
@Composable
internal fun BaseCsvImportDialog(
    content: CsvContent,
    activeTable: OdbTableData?,
    tableNames: List<String>,
    onConfirm: (CsvImportTarget, hasHeader: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var hasHeader by remember(content) { mutableStateOf(content.records.size > 1) }
    var intoNewTable by remember(content) { mutableStateOf(true) }
    var newName by remember(content) {
        val wanted = sanitizeSqlIdentifier(content.name).ifEmpty { "CSV" }
        mutableStateOf(uniqueName(wanted) { name -> tableNames.any { it.equals(name, ignoreCase = true) } })
    }
    val cleanName = sanitizeSqlIdentifier(newName)
    val isNameTaken = tableNames.any { it.equals(cleanName, ignoreCase = true) }
    val rows = csvDataRows(content, hasHeader)

    LibreFormDialog(
        title = stringResource(R.string.base_csv_import),
        confirmLabel = stringResource(R.string.base_csv_import_confirm),
        dismissLabel = stringResource(R.string.base_dialog_cancel),
        confirmEnabled = if (intoNewTable) cleanName.isNotEmpty() && !isNameTaken else rows.isNotEmpty(),
        onConfirm = {
            val target = if (intoNewTable || activeTable == null) {
                CsvImportTarget.NewTable(cleanName)
            } else {
                CsvImportTarget.ExistingTable(activeTable.name)
            }
            onConfirm(target, hasHeader)
        },
        onDismiss = onDismiss,
    ) {
        Text(
            text = stringResource(R.string.base_csv_import_summary, content.name, rows.size),
            style = MaterialTheme.typography.bodyMedium,
        )
        Column {
            rows.take(PREVIEW_ROWS).forEach { row ->
                Text(
                    text = row.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = hasHeader, role = Role.Switch, onValueChange = { hasHeader = it }),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Text(stringResource(R.string.base_csv_has_header), modifier = Modifier.weight(1f))
            Switch(checked = hasHeader, onCheckedChange = null)
        }
        TargetOption(
            label = stringResource(R.string.base_csv_into_new_table),
            isSelected = intoNewTable,
            onSelect = { intoNewTable = true },
        )
        if (activeTable != null) {
            TargetOption(
                label = stringResource(R.string.base_csv_into_table, activeTable.name),
                isSelected = !intoNewTable,
                onSelect = { intoNewTable = false },
            )
        }
        if (intoNewTable || activeTable == null) {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text(stringResource(R.string.base_csv_table_name)) },
                isError = isNameTaken,
                supportingText = if (isNameTaken) {
                    { Text(stringResource(R.string.base_error_table_exists, cleanName)) }
                } else {
                    null
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            val ignored = csvIgnoredColumnCount(content, hasHeader, activeTable)
            val matching = stringResource(R.string.base_csv_matching)
            Text(
                text = if (ignored > 0) {
                    matching + "\n" + stringResource(R.string.base_csv_ignored_columns, ignored)
                } else {
                    matching
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TargetOption(label: String, isSelected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = isSelected, onClick = null)
        Text(label, modifier = Modifier.weight(1f))
    }
}

@Preview
@Composable
private fun BaseCsvImportDialogPreview() {
    LibreTheme {
        BaseCsvImportDialog(
            content = CsvContent("orders", listOf(listOf("ID", "NAME"), listOf("1", "Pen"), listOf("2", "Paper"))),
            activeTable = OdbTableData("ITEMS", listOf(OdbColumnSpec("ID")), emptyList()),
            tableNames = listOf("ITEMS"),
            onConfirm = { _, _ -> },
            onDismiss = {},
        )
    }
}
