package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.lok.DocumentPasswordRequiredException
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SessionId
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages per-session AES-256-GCM sealing state and cached PBKDF2 [SealingKeyMaterial] so
 * password-protected sessions never re-run 600,000 PBKDF2 iterations on every autosave checkpoint.
 */
internal class SessionSealingStore(
    private val lokEngineGateway: LokEngineGateway,
    private val securityInspector: DocumentSecurityInspector,
) {
    private sealed interface SealingEntry {
        data class PendingPassword(val password: String) : SealingEntry
        data class Derived(val material: SealingKeyMaterial) : SealingEntry
    }

    private val entries = ConcurrentHashMap<String, SealingEntry>()

    /** Taken while the document was readable: a sealed file does not show them. */
    private val tabColors = ConcurrentHashMap<String, Map<String, String>>()

    fun enablePasswordSealing(sessionId: SessionId, password: String) {
        require(password.isNotEmpty()) { "Encryption password must not be empty" }
        entries[sessionId.value] = SealingEntry.PendingPassword(password)
    }

    fun isPasswordSealed(sessionId: SessionId): Boolean = entries.containsKey(sessionId.value)

    fun sealedSessionIds(): Set<String> = entries.keys

    fun rememberMaterial(sessionId: SessionId, material: SealingKeyMaterial, sheetTabColors: Map<String, String>? = null) {
        entries[sessionId.value] = SealingEntry.Derived(material)
        rememberTabColors(sessionId, sheetTabColors)
    }

    /** What [SheetTabColorReader] found in the document sealed last, `null` when it could not tell. */
    fun sheetTabColors(sessionId: SessionId): Map<String, String>? = tabColors[sessionId.value]

    private fun rememberTabColors(sessionId: SessionId, colors: Map<String, String>?) {
        if (colors != null) tabColors[sessionId.value] = colors
    }

    fun remove(sessionId: String) {
        entries.remove(sessionId)
        tabColors.remove(sessionId)
    }

    /**
     * Decrypts a sealed working copy in place for the engine to load, returning cached
     * [SealingKeyMaterial] ready for immediate re-sealing. Missing/wrong passwords surface as
     * [DocumentPasswordRequiredException].
     */
    suspend fun unsealForOpening(
        workingFile: File,
        password: String?,
        discardOnFailure: Boolean,
    ): SealingKeyMaterial {
        val result = if (password.isNullOrEmpty()) {
            Result.failure(DocumentPasswordRequiredException(isToModify = false, wrongPassword = false))
        } else {
            securityInspector.restoreAndDeriveKeyMaterial(workingFile, password)
        }
        val error = result.exceptionOrNull()
        if (error != null) {
            if (discardOnFailure) workingFile.parentFile?.deleteRecursively()
            throw if (error is IncorrectArchivePasswordException) {
                DocumentPasswordRequiredException(isToModify = false, wrongPassword = true)
            } else {
                error
            }
        }
        return result.getOrThrow()
    }

    suspend fun resealWithMaterial(workingFile: File, material: SealingKeyMaterial): Result<Unit> =
        securityInspector.savePasswordProtectedArchive(workingFile, workingFile, material)

    /**
     * Saves the engine's document into the working copy, sealed with the cached key material when the
     * session is password-protected. The engine writes plaintext to a staging file next to it, which
     * is sealed straight into the working copy: the working copy itself is never plaintext, so a
     * process killed mid-save cannot leave (and later recover and save to the origin) an unprotected
     * document. A staging file left by such a kill is purged at the next start.
     */
    suspend fun saveEngineCopyAndSeal(session: DocumentSession): Result<Unit> = suspendRunCatching {
        val material = resolveMaterial(session.sessionId.value)
        if (material == null) {
            lokEngineGateway.saveWorkingCopy(session.sessionId).getOrThrow()
            return@suspendRunCatching
        }
        val workingFile = File(session.workingFilePath)
        val staging = stagingFileFor(workingFile)
        try {
            lokEngineGateway.saveWorkingCopy(session.sessionId, targetPath = staging.absolutePath).getOrThrow()
            val colors = SheetTabColorReader.read(staging)
            securityInspector.savePasswordProtectedArchive(staging, workingFile, material).getOrThrow()
            rememberTabColors(session.sessionId, colors)
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    /** Next to [workingFile], under a name that is purged at the next start. */
    private fun stagingFileFor(workingFile: File) = File(
        workingFile.absoluteFile.parentFile,
        "${WorkingCopyCoordinator.SEAL_STAGING_PREFIX}${System.nanoTime()}.${workingFile.extension.ifBlank { "tmp" }}",
    )

    /** Re-encrypts an exported OpenDocument copy when its source session is password-sealed. */
    suspend fun sealExportIfNeeded(sessionId: SessionId, exportFile: File, safeExt: String) {
        if (!exportFile.exists() || safeExt !in OdfFormats.OPEN_DOCUMENT_EXTENSIONS) return
        val material = resolveMaterial(sessionId.value) ?: return
        securityInspector.savePasswordProtectedArchive(exportFile, exportFile, material).getOrThrow()
    }

    /**
     * Atomically installs [password]'s derived key material for [session] across [block]. If [block]
     * fails, the previous sealing entry comes back, and with it the working copy as it was: one sealed
     * with a password that does not count could not be opened by anyone it is shared with.
     */
    suspend fun <T> withAppliedPassword(
        session: DocumentSession,
        password: String,
        block: suspend () -> T,
    ): T {
        val sessionId = session.sessionId.value
        val workingFile = File(session.workingFilePath)
        val backup = stagingFileFor(workingFile)
        val material = securityInspector.deriveSealingKeyMaterial(password)
        try {
            AtomicFiles.copyFileAtomically(workingFile, backup)
            val previous = entries.put(sessionId, SealingEntry.Derived(material))
            return try {
                block()
            } catch (t: Throwable) {
                if (previous != null) {
                    entries[sessionId] = previous
                } else {
                    entries.remove(sessionId)
                }
                runCatching { AtomicFiles.replaceAtomically(backup, workingFile) }.onFailure(t::addSuppressed)
                throw t
            }
        } finally {
            backup.delete()
        }
    }

    private suspend fun resolveMaterial(sessionId: String): SealingKeyMaterial? {
        return when (val current = entries[sessionId]) {
            null -> null
            is SealingEntry.Derived -> current.material
            is SealingEntry.PendingPassword -> {
                val derived = securityInspector.deriveSealingKeyMaterial(current.password)
                entries.replace(sessionId, current, SealingEntry.Derived(derived))
                derived
            }
        }
    }
}
