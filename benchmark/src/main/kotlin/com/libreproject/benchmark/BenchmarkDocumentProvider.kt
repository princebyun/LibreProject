package com.libreproject.benchmark

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Serves the text document the benchmarks open: the same content on every device and in every run. */
class BenchmarkDocumentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = ODT_MIME_TYPE

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val document = document()
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(
                columns.map { column ->
                    when (column) {
                        OpenableColumns.DISPLAY_NAME -> DOCUMENT_NAME
                        OpenableColumns.SIZE -> document.length()
                        else -> null
                    }
                },
            )
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("The benchmark document is read-only")
        return ParcelFileDescriptor.open(document(), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    @Synchronized
    private fun document(): File {
        val target = File(checkNotNull(context).cacheDir, DOCUMENT_NAME)
        if (!written) {
            writeDocument(target)
            written = true
        }
        return target
    }

    private fun writeDocument(target: File) {
        ZipOutputStream(target.outputStream()).use { zip ->
            // ODF wants the type first and uncompressed.
            val type = ODT_MIME_TYPE.toByteArray()
            zip.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = type.size.toLong()
                    crc = CRC32().apply { update(type) }.value
                },
            )
            zip.write(type)
            zip.putNextEntry(ZipEntry("content.xml"))
            zip.write(contentXml().toByteArray())
            zip.putNextEntry(ZipEntry("META-INF/manifest.xml"))
            zip.write(MANIFEST_XML.toByteArray())
        }
    }

    private fun contentXml(): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?><office:document-content""")
        append(""" xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"""")
        append(""" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">""")
        append("<office:body><office:text>")
        repeat(PARAGRAPHS) { index ->
            if (index % PARAGRAPHS_PER_HEADING == 0) {
                append("""<text:h text:outline-level="1">제목 ${index / PARAGRAPHS_PER_HEADING + 1}</text:h>""")
            }
            append("<text:p>$index. $PARAGRAPH</text:p>")
        }
        append("</office:text></office:body></office:document-content>")
    }

    companion object {
        const val DOCUMENT_NAME = "benchmark.odt"
        const val ODT_MIME_TYPE = "application/vnd.oasis.opendocument.text"
        val DOCUMENT_URI: Uri = Uri.parse("content://com.libreproject.benchmark.documents/$DOCUMENT_NAME")

        private var written = false

        private const val PARAGRAPHS = 600
        private const val PARAGRAPHS_PER_HEADING = 20
        private const val PARAGRAPH = "문서를 열고 화면을 넘기는 데 걸리는 시간을 재기 위한 문단입니다. " +
            "The quick brown fox jumps over the lazy dog. 한글과 영문, 숫자 1234567890이 함께 들어 있어 " +
            "글꼴을 바꾸어 가며 여러 줄에 걸쳐 그려집니다."
        private const val MANIFEST_XML = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">""" +
            """<manifest:file-entry manifest:full-path="/" manifest:media-type="$ODT_MIME_TYPE"/>""" +
            """<manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>""" +
            """</manifest:manifest>"""
    }
}
