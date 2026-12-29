package com.libreproject.core.lok

import android.graphics.Bitmap
import com.libreproject.core.model.CalcSheetGeometry
import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.ContentControlInput
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.StyleFamily
import com.libreproject.core.model.TrackedChange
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
        /** The part repainted, or [ALL_PARTS]. */
        val partIndex: Int,
        val dirtyRect: TwipRect?,
        /** Grows with each invalidation; compared with what [LokEngineGateway.renderTileToBitmap] returns. */
        val sequence: Long,
    ) : LokCallbackEvent {
        companion object {
            /** Every part of the document is stale (events were lost, see `DefaultLokEngineGateway.events`). */
            const val ALL_PARTS = -1
        }
    }

    /** Only for [UnoCommand.REPORTED_STATES]. */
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

    /** Changes were recorded, accepted or rejected; [LokEngineGateway.trackedChanges] has the new list. */
    data class TrackedChangesChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
    ) : LokCallbackEvent

    /** Writer: the cursor entered or left ([control] is `null`) a form field that is filled by choosing. */
    data class ContentControlChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val control: ContentControl?,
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

    /** Throttled engine progress callback (`LOK_CALLBACK_STATUS_INDICATOR_*`, G4); `null` percent = finished. */
    data class StatusIndicatorChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val percent: Int?,
        val label: String? = null,
    ) : LokCallbackEvent

    data class DocumentSizeOrPartsChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val sizeTwips: TwipRect,
        val currentPart: Int,
        val parts: List<DocumentPart>,
        /** Impress/Draw: whether [parts] are slides, master slides or notes pages. */
        val slideViewMode: SlideViewMode = SlideViewMode.NORMAL,
        /** Calc: sizes of [currentPart]; `null` until the engine reported them. */
        val sheetGeometry: CalcSheetGeometry? = null,
    ) : LokCallbackEvent

    /** A copy or paste did less than the user expects. */
    data class ClipboardLimited(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val limit: Limit,
    ) : LokCallbackEvent {
        enum class Limit {
            /** Other apps and documents cannot paste what was copied. */
            COPY_TOO_LARGE,

            /** The clipboard holds nothing this app can paste. */
            NOTHING_TO_PASTE,
        }
    }

    /** Asynchronous completion notification for a `.uno:*` command (`LOK_CALLBACK_UNO_COMMAND_RESULT = 16`). */
    data class UnoCommandResult(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val commandName: String,
        val success: Boolean,
        val resultJson: String = "",
    ) : LokCallbackEvent
}

/** Dedicated native engine failure preserving the message from `LibreOfficeKit::getError()` (#47). */
class LokEngineOperationException(
    val nativeMessage: String,
    cause: Throwable? = null,
) : IllegalStateException(nativeMessage, cause)

/**
 * The engine needs a password to open the document. [wrongPassword] is true when one was given
 * but rejected; [isToModify] when it only guards editing (the "password to modify").
 */
class DocumentPasswordRequiredException(
    val isToModify: Boolean,
    val wrongPassword: Boolean,
) : Exception(if (wrongPassword) "Wrong document password" else "Document password required")

/**
 * Single authoritative boundary to the C++ LibreOfficeKit engine.
 * All operations execute serially on a single native worker thread backed by a 3-tier priority queue.
 */
interface LokEngineGateway {
    val events: Flow<LokCallbackEvent>

    /** Emitted when the single native engine thread stalls past the watchdog threshold (G25). */
    val watchdogStalls: Flow<EngineWatchdogStall>
        get() = kotlinx.coroutines.flow.emptyFlow()

    suspend fun openSession(
        sessionId: SessionId,
        workingFilePath: String,
        displayName: String,
        mimeType: String,
        originUriRaw: String,
        password: String? = null,
        readOnly: Boolean = false,
    ): Result<DocumentSession>

    /**
     * Loads the engine document from [loadFilePath] while keeping [workingFilePath] as the session's
     * persistent working-copy path (used when opening a sealed document decrypted into a temp file).
     */
    suspend fun openSessionFromSource(
        sessionId: SessionId,
        workingFilePath: String,
        loadFilePath: String,
        displayName: String,
        mimeType: String,
        originUriRaw: String,
        password: String? = null,
        readOnly: Boolean = false,
    ): Result<DocumentSession> = openSession(
        sessionId = sessionId,
        workingFilePath = loadFilePath,
        displayName = displayName,
        mimeType = mimeType,
        originUriRaw = originUriRaw,
        password = password,
        readOnly = readOnly,
    ).map { it.copy(workingFilePath = workingFilePath) }

    /** The StarMath text of an open `.odf`; `null` for other documents and for a file without one. */
    suspend fun formulaMarkup(sessionId: SessionId): String? = null

    /**
     * Replaces the formula of an open `.odf`. Saving writes it from then on; [redraw] also paints it.
     * A formula inside another document is changed with `UnoCommand.MATH_SET_FORMULA` instead.
     */
    suspend fun setFormulaMarkup(sessionId: SessionId, markup: String, redraw: Boolean): Result<Unit> =
        Result.failure(UnsupportedOperationException("Not a formula document"))

    suspend fun closeSession(sessionId: SessionId)

    /** Dynamically switches an open session between view-only and editable modes (G9). */
    suspend fun setReadOnly(sessionId: SessionId, readOnly: Boolean): Result<Boolean> =
        Result.failure(UnsupportedOperationException("setReadOnly not supported"))

    /** Writer page bounding boxes in twips from `getPartPageRectangles` (G14). */
    suspend fun getPartPageRectangles(sessionId: SessionId): List<TwipRect> = emptyList()

    /** Sends a single merged PRESS + RELEASE key stroke in one engine-thread hop (G19, #51). */
    suspend fun postKeyStroke(
        sessionId: SessionId,
        viewId: ViewId,
        charCode: Int,
        keyCode: Int,
    ) {
        postKeyEvent(sessionId, viewId, KeyAction.PRESS, charCode, keyCode)
        postKeyEvent(sessionId, viewId, KeyAction.RELEASE, charCode, keyCode)
    }

    suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit>

    /** Moves a slide/page from [fromIndex] to 0-based [toIndex] via LOK `selectPart` + `moveSelectedParts`. */
    suspend fun movePart(sessionId: SessionId, fromIndex: Int, toIndex: Int): Result<Unit> =
        Result.failure(UnsupportedOperationException("movePart not supported"))

    /** Switches an Impress/Draw document between its slides, master slides and notes pages. */
    suspend fun setSlideViewMode(sessionId: SessionId, mode: SlideViewMode): Result<Unit> =
        Result.failure(UnsupportedOperationException("setSlideViewMode not supported"))

    /**
     * Synchronizes the engine view's tile pixel-to-twip scale (`setClientZoom`) so Calc cell
     * cursors/mouse hits and Writer in-place OLE hit-testing match the client's rendered tile zoom.
     */
    suspend fun setClientZoom(
        sessionId: SessionId,
        tilePixelWidth: Int,
        tilePixelHeight: Int,
        tileTwipWidth: Int,
        tileTwipHeight: Int,
    ) {}

    /**
     * Reports the client's currently visible document area in twips (`setClientVisibleArea`),
     * updating PageUp/PageDown offsets, shape insertion placement, and Calc tiled-area expansion.
     */
    suspend fun setClientVisibleArea(sessionId: SessionId, visibleRect: TwipRect) {}

    /**
     * Renders a tile into an `ARGB_8888` [Bitmap] (the only tile path: see `TileRenderScheduler`).
     * Returns the [LokCallbackEvent.InvalidateTiles.sequence] reached when painting began: the tile
     * already shows every change up to it, and only a later invalidation makes it stale.
     */
    suspend fun renderTileToBitmap(
        sessionId: SessionId,
        key: TileKey,
        bitmap: Bitmap,
        isSpeculativePrefetch: Boolean = false,
    ): Result<Long> = Result.failure(UnsupportedOperationException("Software bitmap tile rendering not supported"))

    /**
     * Deferred-allocation variant: invokes [bitmapProvider] only after the command reaches the head of
     * the native queue so cancelled tiles allocate zero pixel buffers (#53).
     */
    suspend fun renderTileToBitmap(
        sessionId: SessionId,
        key: TileKey,
        bitmapProvider: () -> Bitmap,
        isSpeculativePrefetch: Boolean = false,
    ): Result<Pair<Bitmap, Long>> {
        val bitmap = bitmapProvider()
        return renderTileToBitmap(sessionId, key, bitmap, isSpeculativePrefetch).map { bitmap to it }
    }

    /** Drops queued tiles of another zoom and those outside every one of [visibleBounds]. */
    fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: List<TwipRect>)

    /** The prefetch tile [key] came on screen: if it still waits, it is painted before other prefetch tiles. */
    fun promoteTile(sessionId: SessionId, key: TileKey) {}

    suspend fun postUnoCommand(
        sessionId: SessionId,
        viewId: ViewId,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
        notifyWhenFinished: Boolean = false,
    )

    /**
     * Queries structured JSON metadata via LibreOfficeKit `getCommandValues(command)`
     * (e.g. `.uno:ViewRowColumnHeaders`, `.uno:CharFontName`, `.uno:StyleApply`).
     */
    suspend fun getCommandValues(
        sessionId: SessionId,
        command: String,
    ): Result<String> = Result.failure(UnsupportedOperationException("getCommandValues not supported"))

    /** The styles of the document that can be applied to its text or cells. */
    suspend fun styleNames(sessionId: SessionId): Result<Map<StyleFamily, List<String>>> =
        Result.failure(UnsupportedOperationException("styleNames not supported"))

    /** The recorded changes of a Writer document, in document order. */
    suspend fun trackedChanges(sessionId: SessionId): Result<List<TrackedChange>> =
        Result.failure(UnsupportedOperationException("trackedChanges not supported"))

    /**
     * Accepts or rejects the change [changeId]. `false` when it is gone or already on its way: for an
     * unknown id the engine would settle whatever change is at the cursor instead.
     */
    suspend fun settleTrackedChange(sessionId: SessionId, changeId: Long, accept: Boolean): Result<Boolean> =
        Result.failure(UnsupportedOperationException("settleTrackedChange not supported"))

    /**
     * Puts [input] into the form field [control]. `false` when the cursor is no longer in it: the
     * engine always fills the field at the cursor, and crashes on a choice that one does not have.
     */
    suspend fun fillContentControl(
        sessionId: SessionId,
        control: ContentControl,
        input: ContentControlInput,
    ): Result<Boolean> = Result.failure(UnsupportedOperationException("fillContentControl not supported"))

    suspend fun postTouchEvent(
        sessionId: SessionId,
        viewId: ViewId,
        action: TouchAction,
        xTwip: Twip,
        yTwip: Twip,
        clickCount: Int = 1,
        modifiers: Int = 0,
    )

    /**
     * Moves one end of the current text (or Calc cell-range) selection to the given document point,
     * keeping the other end anchored (LOK `setTextSelection`). Unlike a shift+drag mouse sequence this
     * never collapses the selection when the dragged end crosses the anchor.
     */
    suspend fun setTextSelection(
        sessionId: SessionId,
        viewId: ViewId,
        type: TextSelectionType,
        xTwip: Twip,
        yTwip: Twip,
    ) {}

    /** Starts ([GraphicSelectionType.START]) or ends a drag of the selected shape's handle (LOK `setGraphicSelection`). */
    suspend fun setGraphicSelection(
        sessionId: SessionId,
        viewId: ViewId,
        type: GraphicSelectionType,
        xTwip: Twip,
        yTwip: Twip,
    ) {}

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

    /**
     * Why the LibreOffice engine of this build could not start, so documents open in the read-only
     * preview. `null` while it runs, before the first document, and in builds without the engine.
     */
    val lastInitDiagnostic: String?
        get() = null

    suspend fun sendJsDialogAction(
        sessionId: SessionId,
        viewId: ViewId,
        dialogId: String,
        widgetId: String,
        action: String,
        data: String? = null,
        widgetType: String = "",
    )

    suspend fun saveWorkingCopy(
        sessionId: SessionId,
        exportFormatFilter: String? = null,
        targetPath: String? = null,
    ): Result<Unit>

    /**
     * Exports the document to [targetPath] as a PDF with [options]. The engine can leave out the
     * password without reporting a failure, so the caller has to check the file.
     */
    suspend fun exportPdf(sessionId: SessionId, targetPath: String, options: PdfExportOptions): Result<Unit> =
        saveWorkingCopy(sessionId, exportFormatFilter = "pdf", targetPath = targetPath)

    /** Exports one Calc sheet as CSV with the chosen encoding, delimiter and sheet index. */
    suspend fun exportCsv(sessionId: SessionId, targetPath: String, options: CsvExportOptions): Result<Unit> =
        saveWorkingCopy(sessionId, exportFormatFilter = "csv", targetPath = targetPath)

    suspend fun trimNativeMemory(level: Int)

    enum class TouchAction { DOWN, MOVE, UP }

    /** LOK `LOK_SETTEXTSELECTION_*` values, in native order. */
    enum class TextSelectionType(val lokValue: Int) { START(0), END(1), RESET(2) }

    /** LOK `LOK_SETGRAPHICSELECTION_*` values, in native order. */
    enum class GraphicSelectionType(val lokValue: Int) { START(0), END(1) }

    enum class ImeCompositionPhase { COMPOSING, COMMITTED }
    enum class KeyAction { PRESS, RELEASE }

    companion object {
        /** Name prefix of the short-lived plaintext file through which an `.odf` is shown (next to the working copy). */
        const val FORMULA_VIEW_PREFIX = ".formula_view_"

        /** Name prefix of images pasted from other apps (next to the working copy); deleted with the session. */
        const val PASTED_IMAGE_PREFIX = ".pasted_"
    }
}

/**
 * Thrown when saving a CSV/TSV session that now holds more than one sheet: delimited text can only
 * represent a single sheet, so saving in place would silently drop the others.
 */
class DelimitedTextMultipleSheetsException :
    IllegalStateException("CSV/TSV documents can save only one sheet")
