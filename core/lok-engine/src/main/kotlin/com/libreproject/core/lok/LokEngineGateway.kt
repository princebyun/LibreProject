package com.libreproject.core.lok

import android.hardware.HardwareBuffer
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.flow.Flow

sealed interface LokCallbackEvent {
    val sessionId: SessionId
    val viewId: ViewId

    data class InvalidateTiles(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val partIndex: Int,
        val dirtyRect: TwipRect?,
    ) : LokCallbackEvent

    data class UnoStateChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val command: UnoCommand,
        val rawStateValue: String,
    ) : LokCallbackEvent

    data class SelectionChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val overlay: SelectionOverlayState,
    ) : LokCallbackEvent

    data class ContextChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val context: EditingContext,
    ) : LokCallbackEvent

    data class JsDialogUpdated(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val payload: JsDialogPayload,
    ) : LokCallbackEvent

    data class CommentsUpdated(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val comments: List<DocumentComment>,
    ) : LokCallbackEvent

    data class SearchNotFound(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val query: String,
    ) : LokCallbackEvent

    data class CalcFormulaOrAddressChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val addressLabel: String? = null,
        val formulaText: String? = null,
    ) : LokCallbackEvent

    data class CalcHeadersInvalidated(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val axis: String,
    ) : LokCallbackEvent

    data class DocumentSizeOrPartsChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val sizeTwips: TwipRect,
        val currentPart: Int,
        val parts: List<DocumentPart>,
    ) : LokCallbackEvent

    data class PasswordRequired(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val isToModify: Boolean,
    ) : LokCallbackEvent

    data class ErrorOccurred(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val code: String,
        val message: String,
    ) : LokCallbackEvent
}

/**
 * Single authoritative boundary to the C++ LibreOfficeKit engine.
 * All operations execute serially on a single native worker thread backed by a 3-tier priority queue.
 */
interface LokEngineGateway {
    val events: Flow<LokCallbackEvent>

    suspend fun openSession(
        sessionId: SessionId,
        workingFilePath: String,
        displayName: String,
        mimeType: String,
        originUriRaw: String,
        password: String? = null,
        readOnly: Boolean = false,
    ): Result<DocumentSession>

    suspend fun createSecondaryView(sessionId: SessionId): Result<ViewId>
    suspend fun closeView(sessionId: SessionId, viewId: ViewId)
    suspend fun closeSession(sessionId: SessionId)

    suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit>

    suspend fun renderTileToHardwareBuffer(
        sessionId: SessionId,
        key: TileKey,
        buffer: HardwareBuffer,
        isSpeculativePrefetch: Boolean = false,
    ): Result<Unit>

    fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: TwipRect)

    suspend fun postUnoCommand(
        sessionId: SessionId,
        viewId: ViewId,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
        notifyWhenFinished: Boolean = false,
    )

    suspend fun postTouchEvent(
        sessionId: SessionId,
        viewId: ViewId,
        action: TouchAction,
        xTwip: Twip,
        yTwip: Twip,
        clickCount: Int = 1,
        modifiers: Int = 0,
    )

    suspend fun postImeExtTextInput(
        sessionId: SessionId,
        viewId: ViewId,
        phase: ImeCompositionPhase,
        text: String,
    )

    suspend fun postKeyEvent(
        sessionId: SessionId,
        viewId: ViewId,
        type: KeyAction,
        charCode: Int,
        keyCode: Int,
    )

    suspend fun sendJsDialogAction(
        sessionId: SessionId,
        viewId: ViewId,
        dialogId: String,
        widgetId: String,
        action: String,
        data: String? = null,
    )

    suspend fun saveWorkingCopy(
        sessionId: SessionId,
        exportFormatFilter: String? = null,
        targetPath: String? = null,
    ): Result<Unit>

    suspend fun trimNativeMemory(level: Int)

    enum class TouchAction { DOWN, MOVE, UP }
    enum class ImeCompositionPhase { COMPOSING, COMMITTED }
    enum class KeyAction { PRESS, RELEASE }
}
