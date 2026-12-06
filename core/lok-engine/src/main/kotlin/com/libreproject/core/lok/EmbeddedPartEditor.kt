package com.libreproject.core.lok

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand

/**
 * The embedded preview engine has no real sheet/slide model, so the gateway mirrors the sheet tab and
 * slide sorter commands onto its part list itself. Pure functions: they return the new part list and
 * current part, or `null` when the command does not apply (or is a no-op that must not refresh).
 */
internal object EmbeddedPartEditor {

    data class PartEdit(val parts: List<DocumentPart>, val currentPartIndex: Int)

    fun applyCalcSheetCommand(
        parts: List<DocumentPart>,
        currentPartIndex: Int,
        command: UnoCommand,
        args: Map<String, UnoArgValue>,
    ): PartEdit? {
        val mutable = parts.toMutableList()
        return when (command) {
            UnoCommand.CALC_INSERT_SHEET -> {
                val requestedName = (args["Name"] as? UnoArgValue.Str)?.value?.trim().orEmpty()
                    .ifEmpty { "Sheet${mutable.size + 1}" }
                val insertAt = ((args["Index"] as? UnoArgValue.Int32)?.value?.minus(1) ?: mutable.size)
                    .coerceIn(0, mutable.size)
                mutable.add(
                    insertAt,
                    DocumentPart(
                        index = insertAt,
                        name = requestedName,
                        hash = "sheet_${System.nanoTime()}",
                    ),
                )
                PartEdit(mutable.reindexed(), insertAt)
            }
            UnoCommand.CALC_DELETE_SHEET -> {
                if (mutable.size <= 1) return null
                val removeAt = ((args["Index"] as? UnoArgValue.Int32)?.value?.minus(1)
                    ?: currentPartIndex).coerceIn(0, mutable.lastIndex)
                mutable.removeAt(removeAt)
                val next = mutable.reindexed()
                PartEdit(next, removeAt.coerceIn(0, next.lastIndex))
            }
            UnoCommand.CALC_RENAME_SHEET -> {
                val newName = (args["Name"] as? UnoArgValue.Str)?.value?.trim().orEmpty()
                if (newName.isEmpty()) return null
                val targetIdx = ((args["Index"] as? UnoArgValue.Int32)?.value?.minus(1)
                    ?: currentPartIndex).coerceIn(0, mutable.lastIndex)
                mutable[targetIdx] = mutable[targetIdx].copy(name = newName)
                PartEdit(mutable.toList(), currentPartIndex)
            }
            UnoCommand.CALC_MOVE_OR_COPY_SHEET -> {
                val copy = (args["Copy"] as? UnoArgValue.Bool)?.value ?: false
                val srcIdx = currentPartIndex.coerceIn(0, mutable.lastIndex)
                val targetIdx = ((args["Index"] as? UnoArgValue.Int32)?.value?.minus(1)
                    ?: (srcIdx + 1)).coerceIn(0, if (copy) mutable.size else mutable.lastIndex)
                if (copy) {
                    val source = mutable[srcIdx]
                    mutable.add(
                        targetIdx,
                        source.copy(
                            name = "${source.name}_2",
                            hash = "sheet_copy_${System.nanoTime()}",
                        ),
                    )
                    PartEdit(mutable.reindexed(), targetIdx)
                } else if (srcIdx != targetIdx) {
                    val moved = mutable.removeAt(srcIdx)
                    mutable.add(targetIdx.coerceIn(0, mutable.size), moved)
                    val next = mutable.reindexed()
                    PartEdit(next, targetIdx.coerceIn(0, next.lastIndex))
                } else {
                    PartEdit(parts, currentPartIndex)
                }
            }
            UnoCommand.CALC_SET_TAB_BG_COLOR -> {
                val rgb = (args["TabBgColor"] as? UnoArgValue.Int32)?.value
                val colorHex = if (rgb != null && rgb >= 0) String.format("#%06X", rgb and 0xFFFFFF) else null
                val idx = currentPartIndex.coerceIn(0, mutable.lastIndex)
                mutable[idx] = mutable[idx].copy(tabColorHex = colorHex)
                PartEdit(mutable.toList(), currentPartIndex)
            }
            UnoCommand.CALC_PROTECT_SHEET -> {
                val protect = (args["Protect"] as? UnoArgValue.Bool)?.value
                val idx = currentPartIndex.coerceIn(0, mutable.lastIndex)
                val nextProtected = protect ?: !mutable[idx].isProtected
                mutable[idx] = mutable[idx].copy(isProtected = nextProtected)
                PartEdit(mutable.toList(), currentPartIndex)
            }
            else -> null
        }
    }

    fun applySlideCommand(
        family: DocumentFamily,
        parts: List<DocumentPart>,
        currentPartIndex: Int,
        command: UnoCommand,
        args: Map<String, UnoArgValue>,
    ): PartEdit? {
        val labelPrefix = if (family == DocumentFamily.IMPRESS) "Slide" else "Page"
        val mutable = parts.toMutableList()
        val activeIdx = currentPartIndex.coerceIn(0, mutable.lastIndex.coerceAtLeast(0))
        return when (command) {
            UnoCommand.IMPRESS_INSERT_SLIDE -> {
                val insertAt = (activeIdx + 1).coerceIn(0, mutable.size)
                val requestedName = (args["Name"] as? UnoArgValue.Str)?.value?.trim().orEmpty()
                    .ifEmpty { "$labelPrefix ${mutable.size + 1}" }
                mutable.add(
                    insertAt,
                    DocumentPart(
                        index = insertAt,
                        name = requestedName,
                        hash = "slide_${System.nanoTime()}",
                    ),
                )
                PartEdit(mutable.reindexed(), insertAt)
            }
            UnoCommand.IMPRESS_DUPLICATE_SLIDE -> {
                val src = mutable.getOrNull(activeIdx) ?: return null
                val insertAt = (activeIdx + 1).coerceIn(0, mutable.size)
                mutable.add(
                    insertAt,
                    src.copy(
                        name = "${src.name} (Copy)",
                        hash = "slide_dup_${System.nanoTime()}",
                    ),
                )
                PartEdit(mutable.reindexed(), insertAt)
            }
            UnoCommand.IMPRESS_DELETE_SLIDE -> {
                if (mutable.size <= 1) return null
                val targetIdx = ((args["Index"] as? UnoArgValue.Int32)?.value ?: activeIdx)
                    .coerceIn(0, mutable.lastIndex)
                mutable.removeAt(targetIdx)
                val next = mutable.reindexed()
                PartEdit(next, targetIdx.coerceIn(0, next.lastIndex))
            }
            UnoCommand.IMPRESS_RENAME_SLIDE -> {
                val newName = (args["Name"] as? UnoArgValue.Str)?.value?.trim().orEmpty()
                if (newName.isEmpty()) return null
                mutable[activeIdx] = mutable[activeIdx].copy(name = newName)
                PartEdit(mutable.toList(), currentPartIndex)
            }
            UnoCommand.IMPRESS_HIDE_SLIDE, UnoCommand.IMPRESS_SHOW_SLIDE -> {
                mutable[activeIdx] = mutable[activeIdx].copy(isVisible = command == UnoCommand.IMPRESS_SHOW_SLIDE)
                PartEdit(mutable.toList(), currentPartIndex)
            }
            UnoCommand.IMPRESS_MOVE_SLIDE -> {
                val targetIdx = ((args["TargetIndex"] as? UnoArgValue.Int32)?.value ?: activeIdx)
                    .coerceIn(0, mutable.lastIndex)
                if (targetIdx == activeIdx) return null
                val moved = mutable.removeAt(activeIdx)
                mutable.add(targetIdx, moved)
                PartEdit(mutable.reindexed(), targetIdx)
            }
            else -> null
        }
    }

    private fun List<DocumentPart>.reindexed(): List<DocumentPart> = mapIndexed { idx, part -> part.copy(index = idx) }
}
