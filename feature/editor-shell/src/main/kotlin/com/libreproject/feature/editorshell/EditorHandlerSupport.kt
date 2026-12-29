package com.libreproject.feature.editorshell

import androidx.annotation.StringRes
import com.libreproject.core.common.AppDiagnosticsLog
import com.libreproject.core.canvas.LokVclKeyCodes
import com.libreproject.core.common.launchReporting
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * What the [EditorViewModel] shares with its collaborators: the single UI state, the side-effect
 * channel, the engine and the ViewModel's own scope (so every job still ends with the ViewModel).
 */
internal class EditorHost(
    val scope: CoroutineScope,
    val gateway: LokEngineGateway,
    val uiState: MutableStateFlow<EditorUiState>,
    val sideEffects: SendChannel<EditorSideEffect>,
) {
    /** The part the engine was asked for and has not switched to yet. */
    private var requestedPart: Int? = null

    /**
     * The part commands sent now will act on. The session only learns of a switch once the engine
     * reports it, so right after a tap on another sheet or slide it still names the previous one.
     */
    fun currentPartIndex(): Int? = requestedPart ?: uiState.value.session?.currentPartIndex

    /** Makes [partIndex] the engine's current part; every switch goes through here. */
    suspend fun selectPart(sessionId: SessionId, partIndex: Int) {
        requestedPart = partIndex
        try {
            gateway.selectPart(sessionId, partIndex).getOrThrow()
        } finally {
            if (requestedPart == partIndex) requestedPart = null
        }
    }

    /** Runs a fire-and-forget engine interaction; a failure becomes an [EditorSideEffect.ShowError]. */
    fun launchEngine(block: suspend () -> Unit): Job = scope.launchReporting(::reportEngineError) { block() }

    /** Reads the document's styles each time the styles deck opens: pasting and importing add some. */
    suspend fun readStyleNamesWhenShown() {
        uiState
            .map { state -> state.session?.sessionId?.takeIf { state.activeInspectorSheet == InspectorDeckType.STYLES } }
            .distinctUntilChanged()
            .collectLatest { sessionId ->
                // Without them the deck still offers the common styles.
                val names = sessionId?.let { gateway.styleNames(it).getOrNull() } ?: return@collectLatest
                uiState.update { if (it.session?.sessionId == sessionId) it.copy(styleNames = names) else it }
            }
    }

    /** Call after sending a command that moves the cursor elsewhere in the document. */
    fun revealCaret() {
        sideEffects.trySend(EditorSideEffect.RevealCaret)
    }

    fun reportEngineError(failure: Throwable) {
        emitError(R.string.editor_error_engine, failure)
    }

    fun emitError(@StringRes messageRes: Int, detail: String? = null) {
        sideEffects.trySend(EditorSideEffect.ShowError(messageRes, detail))
    }

    fun emitError(@StringRes messageRes: Int, failure: Throwable) {
        AppDiagnosticsLog.recordFailure("EDITOR", diagnosticAction(messageRes), failure)
        sideEffects.trySend(errorFor(messageRes, failure))
    }

    /** What failed, in a word that says nothing of the document. */
    private fun diagnosticAction(@StringRes messageRes: Int): String = when (messageRes) {
        R.string.editor_error_save, R.string.editor_error_close_save -> "save"
        R.string.editor_error_autosave -> "autosave"
        R.string.editor_error_export -> "export"
        R.string.editor_error_share -> "share"
        R.string.editor_error_print -> "print"
        R.string.editor_error_encrypt_save, R.string.editor_error_remove_password -> "password"
        R.string.editor_error_sign, R.string.editor_error_signed_save -> "sign"
        R.string.editor_error_engine -> "engine"
        else -> "command"
    }
}

/**
 * Base of the per-domain intent handlers. [markModified] marks the document as edited and schedules
 * the idle checkpoint ([EditorPersistence.markModifiedAndScheduleCheckpoint]).
 */
internal abstract class EditorDomainHandler(
    protected val host: EditorHost,
    protected val markModified: () -> Unit,
) {
    protected val uiState: MutableStateFlow<EditorUiState> = host.uiState
    protected val scope: CoroutineScope = host.scope
    protected val gateway: LokEngineGateway = host.gateway
    protected val sideEffects: SendChannel<EditorSideEffect> = host.sideEffects

    protected fun launchEngine(block: suspend () -> Unit): Job = host.launchEngine(block)

    protected fun emitError(@StringRes messageRes: Int, detail: String? = null) {
        host.emitError(messageRes, detail)
    }

    protected fun emitError(@StringRes messageRes: Int, failure: Throwable) {
        host.emitError(messageRes, failure)
    }

    /** The open session when it may be edited, otherwise `null`. */
    protected fun editableSession(): DocumentSession? = uiState.value.session?.takeUnless { it.isReadOnly }

    /** Posts [command] to the primary view of [session] without waiting for it. */
    protected fun postUno(
        session: DocumentSession,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
    ) {
        launchEngine {
            gateway.postUnoCall(session, command, args)
        }
    }

    /** If the open session is editable, posts [command] and marks the document modified. */
    protected fun editUno(
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
    ): Boolean {
        val session = editableSession() ?: return false
        postUno(session, command, args)
        markModified()
        return true
    }

    protected fun editUno(call: UnoCall): Boolean = editUno(call.command, call.args)

    /** Makes part [partIndex] current if it is not yet, then posts [command] to it. */
    protected fun postUnoOnPart(
        session: DocumentSession,
        partIndex: Int,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
    ) {
        launchEngine {
            if (host.currentPartIndex() != partIndex) host.selectPart(session.sessionId, partIndex)
            gateway.postUnoCall(session, command, args)
        }
    }

    /** If the open session is editable, switches to [partIndex] if needed, posts [command], and marks modified. */
    protected fun editUnoOnPart(
        partIndex: Int,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
    ): Boolean {
        val session = editableSession() ?: return false
        postUnoOnPart(session, partIndex, command, args)
        markModified()
        return true
    }

    protected fun editUnoOnPart(partIndex: Int, call: UnoCall): Boolean =
        editUnoOnPart(partIndex, call.command, call.args)
}

/** Posts [command] to the primary view of [session]. */
internal suspend fun LokEngineGateway.postUnoCall(
    session: DocumentSession,
    command: UnoCommand,
    args: Map<String, UnoArgValue> = emptyMap(),
) {
    postUnoCommand(sessionId = session.sessionId, viewId = session.primaryViewId, command = command, args = args)
}

internal suspend fun LokEngineGateway.postUnoCall(session: DocumentSession, call: UnoCall) {
    postUnoCall(session, call.command, call.args)
}

/** Press and release at a document point, on the primary view of [session]. */
internal suspend fun LokEngineGateway.postClick(session: DocumentSession, xTwip: Twip, yTwip: Twip, clickCount: Int = 1) {
    for (action in listOf(LokEngineGateway.TouchAction.DOWN, LokEngineGateway.TouchAction.UP)) {
        postTouchEvent(
            sessionId = session.sessionId,
            viewId = session.primaryViewId,
            action = action,
            xTwip = xTwip,
            yTwip = yTwip,
            clickCount = clickCount,
        )
    }
}

/** Escape press and release on the primary view of [session] (leaves OLE editing, drops a selection). */
internal suspend fun LokEngineGateway.pressEscape(session: DocumentSession) {
    for (type in listOf(LokEngineGateway.KeyAction.PRESS, LokEngineGateway.KeyAction.RELEASE)) {
        postKeyEvent(
            sessionId = session.sessionId,
            viewId = session.primaryViewId,
            type = type,
            charCode = 0,
            keyCode = LokVclKeyCodes.KEY_ESCAPE,
        )
    }
}
