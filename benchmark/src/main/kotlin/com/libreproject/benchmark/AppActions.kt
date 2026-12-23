package com.libreproject.benchmark

import android.content.Intent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/** The `benchmark` build of the app, installed next to the one the user has. */
internal const val TARGET_PACKAGE = "com.libreproject.app.benchmark"

private const val OPEN_TIMEOUT_MS = 60_000L

/** Opens the test document as another app would, and waits for its page. */
internal fun MacrobenchmarkScope.openDocument(): UiObject2 {
    startActivityAndWait(
        Intent(Intent.ACTION_VIEW)
            .setClassName(TARGET_PACKAGE, "com.libreproject.app.DocumentActivity")
            .setDataAndType(BenchmarkDocumentProvider.DOCUMENT_URI, BenchmarkDocumentProvider.ODT_MIME_TYPE),
    )
    // The canvas is described by the name of the document it shows.
    val canvas = device.wait(
        Until.findObject(By.pkg(TARGET_PACKAGE).descStartsWith(BenchmarkDocumentProvider.DOCUMENT_NAME)),
        OPEN_TIMEOUT_MS,
    )
    checkNotNull(canvas) { "The document did not open within $OPEN_TIMEOUT_MS ms" }
    device.waitForIdle()
    return canvas
}

/** Flings down and back up, passing pages that were not painted yet. */
internal fun MacrobenchmarkScope.flingThrough(canvas: UiObject2) {
    // Clear of the system's back gesture.
    canvas.setGestureMarginPercentage(0.2f)
    repeat(3) {
        canvas.fling(Direction.DOWN)
        device.waitForIdle()
    }
    canvas.fling(Direction.UP)
    device.waitForIdle()
}
