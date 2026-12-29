package com.libreproject.feature.editorshell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat

private data class SafExportRequest(
    val format: ExportFormat,
    val suggestedFileName: String,
)

private class CreateTypedDocumentContract : ActivityResultContract<SafExportRequest, Uri?>() {
    override fun createIntent(context: Context, input: SafExportRequest): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.format.mimeType
            putExtra(Intent.EXTRA_TITLE, input.suggestedFileName)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        return if (resultCode == Activity.RESULT_OK) intent?.data else null
    }
}

/** Opens the system file pickers of the editor; each result comes back as an [EditorIntent]. */
internal class EditorDocumentPickers(
    val exportDocument: (ExportFormat, displayName: String) -> Unit,
    val saveAsDocument: (ExportFormat, displayName: String) -> Unit,
    val saveEditableCopy: (ExportFormat, displayName: String) -> Unit,
    val insertImage: () -> Unit,
    val compareDocument: () -> Unit,
    val pickPkcs12Certificate: () -> Unit = {},
)

private val PKCS12_MIME_TYPES = arrayOf(
    "application/x-pkcs12",
    "application/pkcs12",
    "*/*",
)

private val COMPARABLE_MIME_TYPES = arrayOf(
    "application/vnd.oasis.opendocument.text",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.oasis.opendocument.spreadsheet",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.oasis.opendocument.presentation",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "application/vnd.oasis.opendocument.graphics",
    "application/msword",
    "application/rtf",
    "text/plain",
    "*/*",
)

/**
 * A file that [isOpenInAnotherWindow] is never written to: that window would later save over it, or
 * lose track of its own origin. [onTargetInUse] tells the user to pick another one.
 */
@Composable
internal fun rememberEditorDocumentPickers(
    isOpenInAnotherWindow: (DocumentUri) -> Boolean,
    onTargetInUse: () -> Unit,
    onIntent: (EditorIntent) -> Unit,
    onPkcs12Picked: (DocumentUri) -> Unit = {},
): EditorDocumentPickers {
    val latestIsOpen by rememberUpdatedState(isOpenInAnotherWindow)
    val latestOnTargetInUse by rememberUpdatedState(onTargetInUse)
    val latestOnIntent by rememberUpdatedState(onIntent)
    val latestOnPkcs12Picked by rememberUpdatedState(onPkcs12Picked)
    val acceptsTarget: (DocumentUri) -> Boolean = remember {
        { target ->
            val inUse = latestIsOpen(target)
            if (inUse) latestOnTargetInUse()
            !inUse
        }
    }
    val exportDocument = rememberTargetPicker(persistAccess = false, acceptsTarget) { format, target ->
        latestOnIntent(EditorIntent.ExportDocument(format, target))
    }
    val saveAsDocument = rememberTargetPicker(persistAccess = true, acceptsTarget) { format, target ->
        latestOnIntent(EditorIntent.SaveAsDocument(format, target))
    }
    val saveEditableCopy = rememberTargetPicker(persistAccess = true, acceptsTarget) { format, target ->
        latestOnIntent(EditorIntent.SaveEditableCopyAndOpen(format, target))
    }
    val insertImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
        if (selected != null) latestOnIntent(EditorIntent.InsertImageFromUri(DocumentUri(selected.toString())))
    }
    val compareDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
        if (selected != null) latestOnIntent(EditorIntent.CompareWithDocument(DocumentUri(selected.toString())))
    }
    val pkcs12Launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
        if (selected != null) latestOnPkcs12Picked(DocumentUri(selected.toString()))
    }
    return remember(exportDocument, saveAsDocument, saveEditableCopy, insertImageLauncher, compareDocumentLauncher, pkcs12Launcher) {
        EditorDocumentPickers(
            exportDocument = exportDocument,
            saveAsDocument = saveAsDocument,
            saveEditableCopy = saveEditableCopy,
            insertImage = { insertImageLauncher.launch(arrayOf("image/*")) },
            compareDocument = { compareDocumentLauncher.launch(COMPARABLE_MIME_TYPES) },
            pickPkcs12Certificate = { pkcs12Launcher.launch(PKCS12_MIME_TYPES) },
        )
    }
}

/**
 * Asks where to write a file. [persistAccess] keeps the access grant after this window closes, for
 * targets that become the edited document.
 */
@Composable
private fun rememberTargetPicker(
    persistAccess: Boolean,
    acceptsTarget: (DocumentUri) -> Boolean,
    onTargetPicked: (ExportFormat, DocumentUri) -> Unit,
): (ExportFormat, String) -> Unit {
    val context = LocalContext.current
    // The SAF picker can outlive this Activity (rotation, process death while the system picker is
    // up): keep the requested format across recreation so the picker result is not dropped.
    var pendingFormat by rememberSaveable { mutableStateOf<ExportFormat?>(null) }
    val launcher = rememberLauncherForActivityResult(CreateTypedDocumentContract()) { targetUri ->
        val format = pendingFormat
        pendingFormat = null
        if (targetUri != null && format != null && acceptsTarget(DocumentUri(targetUri.toString()))) {
            if (persistAccess) {
                val readWriteFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching { context.contentResolver.takePersistableUriPermission(targetUri, readWriteFlags) }
            }
            onTargetPicked(format, DocumentUri(targetUri.toString()))
        }
    }
    return { format, displayName ->
        pendingFormat = format
        launcher.launch(SafExportRequest(format = format, suggestedFileName = format.suggestedFileName(displayName)))
    }
}
