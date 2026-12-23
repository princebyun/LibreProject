package com.libreproject.core.data

import com.libreproject.core.common.BoundedInputStream
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipReadLimits
import org.xml.sax.Attributes
import java.util.zip.ZipFile

/** Streams the XML part [path] of a document package through [handler]; `false` when there is none. */
internal fun ZipFile.parsePart(path: String, handler: XmlText.EventHandler): Boolean {
    val entry = getEntry(path) ?: return false
    BoundedInputStream(getInputStream(entry), ZipReadLimits.PACKAGE_LIMITS.maxEntryBytes, path)
        .use { XmlText.parseEvents(it, handler) }
    return true
}

/** [parsePart] for the start tags alone; [onElement] returns `false` once the rest does not matter. */
internal inline fun ZipFile.forEachElementOf(
    path: String,
    crossinline onElement: (localName: String, attributes: Attributes) -> Boolean,
): Boolean = parsePart(
    path,
    object : XmlText.EventHandler() {
        override fun startElement(uri: String, localName: String, qName: String?, attributes: Attributes) {
            if (!onElement(localName, attributes)) stop()
        }
    },
)
