package com.libreproject.core.data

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

    fun enablePasswordSealing(sessionId: SessionId, password: String) {
        require(password.isNotEmpty()) { "Encryption password must not be empty" }
        entries[sessionId.value] = SealingEntry.PendingPassword(password)
    }

    fun isPasswordSealed(sessionId: SessionId): Boolean = entries.containsKey(sessionId.value)

    fun sealedSessionIds(): Set<String> = entries.keys

    fun rememberMaterial(sessionId: SessionId, material: SealingKeyMaterial) {
        entries[sessionId.value] = SealingEntry.Derived(material)
    }

    fun remove(sessionId: String) {
        entries.remove(sessionId)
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

    /** Lets the engine write the working copy, then re-encrypts it using cached key material. */
    suspend fun saveEngineCopyAndSeal(session: DocumentSession): Result<Unit> = suspendRunCatching {
        lokEngineGateway.saveWorkingCopy(session.sessionId).getOrThrow()
        val material = resolveMaterial(session.sessionId.value) ?: return@suspendRunCatching
        val workingFile = File(session.workingFilePath)
        securityInspector.savePasswordProtectedArchive(workingFile, workingFile, material).getOrThrow()
    }

    /** Re-encrypts an exported OpenDocument copy when its source session is password-sealed. */
    suspend fun sealExportIfNeeded(sessionId: SessionId, exportFile: File, safeExt: String) {
        if (!exportFile.exists() || safeExt !in OdfFormats.OPEN_DOCUMENT_EXTENSIONS) return
        val material = resolveMaterial(sessionId.value) ?: return
        securityInspector.savePasswordProtectedArchive(exportFile, exportFile, material).getOrThrow()
    }

    /**
     * Atomically installs [password]'s derived key material for [sessionId] across [block],
     * restoring any previous sealing entry if [block] fails.
     */
    suspend fun <T> withAppliedPassword(
        sessionId: SessionId,
        password: String,
        block: suspend () -> T,
    ): T {
        val material = securityInspector.deriveSealingKeyMaterial(password)
        val previous = entries.put(sessionId.value, SealingEntry.Derived(material))
        return try {
            block()
        } catch (t: Throwable) {
            if (previous != null) {
                entries[sessionId.value] = previous
            } else {
                entries.remove(sessionId.value)
            }
            throw t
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
