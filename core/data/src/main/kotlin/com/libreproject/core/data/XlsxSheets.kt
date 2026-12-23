package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.XmlText.byLocalName
import com.libreproject.core.common.ZipReadLimits
import java.io.File

/** Finds the part of each sheet in an Excel workbook. */
internal object XlsxSheets {
    val EXTENSIONS = setOf("xlsx", "xlsm", "xltx", "xltm")

    private const val WORKBOOK = "xl/workbook.xml"
    private const val WORKBOOK_RELATIONS = "xl/_rels/workbook.xml.rels"

    /** Sheet name to the XML of its part (`null` where the file lacks it); `null` without any sheet. */
    fun read(file: File): Map<String, ByteArray?>? {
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
        val sheets = LinkedHashMap<String, ByteArray?>()
        XmlText.forEachElement(entries[WORKBOOK] ?: return null) { element, attributes ->
            val name = if (element == "sheet") attributes.byLocalName("name") else null
            if (name != null) sheets[name] = entries[targets[attributes.byLocalName("id")]]
        }
        return sheets.takeIf { it.isNotEmpty() }
    }
}
