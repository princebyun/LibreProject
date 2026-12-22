package com.libreproject.feature.editorshell

import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.model.CommentCommandSet
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.writer.LokSearchCommand
import com.libreproject.feature.suite.writer.buildExecuteSearchUnoArgs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Writer search & replace bar, comment threads and document comparison (track changes). */
internal class EditorWriterHandler(
    host: EditorHost,
    markModified: () -> Unit,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
) : EditorDomainHandler(host, markModified) {

    fun handle(intent: EditorIntent.Writer) {
        when (intent) {
            EditorIntent.ToggleSearchBar -> toggleSearchBar()
            is EditorIntent.UpdateSearchQuery -> updateSearchBar { it.copy(query = intent.query, notFound = false) }
            is EditorIntent.UpdateReplaceQuery -> updateSearchBar { it.copy(replaceQuery = intent.replaceQuery) }
            EditorIntent.ToggleReplaceExpanded -> updateSearchBar { it.copy(isReplaceExpanded = !it.isReplaceExpanded) }
            EditorIntent.ToggleSearchMatchCase -> updateSearchBar { it.copy(matchCase = !it.matchCase, notFound = false) }
            EditorIntent.ToggleSearchRegex -> updateSearchBar { it.copy(useRegex = !it.useRegex, notFound = false) }
            is EditorIntent.ExecuteSearch -> executeSearch(intent.backward)
            is EditorIntent.ExecuteReplace -> executeReplace(intent.replaceAll)
            is EditorIntent.SelectComment -> {
                uiState.update {
                    it.copy(
                        selectedCommentId = intent.commentId,
                        activeInspectorSheet = InspectorDeckType.COMMENTS,
                    )
                }
            }
            is EditorIntent.AddComment -> {
                if (intent.text.isBlank()) return
                postCommentCommand(UnoCommand.INSERT_ANNOTATION, mapOf("Text" to UnoArgValue.Str(intent.text)))
            }
            is EditorIntent.ReplyToComment -> {
                if (intent.text.isBlank()) return
                postCommentCommand(
                    commentCommands()?.reply ?: return,
                    mapOf(
                        "Id" to UnoArgValue.Str(intent.parentId),
                        "Text" to UnoArgValue.Str(intent.text),
                    ),
                )
            }
            is EditorIntent.ResolveComment -> {
                postCommentCommand(commentCommands()?.resolve ?: return, mapOf("Id" to UnoArgValue.Str(intent.commentId)))
            }
            is EditorIntent.DeleteComment -> {
                postCommentCommand(commentCommands()?.delete ?: return, mapOf("Id" to UnoArgValue.Str(intent.commentId)))
            }
            is EditorIntent.SettleTrackedChange -> settleTrackedChange(intent.changeId, intent.accept)
            is EditorIntent.GoToTrackedChange -> {
                val session = uiState.value.session ?: return
                postUno(
                    session,
                    UnoCommand.NEXT_TRACKED_CHANGE,
                    mapOf("NextTrackedChange" to UnoArgValue.Int32(intent.changeId.toInt())),
                )
            }
            is EditorIntent.CompareWithDocument -> compareWithSecondaryDocument(intent.compareUri)
        }
    }

    /**
     * Reads the list of tracked changes while it is on screen. Typing with recording on reports a
     * change per key, so a list already shown is read again only once that has settled.
     */
    suspend fun keepTrackedChangesCurrent() {
        uiState
            .map { state ->
                val session = state.session?.takeIf {
                    it.family.supportsTrackedChanges && state.activeInspectorSheet == InspectorDeckType.TRACK_CHANGES
                }
                session?.sessionId to state.trackChangesState.changesRevision
            }
            .distinctUntilChanged()
            .collectLatest { (sessionId, _) ->
                if (sessionId == null) return@collectLatest
                if (uiState.value.trackChangesState.changes != null) delay(CHANGES_SETTLE_MS)
                // Leaves the list as it was: the buttons above it work without it.
                val changes = gateway.trackedChanges(sessionId).getOrNull() ?: return@collectLatest
                uiState.update { current ->
                    if (current.session?.sessionId != sessionId) return@update current
                    current.copy(trackChangesState = current.trackChangesState.copy(changes = changes))
                }
            }
    }

    private fun settleTrackedChange(changeId: Long, accept: Boolean) {
        val session = editableSession() ?: return
        launchEngine {
            if (gateway.settleTrackedChange(session.sessionId, changeId, accept).getOrThrow()) markModified()
            // Not every kind of change is reported when it goes.
            uiState.update { current ->
                val state = current.trackChangesState
                current.copy(trackChangesState = state.copy(changesRevision = state.changesRevision + 1))
            }
        }
    }

    private fun toggleSearchBar() {
        uiState.update { current ->
            val next = if (current.searchBarState == null) SearchBarState() else null
            val nextOverlay = if (next == null) {
                current.selectionOverlay.copy(searchHighlightRects = emptyList())
            } else {
                current.selectionOverlay
            }
            current.copy(searchBarState = next, selectionOverlay = nextOverlay)
        }
    }

    /** Applies [transform] to the search bar, opening a default one first if none is shown. */
    private inline fun updateSearchBar(crossinline transform: (SearchBarState) -> SearchBarState) {
        uiState.update { current ->
            current.copy(searchBarState = transform(current.searchBarState ?: SearchBarState()))
        }
    }

    private fun executeSearch(backward: Boolean) {
        val session = uiState.value.session ?: return
        val sb = uiState.value.searchBarState ?: return
        if (sb.query.isEmpty()) return
        val args = buildExecuteSearchUnoArgs(
            query = sb.query,
            replaceQuery = sb.replaceQuery,
            command = LokSearchCommand.FIND,
            backward = backward,
            matchCase = sb.matchCase,
            useRegex = sb.useRegex,
        )
        postUno(session, UnoCommand.EXECUTE_SEARCH, args)
    }

    private fun executeReplace(replaceAll: Boolean) {
        val session = editableSession() ?: return
        val sb = uiState.value.searchBarState ?: return
        if (sb.query.isEmpty()) return
        val args = buildExecuteSearchUnoArgs(
            query = sb.query,
            replaceQuery = sb.replaceQuery,
            command = if (replaceAll) LokSearchCommand.REPLACE_ALL else LokSearchCommand.REPLACE,
            backward = false,
            matchCase = sb.matchCase,
            useRegex = sb.useRegex,
        )
        postUno(session, UnoCommand.EXECUTE_SEARCH, args)
        markModified()
    }

    /** The open application's own comment commands: a Writer command means nothing to Calc or Impress. */
    private fun commentCommands(): CommentCommandSet? =
        uiState.value.session?.let { CommentCommandSet.forFamily(it.family) }

    /** Comment edits change the document: ignored when it is read-only. */
    private fun postCommentCommand(command: UnoCommand, args: Map<String, UnoArgValue>) {
        editUno(command, args)
    }

    /**
     * Stages [compareUri] next to the working copy and runs `.uno:CompareDocuments` against it;
     * [onCompared] runs once the comparison was started. Writer only: Calc has no way to turn off
     * the Manage Changes dialog the engine opens afterwards.
     */
    fun compareWithSecondaryDocument(compareUri: DocumentUri, onCompared: () -> Unit = {}) {
        val session = uiState.value.session?.takeIf { it.family.supportsTrackedChanges } ?: return
        if (session.isReadOnly) {
            emitError(R.string.editor_error_compare_read_only)
            return
        }
        launchEngine {
            workingCopyCoordinator.stageComparisonFile(compareUri, sessionId = session.sessionId)
                .onSuccess { staged ->
                    gateway.postUnoCall(session, EngineCommands.compareWith(staged.localFilePath))
                    uiState.update { current ->
                        current.copy(
                            trackChangesState = current.trackChangesState.copy(
                                isShowingChanges = true,
                                lastComparedDocumentName = staged.displayName,
                            ),
                            activeInspectorSheet = InspectorDeckType.TRACK_CHANGES,
                        )
                    }
                    markModified()
                    onCompared()
                }
                .onFailure { err ->
                    emitError(R.string.editor_error_compare_stage, err.message)
                }
        }
    }

    private companion object {
        const val CHANGES_SETTLE_MS = 300L
    }
}
