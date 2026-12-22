package com.libreproject.core.lok

import com.libreproject.core.common.AtomicFiles
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.Reader
import java.io.Writer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * How a CSV/TSV file on disk is written. Detected when the file is opened, so the engine reads it
 * without its options dialog, and applied again when it is saved, so saving keeps the file's own
 * separator, encoding and line ends.
 */
data class DelimitedTextFormat(
    val separator: Char = ',',
    val encoding: Encoding = Encoding.UTF_8,
    val hasBom: Boolean = false,
    val usesCrLf: Boolean = false,
    /** Zero-based columns to import as text because a number would lose characters of the value. */
    val textColumns: List<Int> = emptyList(),
) {
    /** [lokCode] is the engine's `rtl_TextEncoding` number (`rtl/textenc.h`). */
    enum class Encoding(val lokCode: Int, val bom: ByteArray, private vararg val charsetNames: String) {
        UTF_8(76, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), "UTF-8"),
        UTF_16LE(0xFFFF, byteArrayOf(0xFF.toByte(), 0xFE.toByte()), "UTF-16LE"),
        UTF_16BE(0xFFFF, byteArrayOf(0xFE.toByte(), 0xFF.toByte()), "UTF-16BE"),
        WINDOWS_949(62, byteArrayOf(), "windows-949", "ms949", "x-windows-949"),
        WINDOWS_1252(1, byteArrayOf(), "windows-1252");

        /** `null` when this runtime does not know the encoding. */
        val charset: Charset? by lazy {
            charsetNames.firstOrNull { runCatching { Charset.isSupported(it) }.getOrDefault(false) }
                ?.let(Charset::forName)
        }
    }

    /**
     * Import options for `documentLoadWithOptions`, in the token order of `ScAsciiOptions`.
     *
     * `Batch=true` is what suppresses the import dialog (its layout is not bundled, and a dialog
     * that cannot be built cancels the load). It also makes the engine cancel its own message boxes
     * until the process ends, so it must not be sent for any other document type.
     *
     * Formulas are not evaluated, and only plain numbers and ISO dates are converted: text such as
     * `1-2` or `1E10` would otherwise come back changed when the file is saved. [textColumns] keep
     * the leading zeros of phone numbers and postal codes the same way.
     */
    internal fun loadOptions(): String {
        // Column number (from 1) and format, all joined by slashes.
        val columnFormats = textColumns.joinToString("/") { "${it + 1}/$COLUMN_FORMAT_TEXT" }
        return "${separator.code},$QUOTE_CODE,${encoding.lokCode},1,$columnFormats," +
            "0,false,false,true,false,false,0,false,$hasBom,false,Batch=true"
    }

    /**
     * Rewrites [file], which the engine saved without options (always UTF-8 with commas), in this
     * format. Export options cannot be used for that: `doc_saveAs` re-joins them with spaces, after
     * which the engine no longer recognizes the encoding.
     *
     * Text this encoding cannot hold is never replaced by `?`: the file then becomes UTF-8 with a BOM.
     */
    internal fun applyTo(file: File) {
        if (copy(textColumns = emptyList()) == DelimitedTextFormat()) return
        try {
            rewrite(file)
        } catch (_: CharacterCodingException) {
            copy(encoding = Encoding.UTF_8, hasBom = true).rewrite(file)
        }
    }

    private fun rewrite(file: File) {
        val charset = encoding.charset ?: throw CharacterCodingException()
        val encoder = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        AtomicFiles.writeAtomically(file) { out ->
            if (hasBom) out.write(encoding.bom)
            val writer = OutputStreamWriter(out, encoder).buffered()
            file.bufferedReader(Charsets.UTF_8).use { reader -> convertRecords(reader, writer) }
            // Not closed: writeAtomically still syncs the stream.
            writer.flush()
        }
    }

    private fun convertRecords(reader: Reader, writer: Writer) {
        val field = StringBuilder()
        var quoted = false
        fun flushField() {
            // The engine quoted only what is special with a comma as the separator.
            val needsQuotes = separator in field && !field.startsWith(QUOTE)
            if (needsQuotes) writer.append(QUOTE)
            writer.append(field)
            if (needsQuotes) writer.append(QUOTE)
            field.setLength(0)
        }
        reader.forEachChar { char ->
            if (char == QUOTE) quoted = !quoted
            when {
                quoted -> field.append(char)
                char == ',' -> {
                    flushField()
                    writer.append(separator)
                }
                char == '\n' -> {
                    flushField()
                    writer.append(if (usesCrLf) "\r\n" else "\n")
                }
                char != '\r' -> field.append(char)
            }
        }
        flushField()
    }

    companion object {
        private const val QUOTE = '"'
        private const val QUOTE_CODE = QUOTE.code
        private const val SAMPLE_BYTES = 64 * 1024

        /** `SC_COL_TEXT` */
        private const val COLUMN_FORMAT_TEXT = 2
        private val TAB_EXTENSIONS = setOf("tsv", "tab")

        /** By importance: the first one wins when several fit equally well. */
        private val SEPARATOR_CANDIDATES = charArrayOf(',', ';', '\t', '|')

        /** `null` when [file] is not a CSV/TSV file (by extension, as the engine decides it too). */
        fun detect(file: File): DelimitedTextFormat? {
            val extension = file.extension.lowercase()
            val tabSeparated = extension in TAB_EXTENSIONS
            if (extension != "csv" && !tabSeparated) return null

            val sample = file.inputStream().use { input ->
                val buffer = ByteArray(SAMPLE_BYTES)
                var filled = 0
                while (filled < buffer.size) {
                    val read = input.read(buffer, filled, buffer.size - filled)
                    if (read < 0) break
                    filled += read
                }
                buffer.copyOf(filled)
            }
            val bomEncoding = Encoding.entries.firstOrNull { it.bom.isNotEmpty() && sample.startsWith(it.bom) }
            val encoding = bomEncoding ?: when {
                file.decodesAs(Encoding.UTF_8) -> Encoding.UTF_8
                file.decodesAs(Encoding.WINDOWS_949) -> Encoding.WINDOWS_949
                else -> Encoding.WINDOWS_1252
            }
            // Separators, quotes and line ends are single ASCII bytes in every 8-bit encoding above.
            val sampleCharset = when (encoding) {
                Encoding.UTF_16LE -> Charsets.UTF_16LE
                Encoding.UTF_16BE -> Charsets.UTF_16BE
                else -> Charsets.ISO_8859_1
            }
            val text = String(sample, sampleCharset)
            val separator = if (tabSeparated) '\t' else detectSeparator(text)
            val textColumns = file.inputStream().buffered().use { input ->
                repeat(bomEncoding?.bom?.size ?: 0) { input.read() }
                NumberLikeTextColumns.find(input.reader(sampleCharset), separator)
            }
            return DelimitedTextFormat(
                separator = separator,
                encoding = encoding,
                hasBom = bomEncoding != null,
                usesCrLf = "\r\n" in text,
                textColumns = textColumns,
            )
        }

        /** The candidate that occurs the same number of times in the most records. */
        private fun detectSeparator(text: String): Char {
            val countsPerRecord = ArrayList<IntArray>()
            var counts = IntArray(SEPARATOR_CANDIDATES.size)
            var quoted = false
            for (char in text) {
                if (char == QUOTE) quoted = !quoted
                if (quoted) continue
                if (char == '\n') {
                    countsPerRecord += counts
                    counts = IntArray(SEPARATOR_CANDIDATES.size)
                } else {
                    val index = SEPARATOR_CANDIDATES.indexOf(char)
                    if (index >= 0) counts[index]++
                }
            }
            // The last record may be cut off by the sample limit; it only counts when it is the only one.
            if (countsPerRecord.isEmpty()) countsPerRecord += counts
            val best = SEPARATOR_CANDIDATES.indices.maxByOrNull { index ->
                countsPerRecord.map { it[index] }.filter { it > 0 }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0
            } ?: 0
            return SEPARATOR_CANDIDATES[best]
        }

        private fun File.decodesAs(encoding: Encoding): Boolean {
            val decoder = encoding.charset?.newDecoder()
                ?.onMalformedInput(CodingErrorAction.REPORT)
                ?.onUnmappableCharacter(CodingErrorAction.REPORT)
                ?: return false
            return try {
                InputStreamReader(inputStream(), decoder).use { reader ->
                    val buffer = CharArray(SAMPLE_BYTES)
                    while (reader.read(buffer) >= 0) Unit
                }
                true
            } catch (_: CharacterCodingException) {
                false
            }
        }

        private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
            size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
    }
}
