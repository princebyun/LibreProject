package com.libreproject.feature.editorshell

import androidx.annotation.StringRes
import com.libreproject.core.data.OriginNotWritableException
import com.libreproject.core.data.OriginRestoreFailedException
import com.libreproject.core.data.UnusableWorkingCopyException
import java.io.FileNotFoundException

/** The error to show for [failure]: with its reason in the user's words where there is one. */
internal fun errorFor(@StringRes messageRes: Int, failure: Throwable): EditorSideEffect.ShowError {
    val reasonRes = when {
        failure is OriginRestoreFailedException -> R.string.editor_error_reason_restore_failed
        failure is OriginNotWritableException -> R.string.editor_error_reason_read_only
        generateSequence(failure) { it.cause }.any { "ENOSPC" in it.message.orEmpty() } -> R.string.editor_error_reason_no_space
        failure is FileNotFoundException -> R.string.editor_error_reason_unavailable
        else -> null
    }
    // The app's own checks speak to developers; what the system reports may help the user.
    val isInternal = failure is IllegalStateException || failure is IllegalArgumentException ||
        failure is UnsupportedOperationException || failure is UnusableWorkingCopyException
    return EditorSideEffect.ShowError(
        messageRes = messageRes,
        detail = failure.message.takeIf { reasonRes == null && !isInternal },
        detailRes = reasonRes,
    )
}
