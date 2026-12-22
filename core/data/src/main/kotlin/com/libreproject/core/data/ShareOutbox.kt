package com.libreproject.core.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** A copy ready to be handed to another app. */
data class SharedFile(
    val file: File,
    /** The receiver cannot open it without the document's password. */
    val needsPassword: Boolean,
)

/**
 * Copies handed to other apps. They get their own folder, the only one other apps can be let into.
 * The receiving app may read a copy long after it was sent, so the startup cleanup keeps it for a day.
 */
@Singleton
class ShareOutbox @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    private val sessionJournalDao: SessionJournalDao,
    private val securityInspector: DocumentSecurityInspector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    /** A copy of the saved document at [uri]; fails when it has edits that are not in that file yet. */
    suspend fun prepareSavedDocument(uri: DocumentUri, displayName: String): Result<SharedFile> = withContext(ioDispatcher) {
        suspendRunCatching {
            sessionJournalDao.requireNoUnsavedEdits(uri)
            val target = newFile(originConnector, displayName)
            try {
                originConnector.copyToWorkingFile(uri, target).getOrThrow()
                SharedFile(target, needsPassword = securityInspector.isPasswordSealedArchive(target))
            } catch (failure: Throwable) {
                target.parentFile?.deleteRecursively()
                throw failure
            }
        }
    }

    internal companion object {
        const val DIR = "share_outbox"
        const val KEEP_MILLIS = 24 * 60 * 60 * 1000L

        /** Where to write a file the receiving app sees as [displayName]. */
        fun newFile(originConnector: DocumentOriginConnector, displayName: String): File {
            val dir = File(File(originConnector.workingSessionsRootDir(), DIR), UUID.randomUUID().toString())
            dir.mkdirs()
            return File(dir, OfficeFormats.safeLeafName(displayName) ?: "document")
        }
    }
}

/** Gives other apps read access to the files in [ShareOutbox], one at a time. */
class SharedDocumentsProvider : FileProvider()

/** What another app reads [file], which must come from the [ShareOutbox], through. */
internal fun Context.sharedDocumentUri(file: File): Uri =
    FileProvider.getUriForFile(this, "$packageName.shared_documents", file)

/** Opens the system's share sheet for [path], a file from the [ShareOutbox]. */
fun Context.showShareSheet(path: String, needsPassword: Boolean) {
    val file = File(path)
    val uri = sharedDocumentUri(file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = OfficeFormats.mimeTypeForExtension(file.extension)
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        // The grant follows the clip data; the extra alone does not carry it through the chooser.
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(send, null))
    // A toast, unlike a snackbar, stays visible above the share sheet.
    if (needsPassword) Toast.makeText(this, R.string.share_needs_password, Toast.LENGTH_LONG).show()
}
