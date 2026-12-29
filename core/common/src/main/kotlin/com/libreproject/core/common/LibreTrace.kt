package com.libreproject.core.common

import android.os.Build
import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

/**
 * Named sections in a system trace (Perfetto), which the `:benchmark` module measures by name.
 * They cost next to nothing while no trace is recorded.
 */
object LibreTrace {
    /** Unpacking the engine's files after an install or update. */
    const val ENGINE_UNPACK = "LibreEngineUnpack"
    const val ENGINE_INIT = "LibreEngineInit"

    /** The engine loads the file; [DOCUMENT_READ] then asks it for the parts, sizes and comments. */
    const val DOCUMENT_OPEN = "LibreDocumentOpen"
    const val DOCUMENT_READ = "LibreDocumentRead"
    const val DOCUMENT_SAVE = "LibreDocumentSave"

    /** The engine paints one tile. */
    const val TILE_PAINT = "LibreTilePaint"

    /** From asking for a tile until it is painted, waiting in the queue included. */
    const val TILE_WAIT_VISIBLE = "LibreTileWaitVisible"
    const val TILE_WAIT_PREFETCH = "LibreTileWaitPrefetch"

    /** From posting a key stroke until the native engine thread finishes it (G19). */
    const val KEY_INPUT_WAIT = "LibreKeyInputWait"

    @PublishedApi
    internal val asyncCookies = AtomicInteger()

    /** Traces [block] on the current thread; it cannot suspend, as it must end on the same thread. */
    inline fun <T> section(name: String, crossinline block: () -> T): T {
        Trace.beginSection(name)
        try {
            return block()
        } finally {
            Trace.endSection()
        }
    }

    /** Traces a [block] that may suspend, and several of which may run at once. */
    inline fun <T> asyncSection(name: String, block: () -> T): T {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return block()
        val cookie = asyncCookies.incrementAndGet()
        Trace.beginAsyncSection(name, cookie)
        try {
            return block()
        } finally {
            Trace.endAsyncSection(name, cookie)
        }
    }
}
