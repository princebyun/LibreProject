package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.XmlText.byLocalName
import com.libreproject.core.common.ZipReadLimits
import java.io.File

/**
 * Tells which sheets of a spreadsheet file are protected with a password. The engine only reports
 * that a sheet is protected, and asks for the password in a dialog it has no layout for.
 */
internal object SheetPasswordReader {

    /** Sheet name to whether it has a password; `null` when the file cannot tell. */
    fun read(file: File): Map<String, Boolean>? = runCatching {
        when (file.extension.lowercase()) {
            "ods", "ots" -> readOds(file)
            in XlsxSheets.EXTENSIONS -> readXlsx(file)
            else -> null
        }
    }.getOrNull()

    private fun readOds(file: File): Map<String, Boolean>? {
        val entries = BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { it == "content.xml" }
        val content = entries["content.xml"] ?: return null
        val sheets = LinkedHashMap<String, Boolean>()
        XmlText.forEachElement(content) { element, attributes ->
            val name = if (element == "table") attributes.byLocalName("name") else null
            if (name != null) sheets[name] = !attributes.byLocalName("protection-key").isNullOrEmpty()
        }
        return sheets.takeIf { it.isNotEmpty() }
    }

    private fun readXlsx(file: File): Map<String, Boolean>? =
        XlsxSheets.read(file)?.mapValues { (_, sheetXml) -> hasXlsxPassword(sheetXml ?: return null) }

    private fun hasXlsxPassword(sheetXml: ByteArray): Boolean {
        var found = false
        XmlText.forEachElement(sheetXml) { element, attributes ->
            if (element == "sheetProtection") {
                found = PASSWORD_ATTRIBUTES.any { !attributes.byLocalName(it).isNullOrEmpty() }
            }
        }
        return found
    }

    /** The old 16-bit hash and the one Excel writes since 2013. */
    private val PASSWORD_ATTRIBUTES = listOf("password", "hashValue")
}
