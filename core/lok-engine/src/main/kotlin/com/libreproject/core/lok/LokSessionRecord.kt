package com.libreproject.core.lok

import com.libreproject.core.model.CalcSheetGeometry
import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Native handle and live part/selection state of one open document in [DefaultLokEngineGateway]. */
internal data class LokSessionRecord(
    @Volatile private var nativeHandle: Long,
    val workingFilePath: String,
    val family: DocumentFamily,
    /** Follows LOK_CALLBACK_DOCUMENT_SIZE_CHANGED, so part switches never report a stale size. */
    @Volatile var sizeTwips: TwipRect,
    @Volatile var parts: List<DocumentPart>,
    @Volatile var currentPartIndex: Int = 0,
    @Volatile var slideViewMode: SlideViewMode = SlideViewMode.NORMAL,
    /** Column widths and row heights of the current sheet. */
    @Volatile var sheetGeometry: CalcSheetGeometry? = null,
    @Volatile var isReadOnly: Boolean = false,
    /** How a CSV/TSV document's file is written; `null` for every other format. */
    val delimitedText: DelimitedTextFormat? = null,
    /** The document itself when it is an `.odf`: [docHandle] is then only a view of it. */
    @Volatile var formula: FormulaDocument? = null,
    val partsLock: Any = Any(),
    val nextViewId: AtomicInteger = AtomicInteger(1),
    val selectionReducers: ConcurrentHashMap<ViewId, ViewSelectionStateReducer> = ConcurrentHashMap(),
    val commentStore: SessionCommentStore = SessionCommentStore(),
) {
    @Volatile
    private var closed = false

    /** Names the copy the engine's own clipboard holds while it is on the system's clipboard too. */
    @Volatile
    var clipboardToken: String? = null

    /** The form field the cursor is in, as the engine last reported it. */
    @Volatile
    var contentControl: ContentControl? = null

    /** Tracked changes the engine was told to accept or reject; it does so later. Engine thread only. */
    val settledChangeIds = mutableSetOf<Long>()

    /** The [formula] that [docHandle] shows. Engine thread only. */
    var drawnFormula: FormulaDocument? = formula
        private set

    /** Makes the native document [handle], showing [drawn], current and returns the handle to destroy. Engine thread only. */
    fun replaceFormulaView(handle: Long, drawn: FormulaDocument): Long {
        val previous = docHandle
        nativeHandle = handle
        drawnFormula = drawn
        return previous
    }

    /** A parts refresh is queued on the engine thread; size-change callbacks do not queue another. */
    val partsRefreshQueued = AtomicBoolean(false)

    /** The same for a changed column width or row height. */
    val geometryRefreshQueued = AtomicBoolean(false)

    /** `false` once [markClosed] ran: queued follow-up work for this record is skipped. */
    val isOpen: Boolean get() = !closed

    /**
     * The native document handle. Commands queued before the document was closed (background
     * tiles, saves) still run afterwards on the engine thread: they fail here instead of passing
     * a freed handle to native code.
     */
    val docHandle: Long
        get() {
            check(!closed) { "Native document is already closed" }
            return nativeHandle
        }

    /** Marks the record closed and returns the handle to destroy. Engine thread only. */
    fun markClosed(): Long {
        closed = true
        return nativeHandle
    }

    /** Tells the app the size, the parts and the current part as they are now. */
    fun sizeOrPartsEvent(sessionId: SessionId, viewId: ViewId = ViewId(0)) =
        LokCallbackEvent.DocumentSizeOrPartsChanged(
            sessionId = sessionId,
            viewId = viewId,
            sizeTwips = sizeTwips,
            currentPart = currentPartIndex,
            parts = parts,
            slideViewMode = slideViewMode,
            sheetGeometry = sheetGeometry,
        )
}
