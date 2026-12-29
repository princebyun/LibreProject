package com.libreproject.feature.basestudio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.OdbSavedQuery

@Composable
internal fun BaseSqlQueriesTab(
    state: BaseStudioUiState.Loaded,
    onIntent: (BaseStudioIntent) -> Unit,
) {
    var showSaveQueryDialog by remember { mutableStateOf(false) }
    var confirmsWholeTable by remember { mutableStateOf(false) }
    var pendingSavedQuery by remember { mutableStateOf<OdbSavedQuery?>(null) }
    val quickTemplates = remember(state.activeTable?.name, state.activeTable?.columns) {
        sqlTemplatesFor(state.activeTable)
    }
    val hasUnsavedSqlDraft = remember(state.sqlDraft, state.document.savedQueries, quickTemplates) {
        val trimmed = state.sqlDraft.trim()
        trimmed.isNotEmpty() &&
            state.document.savedQueries.none { it.sql.trim() == trimmed } &&
            quickTemplates.none { it.second.trim() == trimmed }
    }
    val resultScroll = rememberScrollState()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(LibreSpacing.md),
    ) {
        item {
            Text(
                text = stringResource(R.string.base_sql_saved_queries),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                items(state.document.savedQueries) { saved ->
                    AssistChip(
                        onClick = {
                            if (hasUnsavedSqlDraft && state.sqlDraft.trim() != saved.sql.trim()) {
                                pendingSavedQuery = saved
                            } else {
                                onIntent(BaseStudioIntent.LoadSavedQuery(saved))
                            }
                        },
                        label = { Text(saved.path) },
                    )
                }
            }
        }

        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.padding(top = LibreSpacing.sm),
            ) {
                items(quickTemplates, key = { it.first }) { (label, snippet) ->
                    FilterChip(
                        selected = false,
                        onClick = { onIntent(BaseStudioIntent.UpdateSqlDraft(snippet)) },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedTextField(
                value = state.sqlDraft,
                onValueChange = { onIntent(BaseStudioIntent.UpdateSqlDraft(it)) },
                placeholder = { Text(stringResource(R.string.base_sql_hint)) },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                minLines = 3,
                maxLines = 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = LibreSpacing.xs),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = LibreSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                Button(
                    onClick = {
                        if (changesEveryRow(state.sqlDraft)) {
                            confirmsWholeTable = true
                        } else {
                            onIntent(BaseStudioIntent.RunSqlQuery)
                        }
                    },
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.base_sql_run), modifier = Modifier.padding(start = LibreSpacing.xxs))
                }
                OutlinedButton(
                    onClick = { showSaveQueryDialog = true },
                    enabled = state.sqlDraft.isNotBlank(),
                ) {
                    Text(stringResource(R.string.base_sql_save_query))
                }
            }
        }

        state.lastQueryResult?.let { res ->
            item {
                Text(
                    text = stringResource(R.string.base_sql_result_label, res.noticeText()),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (res.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = LibreSpacing.sm),
                )
            }
            odbGrid(columns = res.columns, rows = res.rows, scroll = resultScroll)
        }
    }

    if (confirmsWholeTable) {
        AlertDialog(
            onDismissRequest = { confirmsWholeTable = false },
            title = { Text(stringResource(R.string.base_sql_every_row_title)) },
            text = { Text(stringResource(R.string.base_sql_every_row_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmsWholeTable = false
                        onIntent(BaseStudioIntent.RunSqlQuery)
                    },
                ) { Text(stringResource(R.string.base_sql_run), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmsWholeTable = false }) {
                    Text(stringResource(R.string.base_dialog_cancel))
                }
            },
        )
    }

    pendingSavedQuery?.let { targetQuery ->
        AlertDialog(
            onDismissRequest = { pendingSavedQuery = null },
            title = { Text(stringResource(R.string.base_sql_replace_draft_title)) },
            text = { Text(stringResource(R.string.base_sql_replace_draft_message, targetQuery.path)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingSavedQuery = null
                        onIntent(BaseStudioIntent.LoadSavedQuery(targetQuery))
                    },
                ) { Text(stringResource(R.string.base_dialog_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingSavedQuery = null }) {
                    Text(stringResource(R.string.base_dialog_cancel))
                }
            },
        )
    }

    if (showSaveQueryDialog) {
        var name by remember { mutableStateOf("") }
        LibreFormDialog(
            title = stringResource(R.string.base_sql_save_dialog_title),
            confirmLabel = stringResource(R.string.base_dialog_confirm),
            dismissLabel = stringResource(R.string.base_dialog_cancel),
            confirmEnabled = name.isNotBlank(),
            onConfirm = {
                showSaveQueryDialog = false
                onIntent(BaseStudioIntent.SaveCurrentQuery(name))
            },
            onDismiss = { showSaveQueryDialog = false },
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text(stringResource(R.string.base_sql_query_name_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
