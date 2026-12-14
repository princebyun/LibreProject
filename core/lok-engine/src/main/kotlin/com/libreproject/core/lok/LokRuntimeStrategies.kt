package com.libreproject.core.lok

import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.HardwareBuffer
import com.libreproject.core.model.DocumentFamily
import java.util.concurrent.ConcurrentHashMap

/**
 * Runtime strategy encapsulating the behavioral differences between the Full LibreOfficeKit
 * native core (`liblo-native-code.so`) and the read-only Embedded Preview Engine fallback.
 */
internal interface LokRuntimeStrategy {
    fun resolveDocumentTarget(filePath: String): String

    fun onDocumentOpened(
        docHandle: Long,
        title: String,
        familyOrdinal: Int,
        widthTwips: Long,
        heightTwips: Long,
        partNames: Array<String>,
        partLineBlocks: Array<String>,
    ) = Unit

    fun paintTileToHardwareBuffer(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        buffer: HardwareBuffer,
    ): Boolean

    fun paintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
    ): Boolean

    fun getCommandValues(docHandle: Long, command: String): String? = null
    fun trimMemory() = Unit
    fun onDocumentClosed(docHandle: Long) = Unit
}

internal class FullLokRuntimeStrategy(
    private val paintHardwareBuffer: (Long, Int, Long, Long, Long, Long, HardwareBuffer) -> Boolean,
    private val paintBitmap: (Long, Int, Long, Long, Long, Long, Bitmap) -> Boolean,
    private val queryCommandValues: (Long, String) -> String?,
) : LokRuntimeStrategy {

    override fun resolveDocumentTarget(filePath: String): String =
        LokRuntimeAssetUnpacker.toLokFileUrl(filePath)

    override fun paintTileToHardwareBuffer(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        buffer: HardwareBuffer,
    ): Boolean = paintHardwareBuffer(
        docHandle,
        partIndex,
        tilePosXTwips,
        tilePosYTwips,
        tileWidthTwips,
        tileHeightTwips,
        buffer,
    )

    override fun paintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
    ): Boolean = paintBitmap(
        docHandle,
        partIndex,
        tilePosXTwips,
        tilePosYTwips,
        tileWidthTwips,
        tileHeightTwips,
        bitmap,
    )

    override fun getCommandValues(docHandle: Long, command: String): String? =
        queryCommandValues(docHandle, command)
}

internal class EmbeddedPreviewRuntimeStrategy(
    private val blitToHardwareBuffer: (Bitmap, HardwareBuffer) -> Boolean,
) : LokRuntimeStrategy {

    private val embeddedModels = ConcurrentHashMap<Long, EmbeddedPreviewModel>()
    private val embeddedRenderer = EmbeddedPreviewRenderer()

    override fun resolveDocumentTarget(filePath: String): String = filePath

    override fun onDocumentOpened(
        docHandle: Long,
        title: String,
        familyOrdinal: Int,
        widthTwips: Long,
        heightTwips: Long,
        partNames: Array<String>,
        partLineBlocks: Array<String>,
    ) {
        embeddedModels[docHandle] = EmbeddedPreviewModel(
            family = DocumentFamily.entries.getOrElse(familyOrdinal) { DocumentFamily.WRITER },
            title = title,
            widthTwips = widthTwips,
            heightTwips = heightTwips,
            parts = partNames.mapIndexed { index, name ->
                EmbeddedPreviewModel.Part(
                    name = name,
                    lines = partLineBlocks.getOrNull(index)?.split('\n').orEmpty(),
                )
            },
        )
    }

    override fun paintTileToHardwareBuffer(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        buffer: HardwareBuffer,
    ): Boolean {
        val model = embeddedModels[docHandle] ?: return false
        val bitmap = embeddedRenderer.renderTile(
            docHandle = docHandle,
            model = model,
            partIndex = partIndex,
            tileXTwips = tilePosXTwips,
            tileYTwips = tilePosYTwips,
            tileWidthTwips = tileWidthTwips,
            tileHeightTwips = tileHeightTwips,
            widthPx = buffer.width,
            heightPx = buffer.height,
        )
        return blitToHardwareBuffer(bitmap, buffer)
    }

    override fun paintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
    ): Boolean {
        val model = embeddedModels[docHandle] ?: return false
        val rendered = embeddedRenderer.renderTile(
            docHandle = docHandle,
            model = model,
            partIndex = partIndex,
            tileXTwips = tilePosXTwips,
            tileYTwips = tilePosYTwips,
            tileWidthTwips = tileWidthTwips,
            tileHeightTwips = tileHeightTwips,
            widthPx = bitmap.width,
            heightPx = bitmap.height,
        )
        Canvas(bitmap).drawBitmap(rendered, 0f, 0f, null)
        return true
    }

    override fun trimMemory() {
        embeddedRenderer.trimMemory()
    }

    override fun onDocumentClosed(docHandle: Long) {
        embeddedModels.remove(docHandle)
        embeddedRenderer.forget(docHandle)
    }
}
