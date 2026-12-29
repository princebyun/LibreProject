package com.libreproject.core.model

/** What the user chose for the whole app. */
data class AppSettings(
    /** Shown with comments and tracked changes; empty = the app's own name. */
    val authorName: String = "",
    /** `null` follows the system. */
    val darkTheme: Boolean? = null,
    /** How long editing has to pause before the working copy is saved for recovery. */
    val autoSaveSeconds: Int = 15,
    /** Zoom a document opens with; `null` = fitted to the screen, sheets at 100 %. */
    val openZoomMilli: Int? = null,
    /** Open documents in view-only mode by default; user can switch to edit mode from the top bar (G9). */
    val openInReadOnlyMode: Boolean = false,
) {
    companion object {
        val AUTO_SAVE_SECONDS = listOf(5, 15, 30, 60)
        val OPEN_ZOOM_MILLI = listOf(null, 750, 1000, 1250, 1500)
        const val AUTHOR_NAME_MAX_LENGTH = 60
    }
}
