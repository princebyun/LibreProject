package com.libreproject.core.lok

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect

/** What [LokPartsReader.refreshNativeParts] found: [VIEW] also turned every part into another kind of page. */
internal enum class PartsChange { NONE, PARTS, VIEW }

/** Reads a document's parts, sizes and kind from the engine. Engine thread only. */
internal class LokPartsReader(private val nativeBackend: LokNativeBackend) {

    /**
     * Re-reads the part list, current part and sizes from the engine (engine thread only). With
     * [onlyIfCountChanged] it stops when the cheap part count and the slide view still match.
     */
    fun refreshNativeParts(record: LokSessionRecord, onlyIfCountChanged: Boolean = false): PartsChange {
        val docHandle = record.docHandle
        if (onlyIfCountChanged) {
            val count = nativeBackend.getPartsCount(docHandle)
            val sameView = !record.family.hasSlides ||
                LokPartInfo.parse(nativeBackend.getPartInfo(docHandle, 0)).viewMode == record.slideViewMode
            if (count <= 0 || (count == record.parts.size && sameView)) return PartsChange.NONE
        }
        val native = queryNativeParts(docHandle, record.family, previous = record.parts) ?: return PartsChange.NONE
        val refreshed = native.parts
        val newCurrent = nativeBackend.getCurrentPart(docHandle)
            .takeIf { it >= 0 }
            ?.coerceIn(0, (refreshed.size - 1).coerceAtLeast(0))
            ?: record.currentPartIndex.coerceIn(0, (refreshed.size - 1).coerceAtLeast(0))
        readDocumentSize(docHandle)?.let { record.sizeTwips = it }
        val geometryChanged = rereadSheetGeometry(record)
        synchronized(record.partsLock) {
            val change = when {
                native.viewMode != record.slideViewMode -> PartsChange.VIEW
                refreshed != record.parts || newCurrent != record.currentPartIndex || geometryChanged -> PartsChange.PARTS
                else -> PartsChange.NONE
            }
            record.parts = refreshed
            record.currentPartIndex = newCurrent
            record.slideViewMode = native.viewMode
            return change
        }
    }

    /** Re-reads the current sheet's column widths and row heights; `true` when they changed. Engine thread only. */
    fun rereadSheetGeometry(record: LokSessionRecord): Boolean {
        if (record.family != DocumentFamily.CALC) return false
        val geometry = SheetGeometryParser.parse(
            nativeBackend.getCommandValues(record.docHandle, SheetGeometryParser.COMMAND),
        )
        if (geometry == null || geometry == record.sheetGeometry) return false
        record.sheetGeometry = geometry
        return true
    }

    /** The laid-out size the engine reports, or `null` when it has none yet. Engine thread only. */
    fun readDocumentSize(docHandle: Long): TwipRect? = nativeBackend.getDocumentSizeTwips(docHandle)
        ?.takeIf { it.size >= 2 && it[0] > 0L && it[1] > 0L }
        ?.let { TwipRect(Twip.ZERO, Twip.ZERO, Twip(it[0]), Twip(it[1])) }

    /** Updates [record]'s size; `true` when it changed. Engine thread only. */
    fun rereadDocumentSize(record: LokSessionRecord): Boolean {
        val size = readDocumentSize(record.docHandle)?.takeIf { it != record.sizeTwips } ?: return false
        record.sizeTwips = size
        return true
    }

    fun resolveNativeFamily(nativeType: Int, fallback: DocumentFamily): DocumentFamily = when (nativeType) {
        LokDocumentType.TEXT -> DocumentFamily.WRITER
        LokDocumentType.SPREADSHEET -> DocumentFamily.CALC
        LokDocumentType.PRESENTATION -> DocumentFamily.IMPRESS
        LokDocumentType.DRAWING -> DocumentFamily.DRAW
        else -> fallback
    }

    class NativeParts(val parts: List<DocumentPart>, val viewMode: SlideViewMode)

    /** [previous] tells which slides are hidden while the engine shows (and describes) their notes pages. */
    fun queryNativeParts(
        docHandle: Long,
        family: DocumentFamily,
        previous: List<DocumentPart> = emptyList(),
    ): NativeParts? {
        val count = nativeBackend.getPartsCount(docHandle)
        if (count <= 0) return null
        // Writer's parts are its pages: many, and with nothing to tell.
        val hasInfo = family == DocumentFamily.CALC || family.hasSlides
        var viewMode = SlideViewMode.NORMAL
        val parts = List(count) { index ->
            val name = nativeBackend.getPartName(docHandle, index)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: defaultPartName(family, index)
            val hash = nativeBackend.getPartHash(docHandle, index)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "lok-$index"
            val info = if (hasInfo) LokPartInfo.parse(nativeBackend.getPartInfo(docHandle, index)) else LokPartInfo()
            viewMode = info.viewMode
            val part = DocumentPart(index = index, name = name, hash = hash)
            when (info.viewMode) {
                SlideViewMode.NORMAL -> part.copy(
                    isVisible = info.isVisible,
                    isProtected = info.isProtected,
                    pageId = info.pageId.takeIf { family.hasSlides },
                )
                SlideViewMode.NOTES -> previous.firstOrNull { it.hash == hash }
                    ?.let { slide -> part.copy(isVisible = slide.isVisible, pageId = slide.pageId) }
                    ?: part
                SlideViewMode.MASTER -> part
            }
        }
        return NativeParts(parts, viewMode)
    }

    fun defaultPartName(family: DocumentFamily, index: Int): String = when (family) {
        DocumentFamily.CALC -> "Sheet${index + 1}"
        DocumentFamily.IMPRESS -> "Slide ${index + 1}"
        else -> "Page ${index + 1}"
    }

    fun defaultSizeForFamily(family: DocumentFamily): TwipRect = when (family) {
        DocumentFamily.CALC -> TwipRect(Twip.ZERO, Twip.ZERO, Twip(22_000L), Twip(18_000L))
        DocumentFamily.IMPRESS -> TwipRect(Twip.ZERO, Twip.ZERO, Twip(15_874L), Twip(8_929L))
        else -> TwipRect.A4_PAGE
    }
}
