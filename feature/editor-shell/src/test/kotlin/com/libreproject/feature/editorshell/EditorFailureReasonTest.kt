package com.libreproject.feature.editorshell

import com.libreproject.core.data.DocumentNameTakenException
import com.libreproject.core.data.DocumentRenameUnsupportedException
import com.libreproject.core.data.InsufficientStorageException
import com.libreproject.core.lok.LokEngineOperationException
import com.libreproject.core.data.OriginNotWritableException
import com.libreproject.core.data.OriginRestoreFailedException
import com.libreproject.core.data.UnusableWorkingCopyException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class EditorFailureReasonTest {

    private val message = R.string.editor_error_save

    @Test
    fun knownReasons_areGivenInTheUsersWordsWithoutPathsOrAddresses() {
        val diskFull = IOException("write failed", IOException("ENOSPC (No space left on device)"))
        for ((failure, reason) in listOf(
            DocumentNameTakenException("a.odt") to R.string.editor_error_reason_name_taken,
            DocumentRenameUnsupportedException("content://provider/1") to R.string.editor_error_reason_rename_unsupported,
            OriginRestoreFailedException(diskFull, "/data/kept/a.odt") to R.string.editor_error_reason_restore_failed,
            OriginNotWritableException("content://provider/1") to R.string.editor_error_reason_read_only,
            diskFull to R.string.editor_error_reason_no_space,
            FileNotFoundException("/data/a.odt") to R.string.editor_error_reason_unavailable,
        )) {
            assertEquals(EditorSideEffect.ShowError(message, detailRes = reason), errorFor(message, failure))
        }
    }

    @Test
    fun otherFailures_keepTheSystemsMessageButNotTheAppsOwnChecks() {
        assertEquals(EditorSideEffect.ShowError(message, "connection reset"), errorFor(message, IOException("connection reset")))
        assertEquals(EditorSideEffect.ShowError(message), errorFor(message, IllegalStateException("Session not found")))
        assertEquals(EditorSideEffect.ShowError(message), errorFor(message, IllegalArgumentException("must not be empty")))
        assertEquals(EditorSideEffect.ShowError(message), errorFor(message, UnsupportedOperationException("needs the full engine")))
        assertEquals(EditorSideEffect.ShowError(message), errorFor(message, UnusableWorkingCopyException("missing: /data/a.odt")))
    }

    @Test
    fun engineFailures_sayWhatTheEngineSaid_andFullStorageIsNamed() {
        assertEquals(EditorSideEffect.ShowError(message, "General I/O error"), errorFor(message, LokEngineOperationException("General I/O error")))
        for (failure in listOf(InsufficientStorageException(10, 1), LokEngineOperationException("No space left on device"))) {
            assertEquals(R.string.editor_error_reason_no_space, errorFor(message, failure).detailRes)
        }
    }
}
