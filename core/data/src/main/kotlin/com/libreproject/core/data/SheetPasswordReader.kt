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
            "xlsx", "xlsm", "xltx", "xltm" -> readXlsx(file)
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

    private fun readXlsx(file: File): Map<String, Boolean>? {
        val entries = BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { name ->
            name == WORKBOOK || name == WORKBOOK_RELATIONS ||
                (name.startsWith("xl/") && name.endsWith(".xml") && ("sheets/" in name))
        }
        val targets = HashMap<String, String>()
        XmlText.forEachElement(entries[WORKBOOK_RELATIONS] ?: return null) { element, attributes ->
            val id = attributes.byLocalName("Id")
            val target = attributes.byLocalName("Target")
            if (element == "Relationship" && id != null && target != null) {
                targets[id] = if (target.startsWith("/")) target.removePrefix("/") else "xl/$target"
            }
        }
        val partOfSheet = LinkedHashMap<String, String?>()
        XmlText.forEachElement(entries[WORKBOOK] ?: return null) { element, attributes ->
            val name = if (element == "sheet") attributes.byLocalName("name") else null
            if (name != null) partOfSheet[name] = targets[attributes.byLocalName("id")]
        }
        if (partOfSheet.isEmpty()) return null
        return partOfSheet.mapValues { (_, part) -> hasXlsxPassword(entries[part] ?: return null) }
    }

    private fun hasXlsxPassword(sheetXml: ByteArray): Boolean {
        var found = false
        XmlText.forEachElement(sheetXml) { element, attributes ->
            if (element == "sheetProtection") {
                found = PASSWORD_ATTRIBUTES.any { !attributes.byLocalName(it).isNullOrEmpty() }
            }
        }
        return found
    }

    private const val WORKBOOK = "xl/workbook.xml"
    private const val WORKBOOK_RELATIONS = "xl/_rels/workbook.xml.rels"

    /** The old 16-bit hash and the one Excel writes since 2013. */
    private val PASSWORD_ATTRIBUTES = listOf("password", "hashValue")
}
