package com.libreproject.core.data

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.PersistableBundle
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.lok.ClipboardContent
import com.libreproject.core.lok.ClipboardCopy
import com.libreproject.core.lok.SystemClipboard
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject

class AndroidSystemClipboard @Inject constructor(
    @ApplicationContext private val context: Context,
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : SystemClipboard {

    private val manager: ClipboardManager
        get() = context.getSystemService(ClipboardManager::class.java)

    override suspend fun write(copy: ClipboardCopy, token: String) = withContext(ioDispatcher) {
        val clip = when (copy) {
            is ClipboardCopy.Text ->
                copy.html?.let { ClipData.newHtmlText(CLIP_LABEL, copy.text, it) } ?: ClipData.newPlainText(CLIP_LABEL, copy.text)
            // Replaces what was copied before: pasting that instead would be a surprise.
            ClipboardCopy.TooLarge -> ClipData.newPlainText(CLIP_LABEL, "")
            is ClipboardCopy.PngImage -> {
                val file = ShareOutbox.newFile(originConnector, "image.png")
                file.writeBytes(copy.bytes)
                ClipData.newUri(context.contentResolver, CLIP_LABEL, context.sharedDocumentUri(file))
            }
        }
        clip.description.extras = PersistableBundle().apply { putString(TOKEN_KEY, token) }
        manager.setPrimaryClip(clip)
    }

    override suspend fun read(): ClipboardContent? = withContext(ioDispatcher) {
        val clip = manager.primaryClip?.takeIf { it.itemCount > 0 } ?: return@withContext null
        val item = clip.getItemAt(0)
        ClipboardContent(
            token = clip.description.extras?.getString(TOKEN_KEY),
            // Several items are several texts, such as cells or list entries another app copied.
            text = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text }
                .takeIf { it.isNotEmpty() }?.joinToString("\n"),
            html = item.htmlText.takeIf { clip.itemCount == 1 },
            image = item.uri?.let { imageAt(it, clip.description) },
        )
    }

    private fun imageAt(uri: Uri, description: ClipDescription): ClipboardContent.Image? {
        val types = listOfNotNull(context.contentResolver.getType(uri)) +
            (0 until description.mimeTypeCount).map(description::getMimeType)
        val extension = types.firstNotNullOfOrNull(ClipboardContent.IMAGE_EXTENSIONS::get) ?: return null
        return ClipboardContent.Image(extension) { context.contentResolver.openInputStream(uri) }
    }

    private companion object {
        const val CLIP_LABEL = "LibreProject"
        const val TOKEN_KEY = "com.libreproject.clip_token"
    }
}
