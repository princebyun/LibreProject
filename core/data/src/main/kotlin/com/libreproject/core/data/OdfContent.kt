package com.libreproject.core.data

import com.libreproject.core.common.XmlText.byLocalName
import org.xml.sax.Attributes

/** Where an OpenDocument package keeps its content, and the namespaces in it. */
internal object OdfContent {
    const val PATH = "content.xml"
    const val TEXT_NS = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    const val DRAW_NS = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
    const val OFFICE_NS = "urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    const val TABLE_NS = "urn:oasis:names:tc:opendocument:xmlns:table:1.0"
    const val SVG_NS = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
}

/** Of a `text:section`: whether the document does not show it now. */
internal fun Attributes.isHiddenSection(): Boolean =
    byLocalName("display") == "none" || byLocalName("is-hidden") == "true"
