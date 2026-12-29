package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Breakdown of internal app storage usage for Settings storage management (G18). */
data class AppStorageBreakdown(
    val appDocumentsBytes: Long = 0L,
    val versionsBytes: Long = 0L,
    val keptCopiesBytes: Long = 0L,
    val customFontsBytes: Long = 0L,
    val tempCachesBytes: Long = 0L,
    val usableDiskBytes: Long = 0L,
) {
    val totalManagedBytes: Long
        get() = appDocumentsBytes + versionsBytes + keptCopiesBytes + customFontsBytes + tempCachesBytes
}

/** Measures and cleans non-destructive internal storage areas (version history & temp caches, G18). */
@Singleton
class StorageMaintenanceStore @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun measureUsage(): AppStorageBreakdown = withContext(ioDispatcher) {
        val sessionsRoot = originConnector.workingSessionsRootDir()
        val appRoot = sessionsRoot.parentFile ?: sessionsRoot
        val appDocsDir = originConnector.appDocumentsDir()
        val versionsDir = File(sessionsRoot, DocumentVersionFiles.VERSIONS_DIR)
        val keptDir = KeptCopyFiles.directory(originConnector)
        val fontsDir = File(appRoot, "custom_fonts")
        val tempDirs = listOf(
            File(sessionsRoot, WorkingCopyCoordinator.PRINT_SPOOL_DIR),
            File(sessionsRoot, WorkingCopyCoordinator.COMPARE_CACHE_DIR),
            File(sessionsRoot, WorkingCopyCoordinator.NEW_DOC_STAGING_DIR),
            File(sessionsRoot, ShareOutbox.DIR),
        )
        AppStorageBreakdown(
            appDocumentsBytes = directoryBytes(appDocsDir),
            versionsBytes = directoryBytes(versionsDir),
            keptCopiesBytes = directoryBytes(keptDir),
            customFontsBytes = directoryBytes(fontsDir),
            tempCachesBytes = tempDirs.sumOf(::directoryBytes),
            usableDiskBytes = sessionsRoot.usableSpace.coerceAtLeast(0L),
        )
    }

    /** Clears stored document version history to reclaim internal storage (G18). */
    suspend fun clearVersionHistory(): Long = withContext(ioDispatcher) {
        val versionsDir = File(originConnector.workingSessionsRootDir(), DocumentVersionFiles.VERSIONS_DIR)
        val before = directoryBytes(versionsDir)
        versionsDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        (before - directoryBytes(versionsDir)).coerceAtLeast(0L)
    }

    /** Clears print spool, compare cache, and share outbox temp files (G18), but none that may still be in use. */
    suspend fun clearTempCaches(): Long = withContext(ioDispatcher) {
        val sessionsRoot = originConnector.workingSessionsRootDir()
        val dirs = listOf(
            File(sessionsRoot, WorkingCopyCoordinator.PRINT_SPOOL_DIR),
            File(sessionsRoot, WorkingCopyCoordinator.COMPARE_CACHE_DIR),
            File(sessionsRoot, WorkingCopyCoordinator.NEW_DOC_STAGING_DIR),
            File(sessionsRoot, ShareOutbox.DIR),
        )
        val before = dirs.sumOf(::directoryBytes)
        val unusedSince = System.currentTimeMillis() - IN_USE_MILLIS
        dirs.forEach { dir ->
            dir.listFiles().orEmpty().filter { it.lastModified() < unusedSince }.forEach { it.deleteRecursively() }
        }
        (before - dirs.sumOf(::directoryBytes)).coerceAtLeast(0L)
    }

    private companion object {
        /** A print job or an app that was sent a file may read it this long after it was made. */
        const val IN_USE_MILLIS = 60L * 60L * 1000L
    }

    private fun directoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
