package com.libreproject.feature.basestudio

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.data.OdbDatabaseRepository
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbSqlQueryResult
import com.libreproject.core.model.OdbTableData
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
        val selectedReportId: String? = null,
        val isDirty: Boolean = false,
        val isSaving: Boolean = false,
        /** Shown when leaving with unsaved edits: save, discard or keep editing. */
        val showUnsavedChangesDialog: Boolean = false,
    ) : BaseStudioUiState {
        val activeTable: OdbTableData?
            get() = document.tables.firstOrNull { it.name.equals(selectedTableName, ignoreCase = true) }
                ?: document.tables.firstOrNull()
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
    data class SaveFormRecord(val tableName: String, val recordIndex: Int, val values: List<String>) : BaseStudioIntent
    data class AppendFormRecord(val tableName: String, val values: List<String>) : BaseStudioIntent
    data class SelectReport(val reportId: String) : BaseStudioIntent
    data object SaveDatabase : BaseStudioIntent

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
) : ViewModel() {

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
                val cleanName = intent.tableName.trim().replace(Regex("[^A-Za-z0-9_]"), "_")
                val cols = intent.columnNames.map { it.trim().replace(Regex("[^A-Za-z0-9_]"), "_") }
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
            }
            is BaseStudioIntent.UpdateSqlDraft -> updateLoaded { it.copy(sqlDraft = intent.sql) }
            BaseStudioIntent.RunSqlQuery -> {
                updateLoaded { loaded ->
                    val (updatedDoc, result) = repository.executeSql(loaded.document, loaded.sqlDraft)
                    val mutated = !result.isError && updatedDoc.tables != loaded.document.tables
                    loaded.copy(
                        document = updatedDoc,
                        lastQueryResult = result,
                        isDirty = loaded.isDirty || mutated,
                    )
                }
            }
            is BaseStudioIntent.LoadSavedQuery -> updateLoaded {
                val (updatedDoc, result) = repository.executeSql(it.document, intent.query.sql)
                it.copy(
                    document = updatedDoc,
                    sqlDraft = intent.query.sql,
                    lastQueryResult = result,
                )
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
            }
            is BaseStudioIntent.SelectForm -> updateLoaded {
                it.copy(selectedFormId = intent.formId, activeFormRecordIndex = 0)
            }
            is BaseStudioIntent.NavigateFormRecord -> updateLoaded {
                it.copy(activeFormRecordIndex = intent.recordIndex.coerceAtLeast(0))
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
                    loaded.copy(activeFormRecordIndex = (rowsCount - 1).coerceAtLeast(0))
                }
            }
            is BaseStudioIntent.SelectReport -> updateLoaded { it.copy(selectedReportId = intent.reportId) }
            BaseStudioIntent.SaveDatabase -> persistCurrentDatabase(closeOnSuccess = false)
            BaseStudioIntent.RequestClose -> requestClose()
            BaseStudioIntent.SaveAndClose -> {
                updateLoaded { it.copy(showUnsavedChangesDialog = false) }
                persistCurrentDatabase(closeOnSuccess = true)
            }
            BaseStudioIntent.DiscardAndClose -> {
                updateLoaded { it.copy(showUnsavedChangesDialog = false) }
                _sideEffects.trySend(BaseStudioSideEffect.CloseStudio)
            }
            BaseStudioIntent.DismissUnsavedChangesDialog -> updateLoaded { it.copy(showUnsavedChangesDialog = false) }
        }
    }

    private fun requestClose() {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded
        when {
            loaded == null -> _sideEffects.trySend(BaseStudioSideEffect.CloseStudio)
            // Leaving now could cancel the write half-way; let it finish first.
            loaded.isSaving -> _sideEffects.trySend(BaseStudioSideEffect.ShowMessage(R.string.base_notice_saving_wait))
            loaded.isDirty -> updateLoaded { it.copy(showUnsavedChangesDialog = true) }
            else -> _sideEffects.trySend(BaseStudioSideEffect.CloseStudio)
        }
    }

    private fun loadDatabase(uri: DocumentUri) {
        viewModelScope.launch {
            _uiState.value = BaseStudioUiState.Loading
            repository.openDatabase(uri)
                .onSuccess { doc ->
                    val firstTable = doc.tables.firstOrNull()?.name.orEmpty()
                    val initialSql = doc.savedQueries.firstOrNull()?.sql
                        ?: if (firstTable.isNotEmpty()) "SELECT * FROM $firstTable" else ""
                    _uiState.value = BaseStudioUiState.Loaded(
                        document = doc,
                        selectedTableName = firstTable,
                        sqlDraft = initialSql,
                        selectedFormId = doc.forms.firstOrNull()?.id,
                        selectedReportId = doc.reports.firstOrNull()?.id,
                    )
                }
                .onFailure { err ->
                    _uiState.value = BaseStudioUiState.Error(err.message)
                }
        }
    }

    private fun persistCurrentDatabase(closeOnSuccess: Boolean) {
        val loaded = _uiState.value as? BaseStudioUiState.Loaded ?: return
        if (loaded.isSaving) return
        val savedDocument = loaded.document
        viewModelScope.launch {
            updateLoaded { it.copy(isSaving = true) }
            repository.saveDatabase(savedDocument)
                .onSuccess {
                    var stillDirty = false
                    updateLoaded { current ->
                        // Edits made while the write was running are not in the file: stay dirty.
                        stillDirty = current.document != savedDocument
                        current.copy(isSaving = false, isDirty = stillDirty)
                    }
                    _sideEffects.trySend(BaseStudioSideEffect.ShowSavedNotice)
                    if (closeOnSuccess) {
                        if (stillDirty) {
                            updateLoaded { it.copy(showUnsavedChangesDialog = true) }
                        } else {
                            _sideEffects.trySend(BaseStudioSideEffect.CloseStudio)
                        }
                    }
                }
                .onFailure { err ->
                    updateLoaded { it.copy(isSaving = false) }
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
        updateLoaded { loaded ->
            val nextTables = loaded.document.tables.map { table ->
                if (table.name.equals(tableName, ignoreCase = true)) transform(table) else table
            }
            loaded.copy(
                document = loaded.document.copy(tables = nextTables),
                isDirty = true,
            )
        }
    }

    private fun updateLoaded(transform: (BaseStudioUiState.Loaded) -> BaseStudioUiState.Loaded) {
        _uiState.update { current ->
            if (current is BaseStudioUiState.Loaded) transform(current) else current
        }
    }

    private fun normalizeRow(values: List<String>, colCount: Int): List<String> =
        List(colCount) { idx -> values.getOrElse(idx) { "" } }
}
