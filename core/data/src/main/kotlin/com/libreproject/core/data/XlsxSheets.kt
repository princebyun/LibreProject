package com.libreproject.core.data

import com.libreproject.core.common.XmlText.byLocalName
import java.util.zip.ZipFile

/** Finds the parts of an Excel workbook. */
internal object XlsxSheets {
    val EXTENSIONS = setOf("xlsx", "xlsm", "xltx", "xltm")

    private const val WORKBOOK = "xl/workbook.xml"
    private const val WORKBOOK_RELATIONS = "xl/_rels/workbook.xml.rels"

    class Workbook(
        /** Sheet name to the path of its part, `null` where the file does not say. */
        val sheets: Map<String, String?>,
        val themePath: String?,
    )

    /** `null` for a file without any sheet. */
    fun read(zip: ZipFile): Workbook? {
        val targets = HashMap<String, String>()
        var themePath: String? = null
        val hasRelations = zip.forEachElementOf(WORKBOOK_RELATIONS) { element, attributes ->
            val id = attributes.byLocalName("Id")
            val target = attributes.byLocalName("Target")
            if (element == "Relationship" && id != null && target != null) {
                val path = if (target.startsWith("/")) target.removePrefix("/") else "xl/$target"
                targets[id] = path
                if (attributes.byLocalName("Type").orEmpty().endsWith("/theme")) themePath = path
            }
            true
        }
        val sheets = LinkedHashMap<String, String?>()
        val hasWorkbook = zip.forEachElementOf(WORKBOOK) { element, attributes ->
            val name = if (element == "sheet") attributes.byLocalName("name") else null
            if (name != null) sheets[name] = targets[attributes.byLocalName("id")]
            true
        }
        return if (hasRelations && hasWorkbook && sheets.isNotEmpty()) Workbook(sheets, themePath) else null
    }
}
