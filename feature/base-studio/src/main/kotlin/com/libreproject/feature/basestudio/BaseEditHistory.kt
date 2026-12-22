package com.libreproject.feature.basestudio

import com.libreproject.core.model.OdbDatabaseDocument

/**
 * Earlier and undone contents of the open database, newest last. Contents are immutable and share
 * their rows, so a step costs little more than the list of the table it changed.
 *
 * Compared by identity on purpose: comparing two states must not walk through every kept content.
 */
class BaseEditHistory private constructor(
    private val earlier: List<OdbDatabaseDocument>,
    private val undone: List<OdbDatabaseDocument>,
    /** What the file holds, as far as known: reaching it again leaves nothing to save. */
    private val saved: OdbDatabaseDocument?,
) {
    constructor(saved: OdbDatabaseDocument? = null) : this(emptyList(), emptyList(), saved)

    val canUndo: Boolean get() = earlier.isNotEmpty()
    val canRedo: Boolean get() = undone.isNotEmpty()

    fun recorded(previous: OdbDatabaseDocument) =
        BaseEditHistory((earlier + previous).takeLast(MAX_STEPS), emptyList(), saved)

    fun savedAs(document: OdbDatabaseDocument) = BaseEditHistory(earlier, undone, document)

    fun undo(loaded: BaseStudioUiState.Loaded): BaseStudioUiState.Loaded {
        val target = earlier.lastOrNull() ?: return loaded
        return loaded.showing(target, BaseEditHistory(earlier.dropLast(1), undone + loaded.document, saved))
    }

    fun redo(loaded: BaseStudioUiState.Loaded): BaseStudioUiState.Loaded {
        val target = undone.lastOrNull() ?: return loaded
        return loaded.showing(target, BaseEditHistory(earlier + loaded.document, undone.dropLast(1), saved))
    }

    private fun BaseStudioUiState.Loaded.showing(
        target: OdbDatabaseDocument,
        history: BaseEditHistory,
    ): BaseStudioUiState.Loaded {
        // Undoing in a table that is not on screen would look as if nothing happened.
        val changedTable = target.tables.firstOrNull { table -> document.tables.none { it == table } }?.name
        val selected = changedTable
            ?: selectedTableName.takeIf { name -> target.tables.any { it.name.equals(name, ignoreCase = true) } }
            ?: target.tables.firstOrNull()?.name.orEmpty()
        return copy(
            document = target,
            history = history,
            selectedTableName = selected,
            formFieldDraft = null,
            // It describes contents that are gone.
            lastQueryResult = null,
            isDirty = target != saved,
        )
    }

    private companion object {
        const val MAX_STEPS = 50
    }
}
