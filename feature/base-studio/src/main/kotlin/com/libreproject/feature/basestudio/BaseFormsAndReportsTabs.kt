package com.libreproject.feature.basestudio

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
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing

@Composable
internal fun BaseFormsTab(
    state: BaseStudioUiState.Loaded,
    onIntent: (BaseStudioIntent) -> Unit,
) {
    val activeForm = state.document.forms.firstOrNull { it.id == state.selectedFormId }
        ?: state.document.forms.firstOrNull()
    val boundTable = activeForm?.let { form ->
        state.document.tables.firstOrNull { it.name.equals(form.boundTable, ignoreCase = true) }
    } ?: state.activeTable

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                items(state.document.forms, key = { it.id }) { form ->
                    FilterChip(
                        selected = form.id == activeForm?.id,
                        onClick = { onIntent(BaseStudioIntent.SelectForm(form.id)) },
                        label = { Text(form.name) },
                    )
                }
            }
        }

        if (activeForm != null && boundTable != null) {
            val total = boundTable.rows.size
            val idx = state.activeFormRecordIndex.coerceIn(0, (total - 1).coerceAtLeast(0))
            val currentRow = boundTable.rows.getOrNull(idx) ?: List(boundTable.columns.size) { "" }

            item(key = "${activeForm.id}_$idx") {
                val fieldValues = remember(activeForm.id, idx, currentRow) {
                    mutableStateListOf<String>().apply {
                        boundTable.columns.indices.forEach { c -> add(currentRow.getOrElse(c) { "" }) }
                    }
                }

                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(LibreSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.base_form_binding, activeForm.name, boundTable.name),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = stringResource(R.string.base_form_record_indicator, if (total == 0) 0 else idx + 1, total),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        boundTable.columns.forEachIndexed { colIdx, col ->
                            OutlinedTextField(
                                value = fieldValues.getOrElse(colIdx) { "" },
                                onValueChange = { next ->
                                    if (colIdx < fieldValues.size) fieldValues[colIdx] = next
                                },
                                label = { Text(stringResource(R.string.base_column_label, col.name, col.type)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row {
                                IconButton(
                                    onClick = { onIntent(BaseStudioIntent.NavigateFormRecord((idx - 1).coerceAtLeast(0))) },
                                    enabled = idx > 0,
                                ) { Icon(Icons.Outlined.ChevronLeft, contentDescription = stringResource(R.string.base_form_prev)) }
                                IconButton(
                                    onClick = { onIntent(BaseStudioIntent.NavigateFormRecord((idx + 1).coerceAtMost((total - 1).coerceAtLeast(0)))) },
                                    enabled = idx < total - 1,
                                ) { Icon(Icons.Outlined.ChevronRight, contentDescription = stringResource(R.string.base_form_next)) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                                OutlinedButton(
                                    onClick = {
                                        onIntent(
                                            BaseStudioIntent.AppendFormRecord(
                                                tableName = boundTable.name,
                                                values = List(boundTable.columns.size) { "" },
                                            ),
                                        )
                                    },
                                ) { Text(stringResource(R.string.base_form_new_record)) }
                                Button(
                                    onClick = {
                                        onIntent(
                                            BaseStudioIntent.SaveFormRecord(
                                                tableName = boundTable.name,
                                                recordIndex = idx,
                                                values = fieldValues.toList(),
                                            ),
                                        )
                                    },
                                ) { Text(stringResource(R.string.base_form_save_record)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BaseReportsTab(
    state: BaseStudioUiState.Loaded,
    onIntent: (BaseStudioIntent) -> Unit,
) {
    val activeReport = state.document.reports.firstOrNull { it.id == state.selectedReportId }
        ?: state.document.reports.firstOrNull()
    val sourceTable = activeReport?.let { rep ->
        state.document.tables.firstOrNull { it.name.equals(rep.sourceTableOrQuery, ignoreCase = true) }
    } ?: state.activeTable

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                items(state.document.reports, key = { it.id }) { rep ->
                    FilterChip(
                        selected = rep.id == activeReport?.id,
                        onClick = { onIntent(BaseStudioIntent.SelectReport(rep.id)) },
                        label = { Text(rep.name) },
                    )
                }
            }
        }

        if (activeReport != null && sourceTable != null) {
            item {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(LibreSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    ) {
                        Text(text = activeReport.name, style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = stringResource(R.string.base_report_summary_rows, sourceTable.rows.size),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        sourceTable.columns.forEachIndexed { colIdx, col ->
                            val nums = sourceTable.rows.mapNotNull { it.getOrNull(colIdx)?.toDoubleOrNull() }
                            if (nums.isNotEmpty() && !col.isPrimaryKey) {
                                Text(
                                    text = stringResource(
                                        R.string.base_report_numeric_summary,
                                        col.name,
                                        nums.sum(),
                                        nums.average(),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
                        val hScroll = rememberScrollState()
                        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(hScroll)) {
                            sourceTable.columns.forEach { col ->
                                Text(
                                    text = col.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(110.dp),
                                )
                            }
                        }
                        HorizontalDivider()
                        sourceTable.rows.forEach { row ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(hScroll)
                                    .padding(vertical = 2.dp),
                            ) {
                                row.forEach { cell ->
                                    Text(text = cell, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(110.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
