package com.libreproject.feature.editorshell

import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.model.CommentCommandSet
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentOutlineState
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.writer.LokSearchCommand
import com.libreproject.feature.suite.writer.buildExecuteSearchUnoArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Writer search & replace bar, headings, reading view, comment threads and document comparison (track changes). */
internal class EditorWriterHandler(
    host: EditorHost,
    markModified: () -> Unit,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
) : EditorDomainHandler(host, markModified) {

    private val outlineRefreshes = MutableStateFlow(0)
    private var readingJob: Job? = null

    /** Whether the search sent last goes to a match; replacing all of them leaves the cursor alone. */
    private var searchGoesToMatch = false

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
                goTo(
                    session,
                    listOf(
                        UnoCall(
                            UnoCommand.NEXT_TRACKED_CHANGE,
                            mapOf("NextTrackedChange" to UnoArgValue.Int32(intent.changeId.toInt())),
                        ),
                    ),
                )
            }
            is EditorIntent.GoToHeading -> {
                val session = uiState.value.session ?: return
                goTo(session, EngineCommands.goToHeading(intent.heading))
            }
            EditorIntent.RefreshOutline -> outlineRefreshes.update { it + 1 }
            EditorIntent.OpenReadingView -> openReadingView()
            EditorIntent.CloseReadingView -> {
                readingJob?.cancel()
                uiState.update { it.copy(readingView = null) }
            }
            is EditorIntent.FillContentControl -> {
                val session = editableSession() ?: return
                launchEngine {
                    val filled = gateway.fillContentControl(session.sessionId, intent.control, intent.input).getOrThrow()
                    if (filled) markModified()
                }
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

    /**
     * Reads the headings each time the navigator opens and when asked to. Not on every edit: the
     * engine has to write the whole document for it.
     */
    suspend fun readOutlineWhenShown() {
        uiState
            .map { state ->
                state.session?.takeIf {
                    it.family == DocumentFamily.WRITER &&
                        it.runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT &&
                        state.activeInspectorSheet == InspectorDeckType.NAVIGATOR
                }?.sessionId
            }
            .combine(outlineRefreshes, ::Pair)
            .distinctUntilChanged()
            .collectLatest { (sessionId, _) ->
                val session = uiState.value.session?.takeIf { it.sessionId == sessionId } ?: return@collectLatest
                updateOutline(session) { it.copy(status = DocumentOutlineState.Status.LOADING) }
                workingCopyCoordinator.readHeadings(session)
                    .onSuccess { headings ->
                        updateOutline(session) { DocumentOutlineState(headings, DocumentOutlineState.Status.READY) }
                    }
                    .onFailure { updateOutline(session) { DocumentOutlineState(status = DocumentOutlineState.Status.FAILED) } }
            }
    }

    private inline fun updateOutline(session: DocumentSession, change: (DocumentOutlineState) -> DocumentOutlineState) {
        uiState.update { current ->
            if (current.session?.sessionId != session.sessionId) current else current.copy(outline = change(current.outline))
        }
    }

    private fun openReadingView() {
        val session = uiState.value.session?.takeIf { it.family == DocumentFamily.WRITER } ?: return
        readingJob?.cancel()
        if (session.runtimeMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            uiState.update { it.copy(readingView = ReadingViewState.Failed) }
            return
        }
        uiState.update { it.copy(readingView = ReadingViewState.Loading) }
        readingJob = launchEngine {
            val read = workingCopyCoordinator.readText(session)
                .fold(onSuccess = ReadingViewState::Ready, onFailure = { ReadingViewState.Failed })
            uiState.update { current ->
                val isAwaited = current.session?.sessionId == session.sessionId && current.readingView != null
                if (isAwaited) current.copy(readingView = read) else current
            }
        }
    }

    /** Moves the cursor with [calls], in order, and shows where it went. */
    private fun goTo(session: DocumentSession, calls: List<UnoCall>) {
        launchEngine {
            calls.forEach { gateway.postUnoCall(session, it) }
            host.revealCaret()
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
        search(session, sb, LokSearchCommand.FIND, backward)
    }

    private fun executeReplace(replaceAll: Boolean) {
        val session = editableSession() ?: return
        val sb = uiState.value.searchBarState ?: return
        if (sb.query.isEmpty()) return
        search(session, sb, if (replaceAll) LokSearchCommand.REPLACE_ALL else LokSearchCommand.REPLACE, backward = false)
        markModified()
    }

    private fun search(session: DocumentSession, searchBar: SearchBarState, command: LokSearchCommand, backward: Boolean) {
        updateSearchBar { it.copy(notFound = false) }
        searchGoesToMatch = command != LokSearchCommand.REPLACE_ALL
        launchEngine {
            gateway.postUnoCommand(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                command = UnoCommand.EXECUTE_SEARCH,
                args = buildExecuteSearchUnoArgs(
                    query = searchBar.query,
                    replaceQuery = searchBar.replaceQuery,
                    command = command,
                    backward = backward,
                    matchCase = searchBar.matchCase,
                    useRegex = searchBar.useRegex,
                ),
                notifyWhenFinished = true,
            )
        }
    }

    /**
     * The search sent last is done. Writer tells by [success] whether it found something, and on
     * Android in no other way; the other applications report a miss before this and never a success.
     */
    fun onSearchFinished(success: Boolean) {
        val isWriter = uiState.value.session?.family == DocumentFamily.WRITER
        uiState.update { current ->
            val searchBar = current.searchBarState ?: return@update current
            val missed = if (isWriter) !success else searchBar.notFound
            current.copy(
                searchBarState = searchBar.copy(
                    notFound = missed,
                    matchCount = if (missed) 0 else current.selectionOverlay.searchHighlightRects.size,
                ),
            )
        }
        if (searchGoesToMatch && uiState.value.searchBarState?.notFound == false) {
            sideEffects.trySend(EditorSideEffect.RevealSearchMatch)
        }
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
                    emitError(R.string.editor_error_compare_stage, err)
                }
        }
    }

    private companion object {
        const val CHANGES_SETTLE_MS = 300L
    }
}
