package com.libreproject.feature.basestudio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.SaveAs
import androidx.compose.material3.Surface
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libreproject.core.designsystem.CollectSideEffects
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
import kotlinx.coroutines.launch

@Composable
fun BaseStudioRoute(
    documentUri: DocumentUri,
    onClose: () -> Unit,
    isOpenInAnotherWindow: (DocumentUri) -> Boolean = { false },
    viewModel: BaseStudioViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(documentUri) {
        viewModel.onIntent(BaseStudioIntent.Load(documentUri))
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.onIntent(BaseStudioIntent.OnAppBackgrounded)
    }

    CollectSideEffects(viewModel.sideEffects, snackbarHostState) { effect ->
        when (effect) {
            BaseStudioSideEffect.ShowSavedNotice -> {
                show(context.getString(R.string.base_saved_notice))
            }
            is BaseStudioSideEffect.ShowMessage -> {
                val arg = effect.arg
                show(
                    if (arg == null) context.getString(effect.messageRes) else context.getString(effect.messageRes, arg),
                )
            }
            BaseStudioSideEffect.CloseStudio -> {
                cancel()
                onClose()
            }
        }
    }

    // System back and the toolbar back both go through the unsaved-changes check.
    BackHandler { viewModel.onIntent(BaseStudioIntent.RequestClose) }

    val noticeScope = rememberCoroutineScope()
    val csvPickers = rememberBaseCsvPickers(
        // That window would save over the file, or lose track of it.
        isOpenInAnotherWindow = isOpenInAnotherWindow,
        onTargetInUse = {
            noticeScope.launch { snackbarHostState.showSnackbar(context.getString(R.string.base_csv_target_in_use)) }
        },
        onIntent = viewModel::onIntent,
    )

    BaseStudioScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onIntent = viewModel::onIntent,
        onRetry = { viewModel.onIntent(BaseStudioIntent.Load(documentUri)) },
        onClose = { viewModel.onIntent(BaseStudioIntent.RequestClose) },
        csvPickers = csvPickers,
    )

    val loaded = uiState as? BaseStudioUiState.Loaded
    loaded?.csvImport?.let { content ->
        BaseCsvImportDialog(
            content = content,
            activeTable = loaded.activeTable,
            tableNames = loaded.document.tables.map { it.name },
            onConfirm = { target, hasHeader ->
                viewModel.onIntent(BaseStudioIntent.ConfirmCsvImport(target, hasHeader))
            },
            onDismiss = { viewModel.onIntent(BaseStudioIntent.CancelCsvImport) },
        )
    }
    if (loaded?.originConflict != null) {
        OriginConflictDialog(onIntent = viewModel::onIntent)
    } else if (loaded?.showUnsavedChangesDialog == true) {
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

@Composable
private fun OriginConflictDialog(onIntent: (BaseStudioIntent) -> Unit) {
    AlertDialog(
        onDismissRequest = { onIntent(BaseStudioIntent.DismissOriginConflict) },
        title = { Text(stringResource(R.string.base_conflict_title)) },
        text = { Text(stringResource(R.string.base_conflict_message)) },
        confirmButton = {
            // Three long labels do not fit next to each other.
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { onIntent(BaseStudioIntent.OverwriteChangedOrigin) }) {
                    Text(stringResource(R.string.base_conflict_overwrite))
                }
                TextButton(onClick = { onIntent(BaseStudioIntent.ReloadChangedOrigin) }) {
                    Text(stringResource(R.string.base_conflict_reload))
                }
                TextButton(onClick = { onIntent(BaseStudioIntent.DismissOriginConflict) }) {
                    Text(stringResource(R.string.base_dialog_cancel))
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
    csvPickers: BaseCsvPickers = BaseCsvPickers(),
) {
    val loaded = uiState as? BaseStudioUiState.Loaded
    Scaffold(
        // Reached only by keys a focused text field did not use for its own text.
        modifier = modifier.fillMaxSize().onKeyEvent { event -> onUndoShortcut(event, onIntent) },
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
                            onClick = { onIntent(BaseStudioIntent.Undo) },
                            enabled = loaded.canUndo,
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.Undo, stringResource(R.string.base_action_undo))
                        }
                        IconButton(
                            onClick = { onIntent(BaseStudioIntent.Redo) },
                            enabled = loaded.canRedo,
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.Redo, stringResource(R.string.base_action_redo))
                        }
                        IconButton(
                            onClick = { csvPickers.pickSaveAsTarget(loaded.document.summary.displayName) },
                            enabled = !loaded.isSaving,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.SaveAs,
                                contentDescription = stringResource(R.string.base_action_save_as),
                            )
                        }
                        IconButton(
                            onClick = { onIntent(BaseStudioIntent.SaveDatabase) },
                            enabled = !loaded.isSaving && !loaded.document.isReadOnly,
                        ) {
                            if (loaded.isSaving) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Save,
                                    contentDescription = stringResource(R.string.base_action_save),
                                    tint = if (loaded.hasUnsavedChanges) {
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
                    if (uiState.document.isReadOnly) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.base_readonly_banner),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
                            )
                        }
                    }
                    if (uiState.draftCheckpointFailed) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.base_draft_checkpoint_failed_banner),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
                            )
                        }
                    }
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
                        BaseStudioTab.TABLES -> BaseTablesTab(uiState, onIntent, csvPickers)
                        BaseStudioTab.SQL_QUERIES -> BaseSqlQueriesTab(uiState, onIntent)
                        BaseStudioTab.FORMS -> BaseFormsTab(uiState, onIntent)
                        BaseStudioTab.REPORTS -> BaseReportsTab(uiState, onIntent)
                    }
                }
            }
        }
    }
}

private fun onUndoShortcut(event: KeyEvent, onIntent: (BaseStudioIntent) -> Unit): Boolean {
    if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed) return false
    val intent = when {
        event.key == Key.Z && !event.isShiftPressed -> BaseStudioIntent.Undo
        event.key == Key.Z || event.key == Key.Y -> BaseStudioIntent.Redo
        else -> return false
    }
    onIntent(intent)
    return true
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
