package com.libreproject.feature.home

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.annotation.StringRes
import com.libreproject.core.data.DeviceStorageFullException
import com.libreproject.core.data.DocumentNameTakenException
import com.libreproject.core.data.DocumentRenameUnsupportedException
import com.libreproject.core.data.InsufficientStorageException
import com.libreproject.core.data.OriginNotWritableException
import java.io.FileNotFoundException

/** Why something failed, as far as the user can do something about it. */
enum class HomeFailure(@StringRes internal val reasonRes: Int?) {
    NO_SPACE(R.string.home_failure_no_space),
    FILE_MISSING(R.string.home_failure_file_missing),
    NO_ACCESS(R.string.home_failure_no_access),
    NAME_TAKEN(R.string.home_failure_name_taken),
    RENAME_UNSUPPORTED(R.string.home_failure_rename_unsupported),
    NOT_A_TEMPLATE(R.string.home_failure_not_a_template),
    NOT_A_FONT(R.string.home_failure_not_a_font),
    CREDENTIALS(R.string.home_failure_credentials),
    UNKNOWN(null),
}

/** The reason for [failure]; [otherwise] when its type does not tell. */
internal fun homeFailureOf(failure: Throwable, otherwise: HomeFailure = HomeFailure.UNKNOWN): HomeFailure {
    val causes = generateSequence(failure) { it.cause }.take(MAX_CAUSES).toList()
    return when {
        causes.any(::isStorageFull) -> HomeFailure.NO_SPACE
        failure is DocumentNameTakenException -> HomeFailure.NAME_TAKEN
        failure is DocumentRenameUnsupportedException -> HomeFailure.RENAME_UNSUPPORTED
        failure is FileNotFoundException -> HomeFailure.FILE_MISSING
        failure is OriginNotWritableException || failure is SecurityException -> HomeFailure.NO_ACCESS
        else -> otherwise
    }
}

private fun isStorageFull(failure: Throwable): Boolean =
    failure is InsufficientStorageException || failure is DeviceStorageFullException || failure is SQLiteFullException ||
        failure.message.orEmpty().let { "ENOSPC" in it || "No space left" in it }

/** What went wrong ([messageRes]), followed by the reason where it is known. */
internal fun Context.failureText(@StringRes messageRes: Int, failure: HomeFailure): String =
    listOfNotNull(getString(messageRes), failure.reasonRes?.let(::getString)).joinToString(" ")

private const val MAX_CAUSES = 8
