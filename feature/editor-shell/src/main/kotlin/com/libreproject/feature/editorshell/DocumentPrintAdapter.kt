package com.libreproject.feature.editorshell

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors

/**
 * Android [PrintDocumentAdapter] streaming a prepared PDF working export directly into
 * the system print spooler (`PrintManager`).
 */
class LibrePdfPrintDocumentAdapter(
    private val documentName: String,
    private val pdfFile: File,
) : PrintDocumentAdapter() {

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onLayoutCancelled()
            return
        }
        if (!pdfFile.exists()) {
            callback.onLayoutFailed("Printable PDF file does not exist")
            return
        }
        val info = PrintDocumentInfo.Builder(documentName)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
            .build()
        callback.onLayoutFinished(info, true)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onWriteCancelled()
            return
        }
        // onWrite runs on the main thread: copying a long document's PDF there freezes the print
        // dialog (ANR). The framework accepts the result callbacks from any thread.
        writeExecutor.execute {
            try {
                val completed = FileInputStream(pdfFile).use { input ->
                    FileOutputStream(destination.fileDescriptor).use { output ->
                        copyForPrint(input, output) { cancellationSignal?.isCanceled == true }
                    }
                }
                if (completed) {
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } else {
                    callback.onWriteCancelled()
                }
            } catch (t: Throwable) {
                callback.onWriteFailed(t.message ?: "Failed to spool PDF for printing")
            }
        }
    }

    override fun onFinish() {
        super.onFinish()
        // After any write still copying: the plaintext print spool PDF goes as soon as printing ends.
        writeExecutor.execute { runCatching { pdfFile.delete() } }
        writeExecutor.shutdown()
    }

    private val writeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LibrePrintSpool").apply { isDaemon = true }
    }

    internal companion object {
        /** Copies [input] to [output] until done (`true`) or [isCancelled] (`false`). */
        fun copyForPrint(input: InputStream, output: OutputStream, isCancelled: () -> Boolean): Boolean {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (isCancelled()) return false
                val bytesRead = input.read(buffer)
                if (bytesRead < 0) break
                output.write(buffer, 0, bytesRead)
            }
            output.flush()
            return true
        }
    }
}

fun launchSystemPrintJob(context: Context, jobName: String, pdfTempPath: String): Boolean {
    val printManager = context.getSystemService(PrintManager::class.java) ?: return false
    val pdfFile = File(pdfTempPath)
    if (!pdfFile.exists()) return false
    val adapter = LibrePdfPrintDocumentAdapter(
        documentName = jobName.ifBlank { "LibreProject_Document" },
        pdfFile = pdfFile,
    )
    printManager.print(jobName.ifBlank { "LibreProject Print" }, adapter, PrintAttributes.Builder().build())
    return true
}
