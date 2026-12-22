package com.libreproject.feature.basestudio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.common.DefaultDispatcher
import com.libreproject.core.data.OdbDatabaseRepository
import com.libreproject.core.data.OdbOriginChangedException
import com.libreproject.core.data.OdbWorkingCopyStore
import com.libreproject.core.data.OdbWorkingDraft
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbTableData
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class BaseStudioViewModel @Inject constructor(
    private val repository: OdbDatabaseRepository,
    private val workingCopyStore: OdbWorkingCopyStore,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private var sqlJob: Job? = null

    /** The database this ViewModel holds (or is loading); survives Activity recreation with it. */
    private var requestedUri: DocumentUri? = null

    private val _uiState = MutableStateFlow<BaseStudioUiState>(BaseStudioUiState.Loading)
    val uiState: StateFlow<BaseStudioUiState> = _uiState.asStateFlow()

    private val checkpointer = BaseDraftCheckpointer(workingCopyStore, viewModelScope) { _uiState.value }

    private val _sideEffects = Channel<BaseStudioSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<BaseStudioSideEffect> = _sideEffects.receiveAsFlow()

    fun onIntent(intent: BaseStudioIntent) {
        when (intent) {
            is BaseStudioIntent.Load -> loadDatabase(intent.uri)
            is BaseStudioIntent.SelectTab -> {
                // The other tabs (tables, SQL, reports) must show what was typed into the form.
                editLoaded { it.copy(activeTab = intent.tab) }
            }
            is BaseStudioIntent.SelectTable -> editLoaded {
                it.copy(selectedTableName = intent.tableName)
            }
            is BaseStudioIntent.AddTableRow -> mutateTable(intent.tableName) { table ->
                val padded = normalizeRow(intent.values, table.columns.size)
                table.copy(rows = table.rows + listOf(padded))
            }
            is BaseStudioIntent.UpdateTableRow -> mutateTable(intent.tableName) { table ->
                if (intent.rowIndex !in table.rows.indices) return@mutateTable table
                val updated = table.rows.toMutableList()
                updated[intent.rowIndex] = normalizeRow(intent.values, table.columns.size)
                table.copy(rows = updated)
            }
            is BaseStudioIntent.DeleteTableRow -> mutateTable(intent.tableName) { table ->
                if (intent.rowIndex !in table.rows.indices) return@mutateTable table
                val updated = table.rows.toMutableList().apply { removeAt(intent.rowIndex) }
                table.copy(rows = updated)
            }
            is BaseStudioIntent.CreateTable -> {
                val cleanName = sanitizeSqlIdentifier(intent.tableName)
                val cols = intent.columnNames.map(::sanitizeSqlIdentifier)
                    .filter { it.isNotEmpty() }
                    .distinct()
                if (cleanName.isEmpty() || cols.isEmpty()) return
                val existing = (_uiState.value as? BaseStudioUiState.Loaded)?.document?.tables.orEmpty()
                if (existing.any { it.name.equals(cleanName, ignoreCase = true) }) {
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_table_exists, cleanName))
                    return
                }
                editLoaded { loaded ->
                    val newTable = OdbTableData(
                        name = cleanName,
                        columns = cols.mapIndexed { idx, col -> OdbColumnSpec(col, "TEXT", isPrimaryKey = idx == 0) },
                        rows = emptyList(),
                    )
                    val nextTables = loaded.document.tables + newTable
                    loaded.copy(
                        document = loaded.document.copy(
                            tables = nextTables,
                            summary = loaded.document.summary.copy(tableEntries = nextTables.map { it.name }),
                        ),
                        selectedTableName = cleanName,
                        isDirty = true,
                    )
                }
                checkpointer.syncSchedule()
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
                mutateTable(intent.tableName) { table ->
                    if (intent.recordIndex in table.rows.indices) {
                        val updated = table.rows.toMutableList()
                        updated[intent.recordIndex] = normalizeRow(intent.values, table.columns.size)
                        table.copy(rows = updated)
                    } else {
                        table.copy(rows = table.rows + listOf(normalizeRow(intent.values, table.columns.size)))
                    }
                }
            }
            is BaseStudioIntent.AppendFormRecord -> {
                mutateTable(intent.tableName) { table ->
                    table.copy(rows = table.rows + listOf(normalizeRow(intent.values, table.columns.size)))
                }
                updateLoaded { loaded ->
                    val rowsCount = loaded.document.tables
                        .firstOrNull { it.name.equals(intent.tableName, ignoreCase = true) }
                        ?.rows?.size ?: 1
                    loaded.copy(activeFormRecordIndex = (rowsCount - 1).coerceAtLeast(0), formFieldDraft = null)
                }
            }
            is BaseStudioIntent.SelectReport -> updateLoaded { it.copy(selectedReportId = intent.reportId) }
            BaseStudioIntent.SaveDatabase -> persistCurrentDatabase(closeOnSuccess = false)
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
        checkpointer.prepareForOpening()
        viewModelScope.launch {
            _uiState.value = BaseStudioUiState.Loading
            repository.openDatabase(uri)
                .onSuccess { originDoc -> showOpenedDatabase(uri, originDoc) }
                .onFailure { err ->
                    _uiState.value = BaseStudioUiState.Error(err.message)
                }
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
        )
        _uiState.value = loadedState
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
        checkpointer.cancelIdleCheckpoint()
        _uiState.value = BaseStudioUiState.Loading
        viewModelScope.launch {
            repository.openDatabase(uri)
                .onSuccess { originDoc ->
                    checkpointer.discardDraft()
                    showOpenedDatabase(uri, originDoc)
                }
                .onFailure {
                    _uiState.value = previous.copy(originConflict = null)
                    checkpointer.syncSchedule()
                    _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_reload))
                }
        }
    }

    private fun persistCurrentDatabase(closeOnSuccess: Boolean, overwriteChangedOrigin: Boolean = false) {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        if (loaded.isSaving) return
        val committedState = commitPendingFormDraft(loaded)
        if (committedState !== loaded) {
            _uiState.value = committedState
        }
        val savedDocument = committedState.document
        checkpointer.cancelIdleCheckpoint()
        viewModelScope.launch {
            updateLoaded { it.copy(isSaving = true) }
            repository.saveDatabase(
                document = savedDocument,
                baselineOriginModifiedMillis = if (overwriteChangedOrigin) 0L else checkpointer.originBaselineModifiedMillis,
            )
                .onSuccess {
                    var stillDirty = false
                    var remainingDraft: OdbWorkingDraft? = null
                    updateLoaded { current ->
                        // Edits made while the write was running are not in the file: stay dirty.
                        val docChanged = current.document != savedDocument
                        val nextState = current.copy(isSaving = false, isDirty = docChanged)
                        stillDirty = nextState.hasUnsavedChanges
                        remainingDraft = if (stillDirty) nextState.toWorkingDraft() else null
                        nextState
                    }
                    checkpointer.onSavedToOrigin(savedDocument, remainingDraft)
                    _sideEffects.trySend(BaseStudioSideEffect.ShowSavedNotice)
                    if (closeOnSuccess) {
                        if (stillDirty) {
                            updateLoaded { it.copy(showUnsavedChangesDialog = true) }
                        } else {
                            closeSessionCleanAndFinish()
                        }
                    }
                }
                .onFailure { err ->
                    val conflict = if (err is OdbOriginChangedException) BaseOriginConflict(closeOnSuccess) else null
                    updateLoaded { it.copy(isSaving = false, originConflict = conflict) }
                    checkpointer.syncSchedule()
                    if (conflict != null) return@onFailure
                    val detail = err.message?.takeIf { it.isNotBlank() }
                    _sideEffects.trySend(
                        if (detail != null) {
                            BaseStudioSideEffect.ShowMessage(R.string.base_error_save_detail, detail)
                        } else {
                            BaseStudioSideEffect.ShowMessage(R.string.base_error_save)
                        },
                    )
                }
        }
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
        sqlJob = viewModelScope.launch {
            val snapshot = (_uiState.value as? BaseStudioUiState.Loaded)?.document ?: return@launch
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

    private fun updateLoaded(transform: (BaseStudioUiState.Loaded) -> BaseStudioUiState.Loaded) {
        _uiState.update { current ->
            if (current is BaseStudioUiState.Loaded) transform(current) else current
        }
    }

    companion object {
        const val AUTO_CHECKPOINT_IDLE_DELAY_MS: Long = 5_000L
    }
}
