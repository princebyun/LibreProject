package com.libreproject.app

import android.app.ActivityManager
import android.content.Context
import android.os.Build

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

    /** The live window showing [uriRaw], or `null` when the document is not open. */
    @Synchronized
    fun ownerOf(uriRaw: String, isTaskAlive: (Int) -> Boolean): Int? = windows[uriRaw]?.takeIf(isTaskAlive)

    /** Releases the claim, but only if [taskId] still owns it. */
    @Synchronized
    fun release(uriRaw: String, taskId: Int) {
        if (windows[uriRaw] == taskId) windows.remove(uriRaw)
    }

    companion object {
        val instance = DocumentWindowRegistry()
    }
}

/** This app's task [id], or `null` once it is gone (closed or swiped away). */
internal fun Context.findAppTask(id: Int): ActivityManager.AppTask? {
    val manager = getSystemService(ActivityManager::class.java) ?: return null
    return manager.appTasks.firstOrNull { task ->
        val info = runCatching { task.taskInfo }.getOrNull() ?: return@firstOrNull false
        val taskIdOfInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.taskId
        } else {
            @Suppress("DEPRECATION")
            info.persistentId
        }
        taskIdOfInfo == id
    }
}

/** The task id of the live window showing [uriRaw], or `null` when the document is not open. */
internal fun Context.documentWindowOf(uriRaw: String): Int? =
    DocumentWindowRegistry.instance.ownerOf(uriRaw) { id -> findAppTask(id) != null }
