package com.libreproject.feature.editorshell

import com.libreproject.core.canvas.LokVclKeyCodes
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * What the [EditorViewModel] shares with its collaborators: the single UI state, the side-effect
 * channel, the engine and the ViewModel's own scope (so every job still ends with the ViewModel).
 */
internal class EditorHost(
    val scope: CoroutineScope,
    val gateway: LokEngineGateway,
    val uiState: MutableStateFlow<EditorUiState>,
    val sideEffects: SendChannel<EditorSideEffect>,
)

/**
 * Base of the per-domain intent handlers. [markModified] marks the document as edited and schedules
 * the idle checkpoint ([EditorPersistence.markModifiedAndScheduleCheckpoint]).
 */
internal abstract class EditorDomainHandler(
    host: EditorHost,
    protected val markModified: () -> Unit,
) {
    protected val uiState: MutableStateFlow<EditorUiState> = host.uiState
    protected val scope: CoroutineScope = host.scope
    protected val gateway: LokEngineGateway = host.gateway
    protected val sideEffects: SendChannel<EditorSideEffect> = host.sideEffects

    /** Posts [command] to the primary view of [session] without waiting for it. */
    protected fun postUno(
        session: DocumentSession,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
    ) {
        scope.launch {
            gateway.postUnoCommand(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                command = command,
                args = args,
            )
        }
    }

    /** Makes part [partIndex] current if it is not yet, then posts [command] to it. */
    protected fun postUnoOnPart(
        session: DocumentSession,
        partIndex: Int,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
    ) {
        scope.launch {
            if (session.currentPartIndex != partIndex) {
                gateway.selectPart(session.sessionId, partIndex)
            }
            gateway.postUnoCommand(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                command = command,
                args = args,
            )
        }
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
