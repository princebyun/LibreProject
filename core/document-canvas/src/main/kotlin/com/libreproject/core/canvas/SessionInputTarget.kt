package com.libreproject.core.canvas

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.ViewId

/**
 * The document an input controller writes to: always the session it was created for. When the
 * canvas moves to another document (Save As, editable copy, conflict reload) the IME can still finish
 * the old view's composition; that text belongs to the old document, never to the one now shown.
 *
 * [latest] is the canvas's current session; for the bound session it supplies up-to-date view and
 * read-only state.
 */
internal class SessionInputTarget(
    private val bound: DocumentSession,
    private val latest: () -> DocumentSession,
) {
    val sessionId: SessionId get() = bound.sessionId

    val family: DocumentFamily get() = bound.family

    /** `true` while the canvas still shows the bound document. */
    val isCurrent: Boolean get() = latest().sessionId == bound.sessionId

    val viewId: ViewId get() = latest().takeIf { it.sessionId == bound.sessionId }?.primaryViewId ?: bound.primaryViewId

    /** Once the canvas shows another document, new edits through this target are refused. */
    val isReadOnly: Boolean get() = latest().takeIf { it.sessionId == bound.sessionId }?.isReadOnly ?: true
}
