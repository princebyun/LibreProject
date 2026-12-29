package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.lok.DocumentPasswordRequiredException
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSecurityState
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SessionId
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages per-session OASIS ODF 1.2 encryption state and cached PBKDF2 [SealingKeyMaterial] so
 * password-protected sessions never re-run 100,000 PBKDF2 iterations on every autosave checkpoint.
 */
internal class SessionSealingStore(
    private val lokEngineGateway: LokEngineGateway,
    private val securityInspector: DocumentSecurityInspector,
) {
    private val entries = ConcurrentHashMap<String, SealingKeyMaterial>()

    /** Taken while the document was readable: a sealed file does not show them. */
    private val tabColors = ConcurrentHashMap<String, Map<String, String>>()

    fun isPasswordSealed(sessionId: SessionId): Boolean = entries.containsKey(sessionId.value)

    fun sealedSessionIds(): Set<String> = entries.keys

    fun rememberMaterial(sessionId: SessionId, material: SealingKeyMaterial, sheetTabColors: Map<String, String>? = null) {
        entries[sessionId.value] = material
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
     * Decrypts a sealed [workingFile] into a sibling `.seal_staging_` temporary file so the
     * persistent [workingFile] remains encrypted on disk at all times even if the process dies
     * mid-open (#18). Caller MUST delete the returned temp file in a `finally` block.
     */
    suspend fun unsealToTempForOpening(
        workingFile: File,
        password: String?,
        discardOnFailure: Boolean,
    ): Pair<File, SealingKeyMaterial> {
        val staging = stagingFileFor(workingFile)
        val result = if (password.isNullOrEmpty()) {
            Result.failure(DocumentPasswordRequiredException(isToModify = false, wrongPassword = false))
        } else {
            securityInspector.unsealToFile(workingFile, staging, password)
        }
        val error = result.exceptionOrNull()
        if (error != null) {
            staging.delete()
            if (discardOnFailure) workingFile.parentFile?.deleteRecursively()
            throw if (error is IncorrectArchivePasswordException) {
                DocumentPasswordRequiredException(isToModify = false, wrongPassword = true)
            } else {
                error
            }
        }
        return staging to result.getOrThrow()
    }

    /**
     * Saves the engine's document into the working copy, sealed with the cached key material when the
     * session is password-protected. The engine writes plaintext to a staging file next to it, which
     * is sealed straight into the working copy: the working copy itself is never plaintext, so a
     * process killed mid-save cannot leave (and later recover and save to the origin) an unprotected
     * document. A staging file left by such a kill is purged at the next start.
     */
    suspend fun saveEngineCopyAndSeal(session: DocumentSession): Result<Unit> = suspendRunCatching {
        val material = entries[session.sessionId.value]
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

    /**
     * Signs the open document over decrypted plaintext payload entries so signatures on encrypted
     * ODF documents survive re-sealing and reopening cleanly (#22).
     */
    suspend fun signWorkingCopy(
        session: DocumentSession,
        signPlainFile: suspend (plainFile: File, includeManifest: Boolean) -> DocumentSecurityState,
    ): DocumentSecurityState {
        val material = entries[session.sessionId.value]
        val workingFile = File(session.workingFilePath)
        if (material == null) {
            lokEngineGateway.saveWorkingCopy(session.sessionId).getOrThrow()
            return signPlainFile(workingFile, true)
        }
        val staging = stagingFileFor(workingFile)
        try {
            lokEngineGateway.saveWorkingCopy(session.sessionId, targetPath = staging.absolutePath).getOrThrow()
            val colors = SheetTabColorReader.read(staging)
            // Exclude META-INF/manifest.xml on encrypted docs: per-save random IVs rewrite manifest.xml.
            val signedPlainSecurity = signPlainFile(staging, false)
            securityInspector.savePasswordProtectedArchive(staging, workingFile, material).getOrThrow()
            rememberTabColors(session.sessionId, colors)
            return signedPlainSecurity.copy(
                isPasswordEncrypted = true,
                hasUnencryptedEntries = OdfArchiveSealer.hasUnencryptedPayloadEntries(workingFile),
            )
        } finally {
            staging.delete()
        }
    }

    /**
     * Inspects signatures of [session]'s working copy against plaintext payload entries when the
     * session is password-sealed, so signature verification never hashes encrypted bytes (#22).
     */
    suspend fun inspectSessionSecurity(session: DocumentSession): DocumentSecurityState {
        val workingFile = File(session.workingFilePath)
        val material = entries[session.sessionId.value]
        if (material == null || !OdfArchiveSealer.isSealed(workingFile)) {
            return securityInspector.inspectSecurity(workingFile.absolutePath)
        }
        val staging = stagingFileFor(workingFile)
        return try {
            securityInspector.unsealWithKeyMaterial(workingFile, staging, material).getOrThrow()
            securityInspector.inspectSecurity(
                workingFilePath = staging.absolutePath,
                overrideEncrypted = true,
                overrideHasUnencryptedEntries = OdfArchiveSealer.hasUnencryptedPayloadEntries(workingFile),
            )
        } catch (_: Throwable) {
            securityInspector.inspectSecurity(workingFile.absolutePath)
        } finally {
            staging.delete()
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
        val material = entries[sessionId.value] ?: return
        securityInspector.savePasswordProtectedArchive(exportFile, exportFile, material).getOrThrow()
    }

    /**
     * Atomically installs [password]'s derived key material for [session] across [block]. If [block]
     * fails, the previous sealing entry comes back, and with it the working copy as it was.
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
            val previous = entries.put(sessionId, material)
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

    /**
     * Atomically removes password sealing for [session] across [block] (G16). On any failure,
     * restores the previous sealing entry and encrypted working copy untouched.
     */
    suspend fun <T> withRemovedPassword(
        session: DocumentSession,
        block: suspend () -> T,
    ): T {
        val sessionId = session.sessionId.value
        val workingFile = File(session.workingFilePath)
        val backup = stagingFileFor(workingFile)
        try {
            AtomicFiles.copyFileAtomically(workingFile, backup)
            val previous = entries.remove(sessionId)
            return try {
                block()
            } catch (t: Throwable) {
                if (previous != null) {
                    entries[sessionId] = previous
                }
                runCatching { AtomicFiles.replaceAtomically(backup, workingFile) }.onFailure(t::addSuppressed)
                throw t
            }
        } finally {
            backup.delete()
        }
    }
}
