package com.libreproject.feature.basestudio

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.common.DefaultDispatcher
import com.libreproject.core.data.OdbDatabaseRepository
import com.libreproject.core.data.OdbWorkingCopyStore
import com.libreproject.core.data.OdbWorkingDraft
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbSqlQueryResult
import com.libreproject.core.model.OdbTableData
import com.libreproject.core.model.SessionId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class BaseStudioTab {
    TABLES,
    SQL_QUERIES,
    FORMS,
    REPORTS,
}

@Immutable
sealed interface BaseStudioUiState {
    data object Loading : BaseStudioUiState
    /** [message] is the technical cause when known; the screen shows a localized fallback otherwise. */
    data class Error(val message: String?) : BaseStudioUiState
    data class Loaded(
        val document: OdbDatabaseDocument,
        val activeTab: BaseStudioTab = BaseStudioTab.TABLES,
        val selectedTableName: String = "",
        val sqlDraft: String = "",
        val lastQueryResult: OdbSqlQueryResult? = null,
        val selectedFormId: String? = null,
        val activeFormRecordIndex: Int = 0,
        /** Unsubmitted field edits typed into the active form record; included in unsaved-change checks. */
        val formFieldDraft: List<String>? = null,
        val selectedReportId: String? = null,
        val isDirty: Boolean = false,
        val isSaving: Boolean = false,
        /** Shown when leaving with unsaved edits: save, discard or keep editing. */
        val showUnsavedChangesDialog: Boolean = false,
    ) : BaseStudioUiState {
        val activeTable: OdbTableData?
            get() = document.tables.firstOrNull { it.name.equals(selectedTableName, ignoreCase = true) }
                ?: document.tables.firstOrNull()

        val activeFormBoundTable: OdbTableData?
            get() {
                val form = document.forms.firstOrNull { it.id == selectedFormId } ?: document.forms.firstOrNull()
                return form?.let { f ->
                    document.tables.firstOrNull { it.name.equals(f.boundTable, ignoreCase = true) }
                } ?: activeTable
            }

        val hasUnsavedFormDraft: Boolean
            get() {
                val draft = formFieldDraft ?: return false
                val table = activeFormBoundTable ?: return false
                val idx = activeFormRecordIndex.coerceIn(0, (table.rows.size - 1).coerceAtLeast(0))
                val committed = table.rows.getOrNull(idx) ?: List(table.columns.size) { "" }
                val normalizedCommitted = List(table.columns.size) { c -> committed.getOrElse(c) { "" } }
                val normalizedDraft = List(table.columns.size) { c -> draft.getOrElse(c) { "" } }
                return normalizedDraft != normalizedCommitted
            }

        val hasUnsavedChanges: Boolean
            get() = isDirty || hasUnsavedFormDraft

        fun displayedFormFieldValues(table: OdbTableData, recordIndex: Int): List<String> {
            val source = formFieldDraft ?: table.rows.getOrNull(recordIndex)
            return List(table.columns.size) { c -> source?.getOrElse(c) { "" }.orEmpty() }
        }
    }
}

sealed interface BaseStudioIntent {
    data class Load(val uri: DocumentUri) : BaseStudioIntent
    data class SelectTab(val tab: BaseStudioTab) : BaseStudioIntent
    data class SelectTable(val tableName: String) : BaseStudioIntent
    data class AddTableRow(val tableName: String, val values: List<String>) : BaseStudioIntent
    data class UpdateTableRow(val tableName: String, val rowIndex: Int, val values: List<String>) : BaseStudioIntent
    data class DeleteTableRow(val tableName: String, val rowIndex: Int) : BaseStudioIntent
    data class CreateTable(val tableName: String, val columnNames: List<String>) : BaseStudioIntent
    data class UpdateSqlDraft(val sql: String) : BaseStudioIntent
    data object RunSqlQuery : BaseStudioIntent
    data class LoadSavedQuery(val query: OdbSavedQuery) : BaseStudioIntent
    data class SaveCurrentQuery(val queryName: String) : BaseStudioIntent
    data class SelectForm(val formId: String) : BaseStudioIntent
    data class NavigateFormRecord(val recordIndex: Int) : BaseStudioIntent
    data class UpdateFormField(
        val tableName: String,
        val recordIndex: Int,
        val columnIndex: Int,
        val value: String,
    ) : BaseStudioIntent
    data class SaveFormRecord(val tableName: String, val recordIndex: Int, val values: List<String>) : BaseStudioIntent
    data class AppendFormRecord(val tableName: String, val values: List<String>) : BaseStudioIntent
    data class SelectReport(val reportId: String) : BaseStudioIntent
    data object SaveDatabase : BaseStudioIntent
    /** Triggered on `ON_STOP` so unsaved Base edits are checkpointed before Android can kill the process. */
    data object OnAppBackgrounded : BaseStudioIntent

    /** Back gesture / toolbar back: closes directly when clean, otherwise asks first. */
    data object RequestClose : BaseStudioIntent
    data object SaveAndClose : BaseStudioIntent
    data object DiscardAndClose : BaseStudioIntent
    data object DismissUnsavedChangesDialog : BaseStudioIntent
}

sealed interface BaseStudioSideEffect {
    data object ShowSavedNotice : BaseStudioSideEffect
    /** A localized message; [arg] fills its `%1$s` placeholder when the string has one. */
    data class ShowMessage(@StringRes val messageRes: Int, val arg: String? = null) : BaseStudioSideEffect
    data object CloseStudio : BaseStudioSideEffect
}

@HiltViewModel
class BaseStudioViewModel @Inject constructor(
    private val repository: OdbDatabaseRepository,
    private val workingCopyStore: OdbWorkingCopyStore,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private var sqlJob: Job? = null
    private var idleCheckpointJob: Job? = null

    /** The database this ViewModel holds (or is loading); survives Activity recreation with it. */
    private var requestedUri: DocumentUri? = null
    private var activeSessionId: SessionId? = null
    private var originBaselineModifiedMillis: Long = 0L
    private var lastCheckpointedDraft: OdbWorkingDraft? = null
    private var sessionClosedCleanly: Boolean = false

    private val _uiState = MutableStateFlow<BaseStudioUiState>(BaseStudioUiState.Loading)
    val uiState: StateFlow<BaseStudioUiState> = _uiState.asStateFlow()

    private val _sideEffects = Channel<BaseStudioSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<BaseStudioSideEffect> = _sideEffects.receiveAsFlow()

    fun onIntent(intent: BaseStudioIntent) {
        when (intent) {
            is BaseStudioIntent.Load -> loadDatabase(intent.uri)
            is BaseStudioIntent.SelectTab -> updateLoaded { it.copy(activeTab = intent.tab) }
            is BaseStudioIntent.SelectTable -> updateLoaded {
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
                updateLoaded { loaded ->
                    if (loaded.document.tables.any { it.name.equals(cleanName, ignoreCase = true) }) {
                        _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_error_table_exists, cleanName))
                        return@updateLoaded loaded
                    }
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
                syncDraftCheckpointSchedule()
            }
            is BaseStudioIntent.UpdateSqlDraft -> {
                updateLoaded { it.copy(sqlDraft = intent.sql) }
                if ((_uiState.value as? BaseStudioUiState.Loaded)?.hasUnsavedChanges == true) {
                    syncDraftCheckpointSchedule()
                }
            }
            BaseStudioIntent.RunSqlQuery -> {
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
                    val nextQueries = loaded.document.savedQueries.filterNot {
                        it.name.equals(cleanName, ignoreCase = true)
                    } + OdbSavedQuery(cleanName, sql)
                    loaded.copy(
                        document = loaded.document.copy(
                            savedQueries = nextQueries,
                            summary = loaded.document.summary.copy(queryEntries = nextQueries.map { it.name }),
                        ),
                        isDirty = true,
                    )
                }
                syncDraftCheckpointSchedule()
            }
            is BaseStudioIntent.SelectForm -> {
                updateLoaded {
                    it.copy(selectedFormId = intent.formId, activeFormRecordIndex = 0, formFieldDraft = null)
                }
                syncDraftCheckpointSchedule()
            }
            is BaseStudioIntent.NavigateFormRecord -> {
                updateLoaded {
                    it.copy(activeFormRecordIndex = intent.recordIndex.coerceAtLeast(0), formFieldDraft = null)
                }
                syncDraftCheckpointSchedule()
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
                    val nextDraft = normalizeRow(loaded.formFieldDraft ?: committed, table.columns.size).toMutableList()
                    nextDraft[intent.columnIndex] = intent.value
                    loaded.copy(
                        formFieldDraft = if (nextDraft == committed) null else nextDraft,
                    )
                }
                syncDraftCheckpointSchedule()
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
            BaseStudioIntent.OnAppBackgrounded -> checkpointOnBackground()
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
        idleCheckpointJob?.cancel()
        idleCheckpointJob = null
        lastCheckpointedDraft = null
        sessionClosedCleanly = true
        val sessionId = activeSessionId
        val uri = requestedUri
        if (sessionId != null && uri != null) {
            val title = (_uiState.value as? BaseStudioUiState.Loaded)?.document?.summary?.displayName.orEmpty()
            workingCopyStore.releaseSessionInBackground(
                sessionId = sessionId,
                originUri = uri,
                displayName = title,
                originBaselineModifiedMillis = originBaselineModifiedMillis,
                unsavedDraft = null,
            )
        }
        _sideEffects.trySend(BaseStudioSideEffect.CloseStudio)
    }

    private fun loadDatabase(uri: DocumentUri) {
        // The screen asks again for the same database after every Activity recreation (rotation,
        // theme change); reloading from the origin would throw away the unsaved edits held here.
        // Only a failed load is retried.
        if (uri == requestedUri && _uiState.value !is BaseStudioUiState.Error) return
        requestedUri = uri
        sqlJob?.cancel()
        idleCheckpointJob?.cancel()
        idleCheckpointJob = null
        sessionClosedCleanly = false
        viewModelScope.launch {
            _uiState.value = BaseStudioUiState.Loading
            repository.openDatabase(uri)
                .onSuccess { originDoc ->
                    val acquired = workingCopyStore.openOrRecoverSession(uri, originDoc)
                    activeSessionId = acquired.sessionId
                    originBaselineModifiedMillis = acquired.originBaselineModifiedMillis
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
                        selectedReportId = selectedReportId,
                        isDirty = tablesOrQueriesChanged || (acquired.recoveredFromCrash && recoveredFormDraft == null),
                    )
                    lastCheckpointedDraft = draft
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
                .onFailure { err ->
                    _uiState.value = BaseStudioUiState.Error(err.message)
                }
        }
    }

    private fun persistCurrentDatabase(closeOnSuccess: Boolean) {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        if (loaded.isSaving) return
        val committedState = commitPendingFormDraft(loaded)
        if (committedState !== loaded) {
            _uiState.value = committedState
        }
        val savedDocument = committedState.document
        idleCheckpointJob?.cancel()
        idleCheckpointJob = null
        viewModelScope.launch {
            updateLoaded { it.copy(isSaving = true) }
            repository.saveDatabase(savedDocument)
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
                    val sessionId = activeSessionId
                    if (sessionId != null) {
                        originBaselineModifiedMillis = workingCopyStore.markSavedToOrigin(
                            sessionId = sessionId,
                            originUri = savedDocument.uri,
                            displayName = savedDocument.summary.displayName,
                            remainingUnsavedDraft = remainingDraft,
                        )
                    }
                    lastCheckpointedDraft = remainingDraft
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
                    updateLoaded { it.copy(isSaving = false) }
                    syncDraftCheckpointSchedule()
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

    private fun commitPendingFormDraft(loaded: BaseStudioUiState.Loaded): BaseStudioUiState.Loaded {
        val draft = loaded.formFieldDraft ?: return loaded
        if (!loaded.hasUnsavedFormDraft) return loaded.copy(formFieldDraft = null)
        val table = loaded.activeFormBoundTable ?: return loaded.copy(formFieldDraft = null)
        val idx = loaded.activeFormRecordIndex.coerceIn(0, (table.rows.size - 1).coerceAtLeast(0))
        val normalized = normalizeRow(draft, table.columns.size)
        val nextTables = loaded.document.tables.map { t ->
            if (!t.name.equals(table.name, ignoreCase = true)) {
                t
            } else if (idx in t.rows.indices) {
                val updated = t.rows.toMutableList()
                updated[idx] = normalized
                t.copy(rows = updated)
            } else {
                t.copy(rows = t.rows + listOf(normalized))
            }
        }
        return loaded.copy(
            document = loaded.document.copy(tables = nextTables),
            formFieldDraft = null,
            isDirty = true,
        )
    }

    private fun mutateTable(tableName: String, transform: (OdbTableData) -> OdbTableData) {
        updateLoaded { loaded ->
            val nextTables = loaded.document.tables.map { table ->
                if (table.name.equals(tableName, ignoreCase = true)) transform(table) else table
            }
            loaded.copy(
                document = loaded.document.copy(tables = nextTables),
                formFieldDraft = null,
                isDirty = true,
            )
        }
        syncDraftCheckpointSchedule()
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
            var appliedMutation = false
            updateLoaded { current ->
                if (allowMutation) {
                    val mutated = !result.isError && updatedDoc.tables != snapshot.tables
                    val canApplyMutation = mutated && current.document == snapshot
                    appliedMutation = canApplyMutation
                    current.copy(
                        document = if (canApplyMutation) updatedDoc else current.document,
                        lastQueryResult = result,
                        isDirty = current.isDirty || canApplyMutation,
                        formFieldDraft = if (canApplyMutation) null else current.formFieldDraft,
                    )
                } else {
                    current.copy(
                        sqlDraft = if (updateDraft) sql else current.sqlDraft,
                        lastQueryResult = result,
                    )
                }
            }
            if (appliedMutation) {
                syncDraftCheckpointSchedule()
            }
        }
    }

    private fun syncDraftCheckpointSchedule() {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        val sessionId = activeSessionId ?: return
        val uri = requestedUri ?: return
        if (!loaded.hasUnsavedChanges) {
            idleCheckpointJob?.cancel()
            idleCheckpointJob = null
            if (lastCheckpointedDraft != null) {
                lastCheckpointedDraft = null
                viewModelScope.launch {
                    workingCopyStore.clearDraftWhileOpen(sessionId, uri)
                }
            }
            return
        }
        idleCheckpointJob?.cancel()
        idleCheckpointJob = viewModelScope.launch {
            delay(AUTO_CHECKPOINT_IDLE_DELAY_MS)
            val current = _uiState.value as? BaseStudioUiState.Loaded ?: return@launch
            if (!current.hasUnsavedChanges || sessionClosedCleanly) return@launch
            val draft = current.toWorkingDraft()
            if (draft == lastCheckpointedDraft) return@launch
            workingCopyStore.checkpointDraft(
                sessionId = sessionId,
                originUri = uri,
                displayName = current.document.summary.displayName,
                originBaselineModifiedMillis = originBaselineModifiedMillis,
                draft = draft,
            ).onSuccess {
                lastCheckpointedDraft = draft
            }
        }
    }

    private fun checkpointOnBackground() {
        idleCheckpointJob?.cancel()
        idleCheckpointJob = null
        if (sessionClosedCleanly) return
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        val sessionId = activeSessionId ?: return
        val uri = requestedUri ?: return
        if (!loaded.hasUnsavedChanges) return
        val draft = loaded.toWorkingDraft()
        if (draft == lastCheckpointedDraft) return
        lastCheckpointedDraft = draft
        workingCopyStore.checkpointDraftInBackground(
            sessionId = sessionId,
            originUri = uri,
            displayName = loaded.document.summary.displayName,
            originBaselineModifiedMillis = originBaselineModifiedMillis,
            draft = draft,
        )
    }

    override fun onCleared() {
        releaseSessionOnTeardown()
        super.onCleared()
    }

    /**
     * Hands the Base session to [OdbWorkingCopyStore]'s process-scoped teardown instead of blocking
     * the main thread. Unsaved edits are checkpointed as `STATE_CLOSED_UNFLUSHED` for recovery.
     */
    internal fun releaseSessionOnTeardown() {
        idleCheckpointJob?.cancel()
        idleCheckpointJob = null
        if (sessionClosedCleanly) return
        val sessionId = activeSessionId ?: return
        val uri = requestedUri ?: return
        val loaded = _uiState.value as? BaseStudioUiState.Loaded
        val unsavedDraft = loaded?.takeIf { it.hasUnsavedChanges }?.toWorkingDraft()
        workingCopyStore.releaseSessionInBackground(
            sessionId = sessionId,
            originUri = uri,
            displayName = loaded?.document?.summary?.displayName.orEmpty(),
            originBaselineModifiedMillis = originBaselineModifiedMillis,
            unsavedDraft = unsavedDraft,
        )
    }

    private fun BaseStudioUiState.Loaded.toWorkingDraft(): OdbWorkingDraft = OdbWorkingDraft(
        tables = document.tables,
        savedQueries = document.savedQueries,
        selectedTableName = selectedTableName,
        sqlDraft = sqlDraft,
        selectedFormId = selectedFormId,
        activeFormRecordIndex = activeFormRecordIndex,
        formFieldDraft = formFieldDraft,
        selectedReportId = selectedReportId,
    )

    private fun updateLoaded(transform: (BaseStudioUiState.Loaded) -> BaseStudioUiState.Loaded) {
        _uiState.update { current ->
            if (current is BaseStudioUiState.Loaded) transform(current) else current
        }
    }

    private fun normalizeRow(values: List<String>, colCount: Int): List<String> =
        List(colCount) { idx -> values.getOrElse(idx) { "" } }

    companion object {
        const val AUTO_CHECKPOINT_IDLE_DELAY_MS: Long = 5_000L
    }
}

/**
 * Sanitizes a user-supplied table or column name while preserving Unicode letters (e.g. Hangul)
 * and digits. Rejects names containing no letter or digit so blank/punctuation-only input cannot
 * become `"___"`.
 */
internal fun sanitizeSqlIdentifier(raw: String): String {
    val cleaned = raw.trim().replace(SQL_IDENTIFIER_DISALLOWED_REGEX, "_")
    if (cleaned.isEmpty() || cleaned.all { it == '_' }) return ""
    return if (cleaned.first().isDigit()) "_$cleaned" else cleaned
}

private val SQL_IDENTIFIER_DISALLOWED_REGEX = Regex("[^\\p{L}\\p{N}_]")

/**
 * Returns `true` strictly for a single read-only `SELECT` query (ignoring leading whitespace and
 * SQL comments, and rejecting chained `;` statements or DML/DDL such as INSERT/UPDATE/DELETE/CREATE).
 */
internal fun isReadOnlySelectSql(sql: String): Boolean {
    var i = 0
    val n = sql.length
    while (i < n) {
        while (i < n && sql[i].isWhitespace()) i++
        if (i + 1 < n && sql[i] == '-' && sql[i + 1] == '-') {
            i += 2
            while (i < n && sql[i] != '\n') i++
        } else if (i + 1 < n && sql[i] == '/' && sql[i + 1] == '*') {
            val end = sql.indexOf("*/", i + 2)
            if (end < 0) return false
            i = end + 2
        } else {
            break
        }
    }
    if (i >= n) return false
    val kwStart = i
    while (i < n && sql[i].isLetter()) i++
    val firstKeyword = sql.substring(kwStart, i)
    if (!firstKeyword.equals("SELECT", ignoreCase = true)) return false
    if (i < n && !sql[i].isWhitespace()) return false

    // Reject multi-statement scripts (any non-whitespace/comment tokens after a semicolon outside quotes).
    var inSingle = false
    var inDouble = false
    var idx = i
    while (idx < n) {
        val c = sql[idx]
        when {
            inSingle -> {
                if (c == '\'') {
                    if (idx + 1 < n && sql[idx + 1] == '\'') idx++ else inSingle = false
                }
            }
            inDouble -> {
                if (c == '"') {
                    if (idx + 1 < n && sql[idx + 1] == '"') idx++ else inDouble = false
                }
            }
            c == '\'' -> inSingle = true
            c == '"' -> inDouble = true
            c == ';' -> {
                val tail = sql.substring(idx + 1).trim()
                if (tail.isNotEmpty()) return false
            }
        }
        idx++
    }
    return true
}
