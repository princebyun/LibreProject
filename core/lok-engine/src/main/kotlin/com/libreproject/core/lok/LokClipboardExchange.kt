package com.libreproject.core.lok

import com.libreproject.core.common.engineFileUrl
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Copying to and pasting from the clipboard Android shares between apps. */
internal class LokClipboardExchange(
    private val dispatcher: LokCommandDispatcher,
    private val nativeBackend: LokNativeBackend,
    private val systemClipboard: SystemClipboard,
    private val emitEvent: (LokCallbackEvent) -> Unit,
) {
    /** The command that pastes what [takeFromSystemClipboard] prepared. */
    class PasteCall(val command: UnoCommand, val args: Map<String, UnoArgValue> = emptyMap())

    /**
     * Hands the selection to other apps, ahead of the engine's own copy: that one runs later on the
     * engine's main loop and does not say when it is done.
     */
    suspend fun copyToSystemClipboard(sessionId: SessionId, viewId: ViewId, record: LokSessionRecord) {
        val copy = dispatcher.execute(LokCommandPriority.P0_REALTIME) {
            val text = nativeBackend.getTextSelection(record.docHandle, ClipboardFormats.PLAIN_TEXT)
            // Skip expensive HTML serialization on huge selections (>200k chars, #53).
            val html = if ((text?.length ?: 0) > minOf(ClipboardFormats.MAX_CHARS, MAX_CLIPBOARD_HTML_CHARS)) {
                null
            } else {
                nativeBackend.getTextSelection(record.docHandle, ClipboardFormats.HTML)
            }
            ClipboardFormats.copyOf(text, html)
        } ?: return
        val token = UUID.randomUUID().toString()
        // Copying inside the document works even when Android refuses the content.
        val written = suspendRunCatching { systemClipboard.write(copy, token) }.isSuccess
        record.clipboardToken = token.takeIf { written }
        if (!written || copy == ClipboardCopy.TooLarge) {
            emitEvent(LokCallbackEvent.ClipboardLimited(sessionId, viewId, LokCallbackEvent.ClipboardLimited.Limit.COPY_TOO_LARGE))
        }
    }

    /**
     * Prepares pasting what is on the system's clipboard and returns the command that does it, or
     * `null` when there is nothing to paste. The engine keeps its own, richer copy as long as nothing
     * was copied elsewhere since.
     */
    suspend fun takeFromSystemClipboard(
        sessionId: SessionId,
        viewId: ViewId,
        record: LokSessionRecord,
        command: UnoCommand,
    ): PasteCall? {
        val unformatted = command == UnoCommand.PASTE_UNFORMATTED
        val content = suspendRunCatching { systemClipboard.read() }.getOrNull() ?: return PasteCall(command)
        val text = content.text.orEmpty()
        val fillsCells = record.family == DocumentFamily.CALC && ClipboardFormats.spansCells(text)
        val isOwnCopy = content.token != null && content.token == record.clipboardToken
        if (isOwnCopy && !(unformatted && fillsCells)) return PasteCall(command)

        val html = when {
            unformatted -> ClipboardFormats.toHtmlTable(text).takeIf { fillsCells }
            !content.html.isNullOrBlank() -> content.html
            else -> ClipboardFormats.toHtmlTable(text).takeIf { fillsCells }
        }
        if (text.isNotEmpty() || html != null) {
            val formats = buildMap {
                if (html != null) put(ClipboardFormats.HTML, ClipboardFormats.toAsciiHtml(html))
                if (text.isNotEmpty()) put(ClipboardFormats.PLAIN_TEXT, text)
            }
            record.clipboardToken = null
            dispatcher.execute(LokCommandPriority.P0_REALTIME) {
                nativeBackend.setClipboard(record.docHandle, formats.keys.toTypedArray(), formats.values.toTypedArray())
            }
            return PasteCall(if (html != null) UnoCommand.PASTE else command)
        }
        val image = content.image?.let { suspendRunCatching { stagePastedImage(record, it) }.getOrNull() }
        if (image == null) {
            emitEvent(LokCallbackEvent.ClipboardLimited(sessionId, viewId, LokCallbackEvent.ClipboardLimited.Limit.NOTHING_TO_PASTE))
            return null
        }
        return PasteCall(UnoCommand.INSERT_GRAPHIC, mapOf("FileName" to UnoArgValue.Str(engineFileUrl(image.path))))
    }

    /** The engine reads an image from a file, some time after the command; the file goes with the session. */
    private suspend fun stagePastedImage(record: LokSessionRecord, image: ClipboardContent.Image): File? =
        withContext(Dispatchers.IO) {
            val name = "${LokEngineGateway.PASTED_IMAGE_PREFIX}${System.nanoTime()}.${image.extension}"
            val target = File(File(record.workingFilePath).absoluteFile.parentFile, name)
            val source = image.open() ?: return@withContext null
            source.use { input -> target.outputStream().use(input::copyTo) }
            target.takeIf { it.length() > 0L }
        }

    private companion object {
        const val MAX_CLIPBOARD_HTML_CHARS = 200_000
    }
}
