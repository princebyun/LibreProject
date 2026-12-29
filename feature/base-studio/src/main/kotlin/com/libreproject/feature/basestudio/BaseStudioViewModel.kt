package com.libreproject.feature.basestudio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.common.DefaultDispatcher
import com.libreproject.core.common.launchReporting
import com.libreproject.core.data.CsvTooLargeException
import com.libreproject.core.data.OdbDatabaseRepository
import com.libreproject.core.data.OdbOriginChangedException
import com.libreproject.core.data.OdbSqlEngine
import com.libreproject.core.data.OdbWorkingCopyStore
import com.libreproject.core.data.OdbWorkingDraft
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbSqlQueryResult
import com.libreproject.core.model.OdbTableData
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class BaseStudioViewModel @Inject constructor(
    private val repository: OdbDatabaseRepository,
    private val workingCopyStore: OdbWorkingCopyStore,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private var sqlJob: Job? = null
    private var reportSummaryJob: Job? = null

    /** The database this ViewModel holds (or is loading); survives Activity recreation with it. */
    private var requestedUri: DocumentUri? = null

    private val _uiState = MutableStateFlow<BaseStudioUiState>(BaseStudioUiState.Loading)
    val uiState: StateFlow<BaseStudioUiState> = _uiState.asStateFlow()

    private val checkpointer = BaseDraftCheckpointer(
        store = workingCopyStore,
        scope = viewModelScope,
        currentState = { _uiState.value },
        onCheckpointStatusChanged = { failed ->
            updateLoaded { if (it.draftCheckpointFailed == failed) it else it.copy(draftCheckpointFailed = failed) }
        },
    )

    private val _sideEffects = Channel<BaseStudioSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<BaseStudioSideEffect> = _sideEffects.receiveAsFlow()

    fun onIntent(intent: BaseStudioIntent) {
        when (intent) {
            is BaseStudioIntent.Load -> loadDatabase(intent.uri)
            is BaseStudioIntent.SelectTab -> {
                // The other tabs (tables, SQL, reports) must show what was typed into the form.
                editLoaded { it.copy(activeTab = intent.tab) }
                if (intent.tab == BaseStudioTab.REPORTS) {
                    recomputeReportSummariesAsync()
                }
            }
            is BaseStudioIntent.SelectTable -> editLoaded {
                it.copy(selectedTableName = intent.tableName)
            }
            is BaseStudioIntent.AddTableRow -> {
                val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
                val table = loaded.document.tables.firstOrNull { it.name.equals(intent.tableName, ignoreCase = true) } ?: return
                val padded = normalizeRow(intent.values, table.columns.size)
                if (OdbSqlEngine.hasDuplicatePrimaryKey(table, padded)) {
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_pk))
                    return
                }
                mutateTable(intent.tableName) { t ->
                    t.copy(rows = t.rows + listOf(normalizeRow(intent.values, t.columns.size)))
                }
            }
            is BaseStudioIntent.UpdateTableRow -> {
                val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
                val table = loaded.document.tables.firstOrNull { it.name.equals(intent.tableName, ignoreCase = true) } ?: return
                if (intent.rowIndex !in table.rows.indices) return
                val padded = normalizeRow(intent.values, table.columns.size)
                if (OdbSqlEngine.hasDuplicatePrimaryKey(table, padded, excludeRowIndex = intent.rowIndex)) {
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_pk))
                    return
                }
                mutateTable(intent.tableName) { t ->
                    if (intent.rowIndex !in t.rows.indices) return@mutateTable t
                    val updated = t.rows.toMutableList()
                    updated[intent.rowIndex] = normalizeRow(intent.values, t.columns.size)
                    t.copy(rows = updated)
                }
            }
            is BaseStudioIntent.DeleteTableRow -> mutateTable(intent.tableName) { table ->
                if (intent.rowIndex !in table.rows.indices) return@mutateTable table
                val updated = table.rows.toMutableList().apply { removeAt(intent.rowIndex) }
                table.copy(rows = updated)
            }
            is BaseStudioIntent.CreateTable -> {
                val cleanName = sanitizeSqlIdentifier(intent.tableName)
                val sanitizedCols = intent.columnNames.map(::sanitizeSqlIdentifier).filter { it.isNotEmpty() }
                if (cleanName.isEmpty() || sanitizedCols.isEmpty()) return
                val duplicateCol = sanitizedCols.groupingBy { it.lowercase() }.eachCount().entries.firstOrNull { it.value > 1 }?.key
                if (duplicateCol != null) {
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_column, duplicateCol))
                    return
                }
                val existing = (_uiState.value as? BaseStudioUiState.Loaded)?.document?.tables.orEmpty()
                if (existing.any { it.name.equals(cleanName, ignoreCase = true) }) {
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_table_exists, cleanName))
                    return
                }
                addTable(
                    OdbTableData(
                        name = cleanName,
                        columns = sanitizedCols.mapIndexed { idx, col -> OdbColumnSpec(col, "TEXT", isPrimaryKey = idx == 0) },
                        rows = emptyList(),
                    ),
                )
            }
            is BaseStudioIntent.UpdateSqlDraft -> {
                updateLoaded { it.copy(sqlDraft = intent.sql) }
                if ((_uiState.value as? BaseStudioUiState.Loaded)?.hasUnsavedChanges == true) {
                    checkpointer.syncSchedule()
                }
            }
            BaseStudioIntent.RunSqlQuery -> {
                editLoaded { it }
                val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
                executeSqlAsync(
                    sql = loaded.sqlDraft,
                    updateDraft = false,
                    allowMutation = true,
                )
            }
            is BaseStudioIntent.LoadSavedQuery -> {
                if (isReadOnlySelectSql(intent.query.sql)) {
                    updateLoaded { it.copy(sqlDraft = intent.query.sql) }
                    executeSqlAsync(
                        sql = intent.query.sql,
                        updateDraft = true,
                        allowMutation = false,
                    )
                } else {
                    // Never execute saved DML/DDL on chip tap: load it into the SQL editor for explicit review.
                    updateLoaded {
                        it.copy(
                            sqlDraft = intent.query.sql,
                            lastQueryResult = null,
                        )
                    }
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_sql_dml_loaded_notice))
                }
            }
            is BaseStudioIntent.SaveCurrentQuery -> {
                val cleanName = intent.queryName.trim()
                if (cleanName.isEmpty()) return
                updateLoaded { loaded ->
                    val sql = loaded.sqlDraft.trim()
                    if (sql.isEmpty()) return@updateLoaded loaded
                    val nextQueries = withSavedQuery(loaded.document.savedQueries, cleanName, sql)
                    loaded.copy(
                        document = loaded.document.copy(
                            savedQueries = nextQueries,
                            summary = loaded.document.summary.copy(queryEntries = nextQueries.map { it.name }),
                        ),
                        isDirty = true,
                    )
                }
                checkpointer.syncSchedule()
            }
            is BaseStudioIntent.SelectForm -> {
                editLoaded {
                    it.copy(selectedFormId = intent.formId, activeFormRecordIndex = 0, formFieldDraft = null)
                }
                checkpointer.syncSchedule()
            }
            is BaseStudioIntent.NavigateFormRecord -> {
                editLoaded {
                    it.copy(activeFormRecordIndex = intent.recordIndex.coerceAtLeast(0), formFieldDraft = null)
                }
                checkpointer.syncSchedule()
            }
            is BaseStudioIntent.UpdateFormField -> {
                updateLoaded { loaded ->
                    val table = loaded.document.tables.firstOrNull { it.name.equals(intent.tableName, ignoreCase = true) }
                        ?: return@updateLoaded loaded
                    if (intent.columnIndex !in table.columns.indices) return@updateLoaded loaded
                    val committed = normalizeRow(
                        table.rows.getOrNull(intent.recordIndex).orEmpty(),
                        table.columns.size,
                    )
                    val typedSoFar = loaded.formFieldDraft
                        ?.takeIf { loaded.formDraftTable?.equals(table.name, ignoreCase = true) != false }
                    val nextDraft = normalizeRow(typedSoFar ?: committed, table.columns.size).toMutableList()
                    nextDraft[intent.columnIndex] = intent.value
                    loaded.copy(
                        formFieldDraft = if (nextDraft == committed) null else nextDraft,
                        formDraftTable = table.name,
                    )
                }
                checkpointer.syncSchedule()
            }
            is BaseStudioIntent.SaveFormRecord -> {
                val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
                val table = loaded.document.tables.firstOrNull { it.name.equals(intent.tableName, ignoreCase = true) } ?: return
                val normalized = normalizeRow(intent.values, table.columns.size)
                val excludeIdx = if (intent.recordIndex in table.rows.indices) intent.recordIndex else -1
                if (OdbSqlEngine.hasDuplicatePrimaryKey(table, normalized, excludeRowIndex = excludeIdx)) {
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_pk))
                    return
                }
                mutateTable(intent.tableName) { t ->
                    if (intent.recordIndex in t.rows.indices) {
                        val updated = t.rows.toMutableList()
                        updated[intent.recordIndex] = normalizeRow(intent.values, t.columns.size)
                        t.copy(rows = updated)
                    } else {
                        t.copy(rows = t.rows + listOf(normalizeRow(intent.values, t.columns.size)))
                    }
                }
            }
            is BaseStudioIntent.AppendFormRecord -> {
                val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
                val table = loaded.document.tables.firstOrNull { it.name.equals(intent.tableName, ignoreCase = true) } ?: return
                val normalized = normalizeRow(intent.values, table.columns.size)
                if (OdbSqlEngine.hasDuplicatePrimaryKey(table, normalized)) {
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_pk))
                    return
                }
                mutateTable(intent.tableName) { t ->
                    t.copy(rows = t.rows + listOf(normalizeRow(intent.values, t.columns.size)))
                }
                updateLoaded { l ->
                    val rowsCount = l.document.tables
                        .firstOrNull { it.name.equals(intent.tableName, ignoreCase = true) }
                        ?.rows?.size ?: 1
                    l.copy(activeFormRecordIndex = (rowsCount - 1).coerceAtLeast(0), formFieldDraft = null)
                }
            }
            is BaseStudioIntent.SelectReport -> {
                updateLoaded { it.copy(selectedReportId = intent.reportId) }
                recomputeReportSummariesAsync()
            }
            BaseStudioIntent.Undo -> stepThroughHistory { it.history.undo(it) }
            BaseStudioIntent.Redo -> stepThroughHistory { if (it.canRedo) it.history.redo(it) else it }
            is BaseStudioIntent.ReadCsv -> readCsv(intent.source)
            is BaseStudioIntent.ConfirmCsvImport -> importCsv(intent.target, intent.hasHeader)
            BaseStudioIntent.CancelCsvImport -> updateLoaded { it.copy(csvImport = null) }
            is BaseStudioIntent.ExportCsv -> exportCsv(intent.tableName, intent.target)
            BaseStudioIntent.SaveDatabase -> persistCurrentDatabase(closeOnSuccess = false)
            is BaseStudioIntent.SaveDatabaseAs -> saveDatabaseAs(intent.target)
            BaseStudioIntent.OnAppBackgrounded -> checkpointer.checkpointInBackground()
            BaseStudioIntent.RequestClose -> requestClose()
            BaseStudioIntent.SaveAndClose -> {
                updateLoaded { it.copy(showUnsavedChangesDialog = false) }
                persistCurrentDatabase(closeOnSuccess = true)
            }
            BaseStudioIntent.DiscardAndClose -> {
                updateLoaded { it.copy(showUnsavedChangesDialog = false) }
                closeSessionCleanAndFinish()
            }
            BaseStudioIntent.DismissUnsavedChangesDialog -> updateLoaded { it.copy(showUnsavedChangesDialog = false) }
            BaseStudioIntent.OverwriteChangedOrigin -> {
                val conflict = (_uiState.value as? BaseStudioUiState.Loaded)?.originConflict ?: return
                updateLoaded { it.copy(originConflict = null) }
                persistCurrentDatabase(closeOnSuccess = conflict.closeAfterSave, overwriteChangedOrigin = true)
            }
            BaseStudioIntent.ReloadChangedOrigin -> reloadChangedOrigin()
            BaseStudioIntent.DismissOriginConflict -> updateLoaded { it.copy(originConflict = null) }
        }
    }

    private fun addTable(table: OdbTableData) {
        editLoaded { loaded ->
            val nextTables = loaded.document.tables + table
            loaded.copy(
                document = loaded.document.copy(
                    tables = nextTables,
                    summary = loaded.document.summary.copy(tableEntries = nextTables.map { it.name }),
                ),
                selectedTableName = table.name,
                isDirty = true,
            )
        }
        checkpointer.syncSchedule()
    }

    /** Text still in the form is a change of its own: it becomes a step first, so it can be redone too. */
    private fun stepThroughHistory(step: (BaseStudioUiState.Loaded) -> BaseStudioUiState.Loaded) {
        editLoaded { it }
        _uiState.update { current -> if (current is BaseStudioUiState.Loaded) step(current) else current }
        checkpointer.syncSchedule()
        if ((_uiState.value as? BaseStudioUiState.Loaded)?.activeTab == BaseStudioTab.REPORTS) {
            recomputeReportSummariesAsync()
        }
    }

    /** The open database; a file picker can return before it was loaded again after process death. */
    private suspend fun awaitLoaded(): BaseStudioUiState.Loaded? =
        _uiState.first { it !is BaseStudioUiState.Loading } as? BaseStudioUiState.Loaded

    private fun readCsv(source: DocumentUri) {
        viewModelScope.launchReporting(
            onFailure = { failure ->
                val message = if (failure is CsvTooLargeException) R.string.base_csv_too_large else R.string.base_csv_read_error
                _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(message))
            },
        ) {
            val content = repository.readCsv(source).getOrThrow()
            awaitLoaded() ?: return@launchReporting
            if (content.records.isEmpty()) {
                _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_csv_empty))
            } else {
                updateLoaded { it.copy(csvImport = content) }
            }
        }
    }

    private fun importCsv(target: CsvImportTarget, hasHeader: Boolean) {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        val content = loaded.csvImport ?: return
        if (target is CsvImportTarget.NewTable &&
            loaded.document.tables.any { it.name.equals(target.name, ignoreCase = true) }
        ) {
            updateLoaded { it.copy(csvImport = null) }
            _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_table_exists, target.name))
            return
        }
        updateLoaded { it.copy(csvImport = null) }
        viewModelScope.launchReporting(
            onFailure = { _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_csv_read_error)) },
        ) {
            val count = withContext(defaultDispatcher) { csvDataRows(content, hasHeader).size }
            when (target) {
                is CsvImportTarget.NewTable -> {
                    val newTable = withContext(defaultDispatcher) {
                        csvAsNewTable(content, hasHeader, target.name)
                    }
                    val current = _uiState.value as? BaseStudioUiState.Loaded ?: return@launchReporting
                    if (current.document.tables.any { it.name.equals(target.name, ignoreCase = true) }) {
                        _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_table_exists, target.name))
                        return@launchReporting
                    }
                    addTable(newTable)
                }
                is CsvImportTarget.ExistingTable -> {
                    val current = _uiState.value as? BaseStudioUiState.Loaded ?: return@launchReporting
                    val baseTable = current.document.tables
                        .firstOrNull { it.name.equals(target.name, ignoreCase = true) }
                        ?: return@launchReporting
                    val (mergedTable, isKeyTaken) = withContext(defaultDispatcher) {
                        val merged = csvAppendedTo(baseTable, content, hasHeader)
                        merged to OdbSqlEngine.addsDuplicatePrimaryKey(baseTable, merged)
                    }
                    if (isKeyTaken) {
                        _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_pk))
                        return@launchReporting
                    }
                    mutateTable(target.name) { mergedTable }
                    updateLoaded { it.copy(selectedTableName = target.name) }
                }
            }
            _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_csv_imported, count.toString()))
        }
    }

    private fun exportCsv(tableName: String, target: DocumentUri) {
        viewModelScope.launchReporting(
            onFailure = { _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_csv_write_error)) },
        ) {
            awaitLoaded() ?: return@launchReporting
            // The file must hold what was typed into the form as well.
            editLoaded { it }
            checkpointer.syncSchedule()
            val table = (_uiState.value as? BaseStudioUiState.Loaded)?.document?.tables
                ?.firstOrNull { it.name.equals(tableName, ignoreCase = true) }
                ?: throw IllegalStateException("No such table")
            val guarded = repository.writeCsv(table, target).getOrThrow()
            _sideEffects.trySend(
                if (guarded > 0) {
                    BaseStudioSideEffect.ShowMessage(R.string.base_csv_exported_guarded, guarded.toString())
                } else {
                    BaseStudioSideEffect.ShowMessage(R.string.base_csv_exported)
                },
            )
        }
    }

    private fun requestClose() {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded
        when {
            loaded == null -> closeSessionCleanAndFinish()
            // Leaving now could cancel the write half-way; let it finish first.
            loaded.isSaving -> _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_notice_saving_wait))
            loaded.hasUnsavedChanges -> updateLoaded { it.copy(showUnsavedChangesDialog = true) }
            else -> closeSessionCleanAndFinish()
        }
    }

    private fun closeSessionCleanAndFinish() {
        checkpointer.sessionIdValue?.let(repository::forgetSessionWriteHash)
        checkpointer.closeClean()
        _sideEffects.trySend(BaseStudioSideEffect.CloseStudio)
    }

    private fun loadDatabase(uri: DocumentUri) {
        // The screen asks again for the same database after every Activity recreation (rotation,
        // theme change); reloading from the origin would throw away the unsaved edits held here.
        // Only a failed load is retried.
        if (uri == requestedUri && _uiState.value !is BaseStudioUiState.Error) return
        requestedUri = uri
        sqlJob?.cancel()
        reportSummaryJob?.cancel()
        checkpointer.prepareForOpening()
        _uiState.value = BaseStudioUiState.Loading
        viewModelScope.launchReporting(onFailure = { _uiState.value = BaseStudioUiState.Error(it.message) }) {
            showOpenedDatabase(uri, repository.openDatabase(uri).getOrThrow())
        }
    }

    /** Starts a session on the freshly read [originDoc], recovering edits a killed process left behind. */
    private suspend fun showOpenedDatabase(uri: DocumentUri, originDoc: OdbDatabaseDocument) {
        val acquired = workingCopyStore.openOrRecoverSession(uri, originDoc)
        checkpointer.attach(uri, acquired)
        val doc = acquired.document
        val draft = acquired.recoveredDraft
        val selectedTable = draft?.selectedTableName
            ?.takeIf { name -> doc.tables.any { it.name.equals(name, ignoreCase = true) } }
            ?: doc.tables.firstOrNull()?.name.orEmpty()
        val initialSql = draft?.sqlDraft?.takeIf { it.isNotEmpty() }
            ?: doc.savedQueries.firstOrNull()?.sql
            ?: if (selectedTable.isNotEmpty()) "SELECT * FROM $selectedTable" else ""
        val selectedFormId = draft?.selectedFormId
            ?.takeIf { id -> doc.forms.any { it.id == id } }
            ?: doc.forms.firstOrNull()?.id
        val selectedReportId = draft?.selectedReportId
            ?.takeIf { id -> doc.reports.any { it.id == id } }
            ?: doc.reports.firstOrNull()?.id
        val recoveredRecordIdx = draft?.activeFormRecordIndex?.coerceAtLeast(0) ?: 0
        val recoveredFormDraft = draft?.formFieldDraft
        val tablesOrQueriesChanged = acquired.recoveredFromCrash &&
            (doc.tables != originDoc.tables || doc.savedQueries != originDoc.savedQueries)
        val loadedState = BaseStudioUiState.Loaded(
            document = doc,
            selectedTableName = selectedTable,
            sqlDraft = initialSql,
            selectedFormId = selectedFormId,
            activeFormRecordIndex = recoveredRecordIdx,
            formFieldDraft = recoveredFormDraft,
            formDraftTable = draft?.formDraftTable,
            selectedReportId = selectedReportId,
            isDirty = tablesOrQueriesChanged || (acquired.recoveredFromCrash && recoveredFormDraft == null),
            history = BaseEditHistory(saved = originDoc),
        )
        _uiState.value = loadedState
        recomputeReportSummariesAsync()
        when {
            acquired.recoveredFromCrash -> {
                _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_recovered_notice))
            }
            acquired.corruptDraftQuarantined -> {
                _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_recovery_corrupt_notice))
            }
        }
    }

    /** Drops the unsaved edits for the origin's current version, but only once that could be read. */
    private fun reloadChangedOrigin() {
        val previous = _uiState.value as? BaseStudioUiState.Loaded ?: return
        val uri = requestedUri ?: return
        if (previous.originConflict == null) return
        sqlJob?.cancel()
        reportSummaryJob?.cancel()
        checkpointer.cancelIdleCheckpoint()
        _uiState.value = BaseStudioUiState.Loading
        viewModelScope.launchReporting(
            onFailure = {
                _uiState.value = previous.copy(originConflict = null)
                checkpointer.syncSchedule()
                _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_reload))
            },
        ) {
            val originDoc = repository.openDatabase(uri).getOrThrow()
            checkpointer.discardDraft()
            showOpenedDatabase(uri, originDoc)
        }
    }

    private fun persistCurrentDatabase(closeOnSuccess: Boolean, overwriteChangedOrigin: Boolean = false) {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        if (loaded.isSaving) return
        if (loaded.document.isReadOnly) {
            _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_readonly_save_notice))
            return
        }
        editLoaded { it }
        val savedDocument = (_uiState.value as? BaseStudioUiState.Loaded ?: return).document
        checkpointer.cancelIdleCheckpoint()
        updateLoaded { it.copy(isSaving = true) }
        viewModelScope.launchReporting(onFailure = { onSaveFailed(it, closeOnSuccess) }) {
            repository.saveDatabase(
                document = savedDocument,
                baselineOriginModifiedMillis = if (overwriteChangedOrigin) 0L else checkpointer.originBaselineModifiedMillis,
                sessionKey = checkpointer.sessionIdValue,
            ).getOrThrow()
            val afterWrite = _uiState.value as? BaseStudioUiState.Loaded
            val editsDuringSave = afterWrite != null && (afterWrite.document != savedDocument || afterWrite.hasUnsavedFormDraft)
            val remainingDraft = if (editsDuringSave) afterWrite?.toWorkingDraft() else null
            // Refresh originBaselineModifiedMillis BEFORE clearing isSaving so an immediate second save
            // never compares against the stale pre-save timestamp (#40).
            checkpointer.onSavedToOrigin(savedDocument, remainingDraft)
            var stillDirty = false
            updateLoaded { current ->
                // Edits made while the write was running are not in the file: stay dirty.
                val docChanged = current.document != savedDocument
                val nextState = current.copy(
                    isSaving = false,
                    isDirty = docChanged,
                    history = current.history.savedAs(savedDocument),
                )
                stillDirty = nextState.hasUnsavedChanges
                nextState
            }
            _sideEffects.trySend(BaseStudioSideEffect.ShowSavedNotice)
            if (closeOnSuccess) {
                if (stillDirty) {
                    updateLoaded { it.copy(showUnsavedChangesDialog = true) }
                } else {
                    closeSessionCleanAndFinish()
                }
            }
        }
    }

    private fun saveDatabaseAs(targetUri: DocumentUri) {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        if (loaded.isSaving) return
        editLoaded { it }
        val snapshot = (_uiState.value as? BaseStudioUiState.Loaded ?: return).document
        updateLoaded { it.copy(isSaving = true) }
        viewModelScope.launchReporting(
            onFailure = { failure ->
                updateLoaded { it.copy(isSaving = false) }
                val detail = failure.message?.takeIf { it.isNotBlank() }
                _sideEffects.trySend(
                    if (detail != null) {
                        BaseStudioSideEffect.ShowMessage(R.string.base_error_save_detail, detail)
                    } else {
                        BaseStudioSideEffect.ShowMessage(R.string.base_error_save)
                    },
                )
            },
        ) {
            repository.saveDatabaseAs(snapshot, targetUri).getOrThrow()
            updateLoaded { it.copy(isSaving = false) }
            _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_saved_as_notice))
        }
    }

    private fun onSaveFailed(failure: Throwable, closeAfterSave: Boolean) {
        val conflict = if (failure is OdbOriginChangedException) BaseOriginConflict(closeAfterSave) else null
        updateLoaded { it.copy(isSaving = false, originConflict = conflict) }
        checkpointer.syncSchedule()
        if (conflict != null) return
        val detail = failure.message?.takeIf { it.isNotBlank() }
        _sideEffects.trySend(
            if (detail != null) {
                BaseStudioSideEffect.ShowMessage(R.string.base_error_save_detail, detail)
            } else {
                BaseStudioSideEffect.ShowMessage(R.string.base_error_save)
            },
        )
    }

    private fun mutateTable(tableName: String, transform: (OdbTableData) -> OdbTableData) {
        editLoaded { loaded ->
            val nextTables = loaded.document.tables.map { table ->
                if (table.name.equals(tableName, ignoreCase = true)) transform(table) else table
            }
            loaded.copy(
                document = loaded.document.copy(tables = nextTables),
                isDirty = true,
            )
        }
        checkpointer.syncSchedule()
    }

    private fun executeSqlAsync(
        sql: String,
        updateDraft: Boolean,
        allowMutation: Boolean,
    ) {
        sqlJob?.cancel()
        sqlJob = viewModelScope.launchReporting(
            onFailure = { failure ->
                val result = OdbSqlQueryResult(sql = sql, message = failure.message.orEmpty(), isError = true)
                updateLoaded { it.copy(lastQueryResult = result) }
            },
        ) {
            val snapshot = (_uiState.value as? BaseStudioUiState.Loaded)?.document ?: return@launchReporting
            val (updatedDoc, result) = withContext(defaultDispatcher) {
                repository.executeSql(snapshot, sql)
            }
            val mutated = !result.isError && updatedDoc.tables != snapshot.tables
            var appliedMutation = false
            updateLoaded { current ->
                if (mutated) {
                    // Computed from [snapshot]: applying it would drop edits made while it ran.
                    appliedMutation = allowMutation && current.document == snapshot && !current.hasUnsavedFormDraft
                    // No result either: an earlier "1 row updated" would read as this statement's outcome.
                    if (!appliedMutation) return@updateLoaded current.copy(lastQueryResult = null)
                    current.copy(
                        document = updatedDoc,
                        lastQueryResult = result,
                        isDirty = true,
                        formFieldDraft = null,
                    )
                } else {
                    current.copy(
                        sqlDraft = if (updateDraft) sql else current.sqlDraft,
                        lastQueryResult = result,
                    )
                }
            }
            if (appliedMutation) {
                checkpointer.syncSchedule()
            } else if (mutated) {
                _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_sql_not_applied_notice))
            }
        }
    }

    private fun recomputeReportSummariesAsync() {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        val activeReport = loaded.document.reports.firstOrNull { it.id == loaded.selectedReportId }
            ?: loaded.document.reports.firstOrNull()
        val sourceTable = activeReport?.let { rep ->
            loaded.document.tables.firstOrNull { it.name.equals(rep.sourceTableOrQuery, ignoreCase = true) }
        } ?: loaded.activeTable
        if (sourceTable == null) {
            updateLoaded { it.copy(reportColumnSummaries = emptyList()) }
            return
        }
        val expectedReportId = activeReport?.id
        reportSummaryJob?.cancel()
        reportSummaryJob = viewModelScope.launchReporting(onFailure = {}) {
            val summaries = withContext(defaultDispatcher) {
                buildList {
                    sourceTable.columns.forEachIndexed { colIdx, col ->
                        if (col.isPrimaryKey || !OdbSqlEngine.isNumericColumn(sourceTable, colIdx)) return@forEachIndexed
                        var count = 0
                        var sum = 0.0
                        for (row in sourceTable.rows) {
                            val parsed = row.getOrNull(colIdx)?.let(OdbSqlEngine::parseExactNumber)?.toDouble()
                            if (parsed != null && parsed.isFinite()) {
                                sum += parsed
                                count++
                            }
                        }
                        if (count > 0) {
                            add(BaseReportColumnSummary(columnName = col.name, sum = sum, average = sum / count))
                        }
                    }
                }
            }
            updateLoaded { current ->
                val currentReport = current.document.reports.firstOrNull { it.id == current.selectedReportId }
                    ?: current.document.reports.firstOrNull()
                if (currentReport?.id != expectedReportId) return@updateLoaded current
                current.copy(reportColumnSummaries = summaries)
            }
        }
    }

    override fun onCleared() {
        releaseSessionOnTeardown()
        super.onCleared()
    }

    internal fun releaseSessionOnTeardown() = checkpointer.releaseOnTeardown()

    /**
     * [updateLoaded] for changes that move the form to another record or rewrite the tables: fields
     * typed without "save record" are first written into the record they belong to, not dropped.
     */
    private fun editLoaded(transform: (BaseStudioUiState.Loaded) -> BaseStudioUiState.Loaded) =
        updateLoaded { transform(commitPendingFormDraft(it)) }

    /** Every change of the database's content becomes a step that can be undone. */
    private fun updateLoaded(transform: (BaseStudioUiState.Loaded) -> BaseStudioUiState.Loaded) {
        _uiState.update { current ->
            if (current !is BaseStudioUiState.Loaded) return@update current
            val next = transform(current)
            if (next.document === current.document || next.document == current.document) return@update next
            next.copy(history = next.history.recorded(current.document))
        }
    }

    companion object {
        const val AUTO_CHECKPOINT_IDLE_DELAY_MS: Long = 5_000L
    }
}
