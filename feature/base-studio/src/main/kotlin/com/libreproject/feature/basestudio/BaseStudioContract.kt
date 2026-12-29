package com.libreproject.feature.basestudio

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.libreproject.core.data.CsvContent
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbSqlQueryResult
import com.libreproject.core.model.OdbTableData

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
        /** The table [formFieldDraft] was typed for; meaningless without a draft. */
        val formDraftTable: String? = null,
        val selectedReportId: String? = null,
        /** Precomputed numeric column aggregates for the active report, computed off the main thread (#53). */
        val reportColumnSummaries: List<BaseReportColumnSummary> = emptyList(),
        val isDirty: Boolean = false,
        val isSaving: Boolean = false,
        /** `true` when the latest crash-recovery draft checkpoint failed so the user is warned (#38). */
        val draftCheckpointFailed: Boolean = false,
        /** Shown when leaving with unsaved edits: save, discard or keep editing. */
        val showUnsavedChangesDialog: Boolean = false,
        /** Set when a save found the `.odb` changed elsewhere: overwrite it, reload it or keep editing. */
        val originConflict: BaseOriginConflict? = null,
        val history: BaseEditHistory = BaseEditHistory(),
        /** A CSV file that was read and waits for the user to say where its records go. */
        val csvImport: CsvContent? = null,
    ) : BaseStudioUiState {
        val activeTable: OdbTableData?
            get() = document.tables.firstOrNull { it.name.equals(selectedTableName, ignoreCase = true) }
                ?: document.tables.firstOrNull()

        /**
         * The table the active form shows. A form without a table of its own follows the selected one,
         * but never while fields are being typed: those belong to the table they were typed for.
         */
        val activeFormBoundTable: OdbTableData?
            get() {
                val draftTable = formDraftTable?.takeIf { formFieldDraft != null }
                if (draftTable != null) {
                    document.tables.firstOrNull { it.name.equals(draftTable, ignoreCase = true) }?.let { return it }
                }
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

        val canUndo: Boolean get() = history.canUndo || hasUnsavedFormDraft

        /** Text typed since is a newer change; what was undone before it is out of reach. */
        val canRedo: Boolean get() = history.canRedo && !hasUnsavedFormDraft

        fun displayedFormFieldValues(table: OdbTableData, recordIndex: Int): List<String> {
            val source = formFieldDraft ?: table.rows.getOrNull(recordIndex)
            return List(table.columns.size) { c -> source?.getOrElse(c) { "" }.orEmpty() }
        }
    }
}

/** [closeAfterSave]: the refused save was "save and close". */
data class BaseOriginConflict(val closeAfterSave: Boolean)

@Immutable
data class BaseReportColumnSummary(
    val columnName: String,
    val sum: Double,
    val average: Double,
)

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
    data object Undo : BaseStudioIntent
    data object Redo : BaseStudioIntent

    /** Reads the picked CSV file; [ConfirmCsvImport] then says where its records go. */
    data class ReadCsv(val source: DocumentUri) : BaseStudioIntent
    data class ConfirmCsvImport(val target: CsvImportTarget, val hasHeader: Boolean) : BaseStudioIntent
    data object CancelCsvImport : BaseStudioIntent
    data class ExportCsv(val tableName: String, val target: DocumentUri) : BaseStudioIntent
    data object SaveDatabase : BaseStudioIntent
    /** Saves a copy of the database to [target] (available even when the origin `.odb` is read-only, #40). */
    data class SaveDatabaseAs(val target: DocumentUri) : BaseStudioIntent
    /** Triggered on `ON_STOP` so unsaved Base edits are checkpointed before Android can kill the process. */
    data object OnAppBackgrounded : BaseStudioIntent

    /** Back gesture / toolbar back: closes directly when clean, otherwise asks first. */
    data object RequestClose : BaseStudioIntent
    data object SaveAndClose : BaseStudioIntent
    data object DiscardAndClose : BaseStudioIntent
    data object DismissUnsavedChangesDialog : BaseStudioIntent

    /** Answers to [BaseStudioUiState.Loaded.originConflict]. */
    data object OverwriteChangedOrigin : BaseStudioIntent
    data object ReloadChangedOrigin : BaseStudioIntent
    data object DismissOriginConflict : BaseStudioIntent
}

sealed interface BaseStudioSideEffect {
    data object ShowSavedNotice : BaseStudioSideEffect
    /** A localized message; [arg] fills its `%1$s` placeholder when the string has one. */
    data class ShowMessage(@StringRes val messageRes: Int, val arg: String? = null) : BaseStudioSideEffect
    data object CloseStudio : BaseStudioSideEffect
}
