package com.libreproject.app

/**
 * Process-wide record of which task currently shows which document URI, so the same document is
 * never mounted by two editing sessions (two windows writing the same origin would overwrite each
 * other's changes and fight over one recovery journal).
 *
 * The system's `documentLaunchMode="intoExisting"` already reuses the task for launches made by this
 * app; this registry also covers launches whose flags we do not control (e.g. another app adding
 * `FLAG_ACTIVITY_MULTIPLE_TASK`).
 */
internal class DocumentWindowRegistry {
    private val windows = HashMap<String, Int>()

    /**
     * Claims [uriRaw] for [taskId]. Returns the task id of another live window already showing the
     * document (the caller should bring it forward and close itself), or `null` once the claim holds.
     */
    @Synchronized
    fun claim(uriRaw: String, taskId: Int, isTaskAlive: (Int) -> Boolean): Int? {
        val existing = windows[uriRaw]
        if (existing != null && existing != taskId && isTaskAlive(existing)) return existing
        windows[uriRaw] = taskId
        return null
    }

    /** Releases the claim, but only if [taskId] still owns it. */
    @Synchronized
    fun release(uriRaw: String, taskId: Int) {
        if (windows[uriRaw] == taskId) windows.remove(uriRaw)
    }

    companion object {
        val instance = DocumentWindowRegistry()
    }
}
-