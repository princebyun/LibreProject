package com.libreproject.core.data

import com.libreproject.core.common.XmlText.byLocalName
import java.io.File
import java.util.zip.ZipFile

/**
 * Tells which sheets of a spreadsheet file are protected with a password. The engine only reports
 * that a sheet is protected, and asks for the password in a dialog it has no layout for.
 */
internal object SheetPasswordReader {

    /** Sheet name to whether it has a password; `null` when the file cannot tell. */
    fun read(file: File): Map<String, Boolean>? = runCatching {
        when (file.extension.lowercase()) {
            "ods", "ots" -> ZipFile(file).use(::readOds)
            in XlsxSheets.EXTENSIONS -> ZipFile(file).use(::readXlsx)
            else -> null
        }
    }.getOrNull()

    private fun readOds(zip: ZipFile): Map<String, Boolean>? {
        val sheets = LinkedHashMap<String, Boolean>()
        zip.forEachElementOf("content.xml") { element, attributes ->
            val name = if (element == "table") attributes.byLocalName("name") else null
            if (name != null) sheets[name] = !attributes.byLocalName("protection-key").isNullOrEmpty()
            true
        }
        return sheets.takeIf { it.isNotEmpty() }
    }

    private fun readXlsx(zip: ZipFile): Map<String, Boolean>? =
        XlsxSheets.read(zip)?.sheets?.mapValues { (_, path) -> hasXlsxPassword(zip, path ?: return null) ?: return null }

    /** `null` when the file lacks the sheet. */
    private fun hasXlsxPassword(zip: ZipFile, path: String): Boolean? {
        var found = false
        val hasSheet = zip.forEachElementOf(path) { element, attributes ->
            if (element == "sheetProtection") {
                found = PASSWORD_ATTRIBUTES.any { !attributes.byLocalName(it).isNullOrEmpty() }
            }
            element != "sheetProtection"
        }
        return found.takeIf { hasSheet }
    }

    /** The old 16-bit hash and the one Excel writes since 2013. */
    private val PASSWORD_ATTRIBUTES = listOf("password", "hashValue")
}
