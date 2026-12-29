package com.libreproject.feature.suite.impress

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize

/**
 * The audience's screen: shows [buildFrame] on the first presentation display and follows displays
 * being plugged in, resized and removed. It stays on while the app is in the background, so
 * the audience keeps the slide when the presenter looks something up.
 */
@Stable
internal class ExternalSlideOutput(
    private val buildFrame: () -> ExternalSlideFrame,
    private val onDisplayChanged: (String?) -> Unit,
) {
    private var presentation: ExternalSlidePresentation? = null

    /** The display whose window the presenter closed; it stays closed until the display is plugged in again. */
    private var closedByUserDisplayId: Int? = null

    /** Pixel size of the external stage; zero while nothing is shown there. */
    var stageSize by mutableStateOf(IntSize.Zero)
        private set

    fun pushFrame() {
        presentation?.updateFrame(buildFrame())
    }

    fun sync(context: Context, displayManager: DisplayManager?) {
        val displays = displayManager?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).orEmpty()
        if (displays.none { it.displayId == closedByUserDisplayId }) closedByUserDisplayId = null
        val audienceId = audienceDisplayId(
            displayIds = displays.map { it.displayId },
            ownDisplayId = context.ownDisplayId(),
            closedByUserDisplayId = closedByUserDisplayId,
        )
        val display = displays.firstOrNull { it.displayId == audienceId }
        val active = presentation
        if (display == null) {
            close()
        } else if (active == null || !active.isShowing || active.display.displayId != display.displayId) {
            close()
            presentation = runCatching {
                ExternalSlidePresentation(context, display, onStageSize = { stageSize = it }).also { created ->
                    // The live frame goes first, so a display plugged in mid-show is never blank.
                    created.updateFrame(buildFrame())
                    // The system closes the window itself when the display changes size or goes away.
                    created.setOnDismissListener {
                        if (presentation === created) {
                            presentation = null
                            stageSize = IntSize.Zero
                            if (created.isClosedByUser) closedByUserDisplayId = display.displayId
                            sync(context, displayManager)
                        }
                    }
                    created.show()
                }
            }.getOrNull()
        }
        // Only a window that is really up counts: the presenter must not believe in a blank screen.
        onDisplayChanged(display?.name?.takeIf { presentation != null })
    }

    fun close() {
        val closing = presentation
        presentation = null
        stageSize = IntSize.Zero
        closing?.dismiss()
    }

    companion object {
        /**
         * The first presentation display that is not the one the app itself is on: with DeX the presenter
         * console may be on the monitor, and the audience's window would cover it.
         */
        fun audienceDisplayId(displayIds: List<Int>, ownDisplayId: Int?, closedByUserDisplayId: Int?): Int? =
            displayIds.firstOrNull { it != ownDisplayId && it != closedByUserDisplayId }
    }
}

private fun Context.ownDisplayId(): Int? = runCatching {
    val own: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display
    } else {
        @Suppress("DEPRECATION")
        getSystemService(WindowManager::class.java)?.defaultDisplay
    }
    own?.displayId
}.getOrNull()

@Composable
internal fun rememberExternalSlideOutput(
    buildFrame: () -> ExternalSlideFrame,
    onDisplayChanged: (String?) -> Unit,
): ExternalSlideOutput {
    val context = LocalContext.current
    val latestBuildFrame by rememberUpdatedState(buildFrame)
    val latestOnDisplayChanged by rememberUpdatedState(onDisplayChanged)
    val output = remember {
        ExternalSlideOutput(
            buildFrame = { latestBuildFrame() },
            onDisplayChanged = { latestOnDisplayChanged(it) },
        )
    }
    DisposableEffect(context) {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = output.sync(context, displayManager)
            override fun onDisplayRemoved(displayId: Int) = output.sync(context, displayManager)
            override fun onDisplayChanged(displayId: Int) = output.sync(context, displayManager)
        }
        output.sync(context, displayManager)
        displayManager?.registerDisplayListener(listener, null)
        onDispose {
            displayManager?.unregisterDisplayListener(listener)
            output.close()
            latestOnDisplayChanged(null)
        }
    }
    return output
}
