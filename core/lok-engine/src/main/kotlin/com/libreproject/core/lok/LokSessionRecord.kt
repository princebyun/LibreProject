package com.libreproject.core.lok

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Native handle and live part/selection state of one open document in [DefaultLokEngineGateway]. */
internal data class LokSessionRecord(
    val docHandle: Long,
    val workingFilePath: String,
    val family: DocumentFamily,
    /** Follows LOK_CALLBACK_DOCUMENT_SIZE_CHANGED, so part switches never report a stale size. */
    @Volatile var sizeTwips: TwipRect,
    @Volatile var parts: List<DocumentPart>,
    @Volatile var currentPartIndex: Int = 0,
    val partsLock: Any = Any(),
    val nextViewId: AtomicInteger = AtomicInteger(1),
    val selectionReducers: ConcurrentHashMap<ViewId, ViewSelectionStateReducer> = ConcurrentHashMap(),
    val commentStore: SessionCommentStore = SessionCommentStore(),
)
