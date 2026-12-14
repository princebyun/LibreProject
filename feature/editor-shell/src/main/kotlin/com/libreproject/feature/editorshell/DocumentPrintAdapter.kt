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
        try {
            FileInputStream(pdfFile).use { input ->
                FileOutputStream(destination.fileDescriptor).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        if (cancellationSignal?.isCanceled == true) {
                            callback.onWriteCancelled()
                            return
                        }
                        val bytesRead = input.read(buffer)
                        if (bytesRead <= 0) break
                        output.write(buffer, 0, bytesRead)
                    }
                    output.flush()
                }
            }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (t: Throwable) {
            callback.onWriteFailed(t.message ?: "Failed to spool PDF for printing")
        }
    }

    override fun onFinish() {
        super.onFinish()
        // Delete the plaintext print spool PDF as soon as the Android print framework finishes or cancels.
        runCatching { pdfFile.delete() }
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
