package com.libreproject.feature.editorshell

import com.libreproject.core.model.DrawLayer
import com.libreproject.core.model.ImpressDrawState
import kotlinx.coroutines.flow.first

/** Puts [layers], as read from the file, in place of those shown; the chosen one stays chosen. */
internal fun ImpressDrawState.withLayers(layers: List<DrawLayer>): ImpressDrawState {
    fun indexOf(shownIndex: Int): Int {
        val name = this.layers.firstOrNull { it.index == shownIndex }?.internalName
        return layers.firstOrNull { it.internalName == name }?.index ?: layers.first().index
    }
    if (layers.isEmpty()) return this
    return copy(
        layers = layers,
        activeLayerIndex = indexOf(activeLayerIndex),
        engineActiveTabLayerIndex = indexOf(engineActiveTabLayerIndex),
    )
}
