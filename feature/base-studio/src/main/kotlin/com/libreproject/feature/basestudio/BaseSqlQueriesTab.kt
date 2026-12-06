package com.libreproject.feature.basestudio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing

@Composable
internal fun BaseSqlQueriesTab(
    state: BaseStudioUiState.Loaded,
    onIntent: (BaseStudioIntent) -> Unit,
) {
    var showSaveQueryDialog by remember { mutableStateOf(false) }
    val defaultTable = state.activeTable?.name ?: "ITEMS"
    // One empty literal per column of the active table, so the template runs as-is once filled in.
    val insertPlaceholders = state.activeTable?.columns?.takeIf { it.isNotEmpty() }
        ?.joinToString(", ") { "''" } ?: "''"
    val quickTemplates = listOf(
        "SELECT *" to "SELECT * FROM $defaultTable",
        "WHERE" to "SELECT * FROM $defaultTable WHERE QTY > 10",
        "ORDER BY" to "SELECT * FROM $defaultTable ORDER BY ID DESC LIMIT 10",
        "INSERT" to "INSERT INTO $defaultTable VALUES ($insertPlaceholders)",
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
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
                items(state.document.savedQueries, key = { it.name }) { saved ->
                    AssistChip(
                        onClick = { onIntent(BaseStudioIntent.LoadSavedQuery(saved)) },
                        label = { Text(saved.name) },
                    )
                }
            }
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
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
                Button(onClick = { onIntent(BaseStudioIntent.RunSqlQuery) }) {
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
                OutlinedCard(
                    border = BorderStroke(
                        1.dp,
                        if (res.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(LibreSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    ) {
                        Text(
                            text = stringResource(R.string.base_sql_result_label, res.message.orEmpty()),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (res.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        )
                        if (res.columns.isNotEmpty()) {
                            val hScroll = rememberScrollState()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(hScroll),
                            ) {
                                res.columns.forEach { col ->
                                    Text(
                                        text = col,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.width(110.dp),
                                    )
                                }
                            }
                            HorizontalDivider()
                            res.rows.forEach { row ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(hScroll)
                                        .padding(vertical = 2.dp),
                                ) {
                                    row.forEach { cell ->
                                        Text(
                                            text = cell,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.width(110.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSaveQueryDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSaveQueryDialog = false },
            title = { Text(stringResource(R.string.base_sql_save_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text(stringResource(R.string.base_sql_query_name_hint)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSaveQueryDialog = false
                        onIntent(BaseStudioIntent.SaveCurrentQuery(name))
                    },
                    enabled = name.isNotBlank(),
                ) { Text(stringResource(R.string.base_dialog_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveQueryDialog = false }) {
                    Text(stringResource(R.string.base_dialog_cancel))
                }
            },
        )
    }
}
