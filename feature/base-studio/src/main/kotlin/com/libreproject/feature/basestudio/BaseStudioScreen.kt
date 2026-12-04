package com.libreproject.feature.basestudio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.LibreErrorState
import com.libreproject.core.designsystem.LibreLoadingState
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbArchiveSummary
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbFormEntry
import com.libreproject.core.model.OdbReportEntry
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbTableData

@Composable
fun BaseStudioRoute(
    documentUri: DocumentUri,
    onClose: () -> Unit,
    viewModel: BaseStudioViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(documentUri) {
        viewModel.onIntent(BaseStudioIntent.Load(documentUri))
    }

    LaunchedEffect(Unit) {
        viewModel.sideEffects.collect { effect ->
            when (effect) {
                BaseStudioSideEffect.ShowSavedNotice -> {
                    snackbarHostState.showSnackbar(context.getString(R.string.base_saved_notice))
                }
                is BaseStudioSideEffect.ShowMessage -> {
                    val arg = effect.arg
                    snackbarHostState.showSnackbar(
                        if (arg == null) context.getString(effect.messageRes) else context.getString(effect.messageRes, arg),
                    )
                }
                BaseStudioSideEffect.CloseStudio -> onClose()
            }
        }
    }

    // System back and the toolbar back both go through the unsaved-changes check.
    BackHandler { viewModel.onIntent(BaseStudioIntent.RequestClose) }

    BaseStudioScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onIntent = viewModel::onIntent,
        onRetry = { viewModel.onIntent(BaseStudioIntent.Load(documentUri)) },
        onClose = { viewModel.onIntent(BaseStudioIntent.RequestClose) },
    )

    if ((uiState as? BaseStudioUiState.Loaded)?.showUnsavedChangesDialog == true) {
        UnsavedChangesDialog(onIntent = viewModel::onIntent)
    }
}

@Composable
private fun UnsavedChangesDialog(onIntent: (BaseStudioIntent) -> Unit) {
    AlertDialog(
        onDismissRequest = { onIntent(BaseStudioIntent.DismissUnsavedChangesDialog) },
        title = { Text(stringResource(R.string.base_unsaved_title)) },
        text = { Text(stringResource(R.string.base_unsaved_message)) },
        confirmButton = {
            Button(onClick = { onIntent(BaseStudioIntent.SaveAndClose) }) {
                Text(stringResource(R.string.base_unsaved_save))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                TextButton(onClick = { onIntent(BaseStudioIntent.DismissUnsavedChangesDialog) }) {
                    Text(stringResource(R.string.base_dialog_cancel))
                }
                TextButton(onClick = { onIntent(BaseStudioIntent.DiscardAndClose) }) {
                    Text(stringResource(R.string.base_unsaved_discard))
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BaseStudioScreen(
    uiState: BaseStudioUiState,
    snackbarHostState: SnackbarHostState,
    onIntent: (BaseStudioIntent) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = uiState as? BaseStudioUiState.Loaded
    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.base_action_back),
                        )
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    ) {
                        DocumentFamilyBadge(family = DocumentFamily.BASE)
                        Text(
                            text = loaded?.document?.summary?.displayName ?: stringResource(R.string.base_title_fallback),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (loaded != null) {
                        IconButton(
                            onClick = { onIntent(BaseStudioIntent.SaveDatabase) },
                            enabled = !loaded.isSaving,
                        ) {
                            if (loaded.isSaving) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Save,
                                    contentDescription = stringResource(R.string.base_action_save),
                                    tint = if (loaded.isDirty) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        when (uiState) {
            BaseStudioUiState.Loading -> LibreLoadingState(
                message = stringResource(R.string.base_loading),
                modifier = Modifier.padding(innerPadding),
            )
            is BaseStudioUiState.Error -> LibreErrorState(
                title = stringResource(R.string.base_error_title),
                detail = uiState.message ?: stringResource(R.string.base_error_open),
                onRetry = onRetry,
                modifier = Modifier.padding(innerPadding),
            )
            is BaseStudioUiState.Loaded -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    val tabs = BaseStudioTab.entries
                    PrimaryTabRow(selectedTabIndex = tabs.indexOf(uiState.activeTab).coerceAtLeast(0)) {
                        tabs.forEach { tab ->
                            Tab(
                                selected = tab == uiState.activeTab,
                                onClick = { onIntent(BaseStudioIntent.SelectTab(tab)) },
                                text = { Text(stringResource(tab.labelRes())) },
                            )
                        }
                    }
                    when (uiState.activeTab) {
                        BaseStudioTab.TABLES -> BaseTablesTab(uiState, onIntent)
                        BaseStudioTab.SQL_QUERIES -> BaseSqlQueriesTab(uiState, onIntent)
                        BaseStudioTab.FORMS -> BaseFormsTab(uiState, onIntent)
                        BaseStudioTab.REPORTS -> BaseReportsTab(uiState, onIntent)
                    }
                }
            }
        }
    }
}

@Composable
private fun BaseTablesTab(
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
private fun BaseSqlQueriesTab(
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

@Composable
private fun BaseFormsTab(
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
private fun BaseReportsTab(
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

private fun BaseStudioTab.labelRes(): Int = when (this) {
    BaseStudioTab.TABLES -> R.string.base_tab_tables
    BaseStudioTab.SQL_QUERIES -> R.string.base_tab_queries
    BaseStudioTab.FORMS -> R.string.base_tab_forms
    BaseStudioTab.REPORTS -> R.string.base_tab_reports
}

@Preview(showBackground = true, widthDp = 420, heightDp = 720)
@Composable
private fun BaseStudioPreview() {
    val sampleTable = OdbTableData(
        name = "ITEMS",
        columns = listOf(
            OdbColumnSpec("ID", "INTEGER", true),
            OdbColumnSpec("NAME", "TEXT"),
            OdbColumnSpec("QTY", "INTEGER"),
        ),
        rows = listOf(
            listOf("1", "Tablet Pro", "14"),
            listOf("2", "Stylus Pen", "42"),
        ),
    )
    LibreTheme {
        BaseStudioScreen(
            uiState = BaseStudioUiState.Loaded(
                document = OdbDatabaseDocument(
                    uri = DocumentUri("file:///Inventory.odb"),
                    summary = OdbArchiveSummary(
                        displayName = "Inventory.odb",
                        databaseEngine = "Embedded Firebird",
                        tableEntries = listOf("ITEMS"),
                        queryEntries = listOf("ActiveInventory"),
                        formEntries = listOf("MainForm"),
                        reportEntries = listOf("InventorySummary"),
                    ),
                    tables = listOf(sampleTable),
                    savedQueries = listOf(OdbSavedQuery("ActiveInventory", "SELECT * FROM ITEMS")),
                    forms = listOf(OdbFormEntry("Obj11", "MainForm", "ITEMS", listOf("ID", "NAME", "QTY"))),
                    reports = listOf(OdbReportEntry("Rep11", "InventorySummary", "ITEMS", listOf("ID", "NAME", "QTY"))),
                ),
                selectedTableName = "ITEMS",
                sqlDraft = "SELECT * FROM ITEMS",
            ),
            snackbarHostState = remember { SnackbarHostState() },
            onIntent = {},
            onRetry = {},
            onClose = {},
        )
    }
}
