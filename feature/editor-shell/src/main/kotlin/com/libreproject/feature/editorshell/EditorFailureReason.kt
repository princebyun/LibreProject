package com.libreproject.feature.editorshell

import android.database.sqlite.SQLiteFullException
import androidx.annotation.StringRes
import com.libreproject.core.data.DocumentNameTakenException
import com.libreproject.core.data.DocumentRenameUnsupportedException
import com.libreproject.core.data.InsufficientStorageException
import com.libreproject.core.data.OriginNotWritableException
import com.libreproject.core.data.OriginRestoreFailedException
import com.libreproject.core.data.UnusableWorkingCopyException
import com.libreproject.core.lok.DelimitedTextMultipleSheetsException
import com.libreproject.core.lok.LokEngineOperationException
import java.io.FileNotFoundException

/** The error to show for [failure]: with its reason in the user's words where there is one. */
internal fun errorFor(@StringRes messageRes: Int, failure: Throwable): EditorSideEffect.ShowError {
    val causes = generateSequence(failure) { it.cause }.take(MAX_CAUSES).toList()
    val reasonRes = when {
        failure is DelimitedTextMultipleSheetsException -> R.string.editor_error_reason_csv_multi_sheet
        failure is DocumentNameTakenException -> R.string.editor_error_reason_name_taken
        failure is DocumentRenameUnsupportedException -> R.string.editor_error_reason_rename_unsupported
        failure is OriginRestoreFailedException -> R.string.editor_error_reason_restore_failed
        failure is OriginNotWritableException -> R.string.editor_error_reason_read_only
        causes.any(::isStorageFull) -> R.string.editor_error_reason_no_space
        failure is FileNotFoundException -> R.string.editor_error_reason_unavailable
        else -> null
    }
    // The app's own checks speak to developers; what the system or the engine reports may help the user.
    val engineFailure = causes.firstNotNullOfOrNull { it as? LokEngineOperationException }
    val isInternal = failure is IllegalStateException || failure is IllegalArgumentException ||
        failure is UnsupportedOperationException || failure is UnusableWorkingCopyException
    return EditorSideEffect.ShowError(
        messageRes = messageRes,
        detail = when {
            reasonRes != null -> null
            engineFailure != null -> engineFailure.nativeMessage
            isInternal -> null
            else -> failure.message
        },
        detailRes = reasonRes,
    )
}

private fun isStorageFull(failure: Throwable): Boolean =
    failure is InsufficientStorageException || failure is SQLiteFullException ||
        failure.message.orEmpty().let { "ENOSPC" in it || "No space left" in it }

private const val MAX_CAUSES = 8
