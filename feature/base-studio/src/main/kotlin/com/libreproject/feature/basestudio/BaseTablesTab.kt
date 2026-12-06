package com.libreproject.feature.basestudio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.OdbColumnSpec

@Composable
internal fun BaseTablesTab(
    state: BaseStudioUiState.Loaded,
    onIntent: (BaseStudioIntent) -> Unit,
) {
    val activeTable = state.activeTable
    var showCreateTableDialog by remember { mutableStateOf(false) }
    var editingRowIndex by remember { mutableStateOf<Int?>(null) }
    var showAddRowDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.weight(1f),
            ) {
                items(state.document.tables, key = { it.name }) { table ->
                    FilterChip(
                        selected = table.name == activeTable?.name,
                        onClick = { onIntent(BaseStudioIntent.SelectTable(table.name)) },
                        label = { Text(stringResource(R.string.base_table_chip, table.name, table.rows.size)) },
                    )
                }
            }
            FilledTonalButton(onClick = { showCreateTableDialog = true }) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.base_new_table), modifier = Modifier.padding(start = LibreSpacing.xxs))
            }
        }

        Text(
            text = stringResource(R.string.base_engine_label, state.document.summary.databaseEngine),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (activeTable != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(onClick = { showAddRowDialog = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.base_add_row), modifier = Modifier.padding(start = LibreSpacing.xxs))
                }
            }

            val hScroll = rememberScrollState()
            OutlinedCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Grid Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .horizontalScroll(hScroll)
                            .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        activeTable.columns.forEach { col ->
                            Text(
                                text = if (col.isPrimaryKey) "${col.name} (PK)" else col.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(120.dp),
                            )
                        }
                    }
                    HorizontalDivider()
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(activeTable.rows) { rowIdx, row ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { editingRowIndex = rowIdx }
                                    .horizontalScroll(hScroll)
                                    .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                activeTable.columns.forEachIndexed { colIdx, _ ->
                                    Text(
                                        text = row.getOrElse(colIdx) { "" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.width(120.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { onIntent(BaseStudioIntent.DeleteTableRow(activeTable.name, rowIdx)) },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.Delete,
                                        contentDescription = stringResource(R.string.base_delete_row),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    if (showCreateTableDialog) {
        CreateTableDialog(
            onConfirm = { name, cols ->
                showCreateTableDialog = false
                onIntent(BaseStudioIntent.CreateTable(name, cols))
            },
            onDismiss = { showCreateTableDialog = false },
        )
    }

    if (showAddRowDialog && activeTable != null) {
        EditRecordDialog(
            title = stringResource(R.string.base_add_row_title),
            columns = activeTable.columns,
            initialValues = List(activeTable.columns.size) { "" },
            onConfirm = { values ->
                showAddRowDialog = false
                onIntent(BaseStudioIntent.AddTableRow(activeTable.name, values))
            },
            onDismiss = { showAddRowDialog = false },
        )
    }

    val editIdx = editingRowIndex
    if (editIdx != null && activeTable != null && editIdx in activeTable.rows.indices) {
        EditRecordDialog(
            title = stringResource(R.string.base_edit_row_title),
            columns = activeTable.columns,
            initialValues = activeTable.rows[editIdx],
            onConfirm = { values ->
                editingRowIndex = null
                onIntent(BaseStudioIntent.UpdateTableRow(activeTable.name, editIdx, values))
            },
            onDismiss = { editingRowIndex = null },
        )
    }
}

@Composable
private fun CreateTableDialog(
    onConfirm: (String, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var tableName by remember { mutableStateOf("") }
    var columnsRaw by remember { mutableStateOf("ID, NAME, VALUE") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.base_create_table_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                OutlinedTextField(
                    value = tableName,
                    onValueChange = { tableName = it },
                    placeholder = { Text(stringResource(R.string.base_table_name_hint)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = columnsRaw,
                    onValueChange = { columnsRaw = it },
                    placeholder = { Text(stringResource(R.string.base_table_columns_hint)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cols = columnsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    onConfirm(tableName, cols)
                },
                enabled = tableName.isNotBlank() && columnsRaw.isNotBlank(),
            ) { Text(stringResource(R.string.base_dialog_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.base_dialog_cancel)) }
        },
    )
}

@Composable
private fun EditRecordDialog(
    title: String,
    columns: List<OdbColumnSpec>,
    initialValues: List<String>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val values = remember(columns, initialValues) {
        mutableStateListOf<String>().apply {
            columns.indices.forEach { idx -> add(initialValues.getOrElse(idx) { "" }) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                columns.forEachIndexed { idx, col ->
                    OutlinedTextField(
                        value = values.getOrElse(idx) { "" },
                        onValueChange = { if (idx < values.size) values[idx] = it },
                        label = { Text(col.name) },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(values.toList()) }) {
                Text(stringResource(R.string.base_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.base_dialog_cancel)) }
        },
    )
}
