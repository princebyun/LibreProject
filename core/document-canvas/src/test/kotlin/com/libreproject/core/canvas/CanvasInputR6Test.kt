package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasInputR6Test {

    @Test
    fun trimmedTilesRefill_onlyForAWindowOnScreenWhileTheAppRuns() {
        val running = ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        assertTrue(TileMemoryTrimPolicy.shouldRefillAfterTrim(running, windowVisible = true, reclaimedTiles = 4))
        // Nothing was taken: nothing to refill.
        assertFalse(TileMemoryTrimPolicy.shouldRefillAfterTrim(running, windowVisible = true, reclaimedTiles = 0))
        // Leaving the app: re-rendering now would undo the trim; onWindowVisible refills on return.
        assertFalse(TileMemoryTrimPolicy.shouldRefillAfterTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, true, 4))
        assertFalse(TileMemoryTrimPolicy.shouldRefillAfterTrim(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, true, 4))
        // Another document window in the background gets the same app-wide trim.
        assertFalse(TileMemoryTrimPolicy.shouldRefillAfterTrim(running, windowVisible = false, reclaimedTiles = 4))
    }
}
