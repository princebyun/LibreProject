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
            is EditorIntent.CompareWithDocument -> compareWithSecondaryDocument(intent.compareUri)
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
     * [onCompared] runs once the comparison was started. Writer only: `NoAcceptDialog` keeps the
     * engine from opening its Manage Changes dialog, and Calc has no way to turn that dialog off.
     */
    fun compareWithSecondaryDocument(compareUri: DocumentUri, onCompared: () -> Unit = {}) {
        val session = editableSession()?.takeIf { it.family.supportsTrackedChanges } ?: return
        launchEngine {
            workingCopyCoordinator.stageComparisonFile(compareUri, sessionId = session.sessionId)
                .onSuccess { staged ->
                    gateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.COMPARE_DOCUMENTS,
                        args = mapOf(
                            "URL" to UnoArgValue.Str(toLokFileUrl(staged.localFilePath)),
                            "NoAcceptDialog" to UnoArgValue.Bool(true),
                        ),
                    )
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
}
