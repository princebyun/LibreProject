package com.libreproject.core.data

import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.lok.LokEngineGateway
import kotlin.coroutines.cancellation.CancellationException
import java.io.File

/**
 * Purges stale plaintext temp artifacts and orphaned clean session directories while preserving
 * conflicts, crash-recoverable sessions, live sessions, and leftover origin write backups.
 */
internal class WorkingSandboxCleaner(
    private val originConnector: DocumentOriginConnector,
    private val sessionJournalDao: SessionJournalDao,
) {
    suspend fun cleanupStaleTempArtifacts(
        liveSessionIds: Set<String>,
        sealedSessionIds: Set<String>,
        startedBefore: Long,
    ): Int {
        suspendRunCatching { sessionJournalDao.deleteFinished(startedBefore, liveSessionIds.toSet()) }
        val rootDir = originConnector.workingSessionsRootDir()
        if (!rootDir.isDirectory) return 0
        var removed = 0

        for (tempDirName in listOf(
            WorkingCopyCoordinator.PRINT_SPOOL_DIR,
            WorkingCopyCoordinator.COMPARE_CACHE_DIR,
            WorkingCopyCoordinator.NEW_DOC_STAGING_DIR,
        )) {
            val dir = File(rootDir, tempDirName)
            if (dir.isDirectory) {
                dir.listFiles().orEmpty().forEach { child ->
                    if (child.deleteRecursively()) removed += 1
                }
            }
        }
        // An app that got one may read it only when it sends it, and that read starts this very process.
        val sentBefore = System.currentTimeMillis() - ShareOutbox.KEEP_MILLIS
        File(rootDir, ShareOutbox.DIR).listFiles().orEmpty()
            .filter { it.lastModified() < sentBefore }
            .forEach { if (it.deleteRecursively()) removed += 1 }
        removed += DocumentVersionFiles(originConnector).purgeStaleIncomingFiles()
        preserveLeftoverOriginBackups(rootDir)

        val recoverableIds = try {
            sessionJournalDao.findRecoverableSessionIds().toSet()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Fail closed: without the journal no directory can be told apart from a recoverable one.
            return removed
        }

        val reservedDirs = setOf(
            WorkingCopyCoordinator.PRINT_SPOOL_DIR,
            WorkingCopyCoordinator.COMPARE_CACHE_DIR,
            WorkingCopyCoordinator.NEW_DOC_STAGING_DIR,
            WorkingCopyCoordinator.ORIGIN_BACKUP_DIR,
            WorkingCopyCoordinator.PRESERVED_BACKUP_DIR,
            WorkingCopyCoordinator.CONFLICTS_DIR,
            DocumentVersionFiles.VERSIONS_DIR,
            WebDavLinkFiles.DIR,
            ShareOutbox.DIR,
        )
        val staleTempCutoffMs = System.currentTimeMillis() - STALE_ODB_TEMP_GRACE_MS
        rootDir.listFiles().orEmpty().forEach { entry ->
            if (entry.isFile &&
                ODB_TEMP_FILE_REGEX.matches(entry.name) &&
                entry.lastModified() in 1L until staleTempCutoffMs
            ) {
                if (entry.delete()) removed += 1
                return@forEach
            }
            if (!entry.isDirectory) return@forEach
            if (entry.name in reservedDirs) return@forEach
            if (entry.name in liveSessionIds) return@forEach
            if (entry.name in recoverableIds || entry.name in sealedSessionIds) {
                // Keep ONLY the journal's working copy inside recoverable session directories;
                // purge all staging, export, outline, formula, and pasted plaintext artifacts (#45).
                val workingName = suspendRunCatching {
                    sessionJournalDao.findBySessionId(entry.name)?.workingFilePath?.let { File(it).name }
                }.getOrNull()
                entry.listFiles().orEmpty()
                    .filter { child ->
                        if (workingName != null) {
                            val keepBaseTablePart = workingName == OdbWorkingCopyStore.DRAFT_FILE_NAME &&
                                child.isFile &&
                                child.name.startsWith("table_") &&
                                child.name.endsWith(".json")
                            child.name != workingName && !keepBaseTablePart
                        } else {
                            child.isFile && PLAINTEXT_PREFIXES.any(child.name::startsWith)
                        }
                    }
                    .forEach { if (it.deleteRecursively()) removed += 1 }
                return@forEach
            }
            if (entry.deleteRecursively()) removed += 1
        }
        return removed
    }

    /** Forgets a session with nothing left to recover: its journal row and its directory. */
    suspend fun forgetSession(sessionId: String, workingFilePath: String) {
        sessionJournalDao.delete(sessionId)
        deleteSessionDirectoryIfOwned(sessionId, workingFilePath)
    }

    fun deleteSessionDirectoryIfOwned(sessionId: String, workingFilePath: String) {
        val workingFile = File(workingFilePath)
        val sessionDir = workingFile.parentFile ?: return
        val rootCanonical = runCatching { originConnector.workingSessionsRootDir().canonicalFile }.getOrNull() ?: return
        val dirCanonical = runCatching { sessionDir.canonicalFile }.getOrNull() ?: return
        if (dirCanonical.parentFile == rootCanonical && dirCanonical.name == sessionId) {
            runCatching { dirCanonical.deleteRecursively() }
        }
    }

    /** A backup left by a process killed while writing an origin may be its only intact copy. */
    private fun preserveLeftoverOriginBackups(rootDir: File) {
        listOf(WorkingCopyCoordinator.ORIGIN_BACKUP_DIR, WorkingCopyCoordinator.PRESERVED_BACKUP_DIR)
            .flatMap { File(rootDir, it).listFiles().orEmpty().filter(File::isFile) }
            .forEach { backup ->
                if (backup.length() == 0L) {
                    backup.delete()
                    return@forEach
                }
                runCatching {
                    KeptCopyFiles.keepBackup(backup, KeptCopyFiles.directory(originConnector))
                }
            }
    }

    private companion object {
        const val STALE_ODB_TEMP_GRACE_MS = 60_000L
        val PLAINTEXT_PREFIXES = listOf(
            WorkingCopyCoordinator.SEAL_STAGING_PREFIX,
            WorkingCopyCoordinator.OUTLINE_PREFIX,
            "export_",
            ".seal_entry_",
            ".unseal_entry_",
            LokEngineGateway.FORMULA_VIEW_PREFIX,
            LokEngineGateway.PASTED_IMAGE_PREFIX,
        )
        val ODB_TEMP_FILE_REGEX = Regex("""(?:\.odb_origin_check_\d+|odb_(?:(?:open|base|save|saveas)_\d+\.odb|tables_\d+\.json|csv_\d+\.[ct]sv))""")
    }
}
