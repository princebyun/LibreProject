package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipReadLimits
import com.libreproject.core.model.DrawLayer
import org.w3c.dom.Element
import java.io.File

/**
 * Reads actual Draw layers (names, order, visibility, lock) from an `.odg`/`.otg` working copy's
 * `styles.xml` / `content.xml` (`<draw:layer-set><draw:layer .../>`) so the Layers sheet reflects
 * real document layers rather than a hardcoded 3-layer list (#34).
 */
internal object DrawLayerReader {
    private const val FIRST_USER_TAB_ID = 6

    fun read(workingFile: File): List<DrawLayer>? {
        if (!workingFile.isFile || workingFile.length() == 0L) return null
        val ext = workingFile.extension.lowercase()
        if (ext != "odg" && ext != "otg") return null
        return runCatching {
            val entries = BoundedZipReader.readFilteredEntries(workingFile, ZipReadLimits.METADATA_LIMITS) { name ->
                name == "styles.xml" || name == "content.xml"
            }
            val xmlBytes = entries["styles.xml"] ?: entries["content.xml"] ?: return@runCatching null
            val doc = XmlText.parseDocument(xmlBytes)
            val layerNodes = doc.getElementsByTagNameNS("*", "layer")
            if (layerNodes.length == 0) return@runCatching null

            val parsed = mutableListOf<DrawLayer>()
            // Behind the ids of the five standard layers, in the order of the document.
            var nextUserTabId = FIRST_USER_TAB_ID
            for (i in 0 until layerNodes.length) {
                val el = layerNodes.item(i) as? Element ?: continue
                val rawName = el.getAttributeNS("*", "name")
                    .ifBlank { el.getAttribute("draw:name") }
                    .trim()
                if (rawName.isEmpty()) continue
                val displayAttr = el.getAttributeNS("*", "display")
                    .ifBlank { el.getAttribute("draw:display") }
                    .lowercase()
                val protectedAttr = el.getAttributeNS("*", "protected")
                    .ifBlank { el.getAttribute("draw:protected") }
                    .lowercase()
                val isVisible = displayAttr != "none" && displayAttr != "printer"
                val isLocked = protectedAttr == "true"
                val lower = rawName.lowercase()
                // Shown on master pages only: a slide has no tab for them.
                if (lower == "background" || lower == "backgroundobjects") continue
                val internalName = when (lower) {
                    "layout", "controls", "measurelines" -> lower
                    else -> rawName
                }
                val tabId = when (lower) {
                    "layout" -> 1
                    "controls" -> 4
                    "measurelines" -> 5
                    else -> nextUserTabId++
                }
                parsed += DrawLayer(
                    index = parsed.size,
                    name = rawName,
                    isVisible = isVisible,
                    isLocked = isLocked,
                    internalName = internalName,
                    tabId = tabId,
                )
            }
            parsed.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
