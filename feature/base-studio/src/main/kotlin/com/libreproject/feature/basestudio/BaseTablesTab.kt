package com.libreproject.feature.basestudio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbTableData

@Composable
internal fun BaseTablesTab(
    state: BaseStudioUiState.Loaded,
    onIntent: (BaseStudioIntent) -> Unit,
    csvPickers: BaseCsvPickers,
) {
    val activeTable = state.activeTable
    var showCreateTableDialog by remember { mutableStateOf(false) }
    var editingRowIndex by remember { mutableStateOf<Int?>(null) }
    var showAddRowDialog by remember { mutableStateOf(false) }
    var deletingRow by remember { mutableStateOf<PendingRowDeletion?>(null) }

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
            text = stringResource(
                if ("Desktop" in state.document.summary.databaseEngine) {
                    R.string.base_engine_desktop_preserved
                } else {
                    R.string.base_engine_app
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (state.document.hasDesktopEmbeddedDatabase) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.base_desktop_embedded_banner),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(LibreSpacing.sm),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs, Alignment.End),
        ) {
            CsvMenuButton(activeTable = activeTable, csvPickers = csvPickers)
            if (activeTable != null) {
                Button(onClick = { showAddRowDialog = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.base_add_row), modifier = Modifier.padding(start = LibreSpacing.xxs))
                }
            }
        }

        if (activeTable != null) {
            val hScroll = rememberScrollState()
            OutlinedCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    OdbGridHeader(
                        labels = activeTable.columns.map { if (it.isPrimaryKey) "${it.name} (PK)" else it.name },
                        scroll = hScroll,
                        actionWidth = ODB_GRID_ACTION_WIDTH,
                    )
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(activeTable.rows) { rowIdx, row ->
                            OdbGridRow(
                                cells = row,
                                columnCount = activeTable.columns.size,
                                scroll = hScroll,
                                modifier = Modifier.clickable { editingRowIndex = rowIdx },
                                action = {
                                    IconButton(
                                        onClick = { deletingRow = PendingRowDeletion(activeTable.name, rowIdx, row) },
                                        modifier = Modifier.size(ODB_GRID_ACTION_WIDTH),
                                    ) {
                                        Icon(
                                            Icons.Outlined.Delete,
                                            contentDescription = stringResource(R.string.base_delete_row),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                },
                            )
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

    deletingRow?.let { pending ->
        AlertDialog(
            onDismissRequest = { deletingRow = null },
            title = { Text(stringResource(R.string.base_delete_row)) },
            text = {
                Text(
                    text = stringResource(R.string.base_delete_row_confirm, pending.row.joinToString(" · ")),
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deletingRow = null
                        val rows = state.document.tables.firstOrNull { it.name == pending.tableName }?.rows
                        if (rows?.getOrNull(pending.rowIndex) == pending.row) {
                            onIntent(BaseStudioIntent.DeleteTableRow(pending.tableName, pending.rowIndex))
                        }
                    },
                ) { Text(stringResource(R.string.base_delete_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingRow = null }) { Text(stringResource(R.string.base_dialog_cancel)) }
            },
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
private fun CsvMenuButton(activeTable: OdbTableData?, csvPickers: BaseCsvPickers) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { isOpen = true }) { Text(stringResource(R.string.base_csv_menu)) }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.base_csv_import)) },
                onClick = {
                    isOpen = false
                    csvPickers.pickSource()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.base_csv_export)) },
                enabled = activeTable != null,
                onClick = {
                    isOpen = false
                    activeTable?.let { csvPickers.pickTarget(it.name) }
                },
            )
        }
    }
}

@Composable
private fun CreateTableDialog(
    onConfirm: (String, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var tableName by remember { mutableStateOf("") }
    var columnsRaw by remember { mutableStateOf("ID, NAME, VALUE") }
    LibreFormDialog(
        title = stringResource(R.string.base_create_table_title),
        confirmLabel = stringResource(R.string.base_dialog_confirm),
        dismissLabel = stringResource(R.string.base_dialog_cancel),
        confirmEnabled = tableName.isNotBlank() && columnsRaw.isNotBlank(),
        onConfirm = {
            onConfirm(tableName, columnsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() })
        },
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = tableName,
            onValueChange = { tableName = it },
            placeholder = { Text(stringResource(R.string.base_table_name_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = columnsRaw,
            onValueChange = { columnsRaw = it },
            placeholder = { Text(stringResource(R.string.base_table_columns_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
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
    LibreFormDialog(
        title = title,
        confirmLabel = stringResource(R.string.base_dialog_confirm),
        dismissLabel = stringResource(R.string.base_dialog_cancel),
        onConfirm = { onConfirm(values.toList()) },
        onDismiss = onDismiss,
    ) {
        columns.forEachIndexed { idx, col ->
            OutlinedTextField(
                value = values.getOrElse(idx) { "" },
                onValueChange = { if (idx < values.size) values[idx] = it },
                label = { Text(col.name) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The row the user asked to delete, with what it held then: the index alone could mean another row by now. */
private data class PendingRowDeletion(val tableName: String, val rowIndex: Int, val row: List<String>)
