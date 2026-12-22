package com.libreproject.feature.suite.impress

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.DocumentPart

/** The slide being dragged, and where it was picked up in the list's viewport. */
private data class SlideDrag(val part: DocumentPart, val position: Int, val startTop: Float, val height: Float)

/**
 * The slides from top to bottom. Long-press a slide and drag it to reorder; held at an edge, the list
 * scrolls on under it. The move is sent once, on release.
 */
@Composable
internal fun SlideReorderList(
    parts: List<DocumentPart>,
    listState: LazyListState,
    canReorder: Boolean,
    onMoveSlide: (fromIndex: Int, toIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
    card: @Composable (DocumentPart) -> Unit,
) {
    var drag by remember { mutableStateOf<SlideDrag?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val latestParts by rememberUpdatedState(parts)
    val latestOnMoveSlide by rememberUpdatedState(onMoveSlide)

    fun drop() {
        val dropped = drag ?: return
        val target = SlideGestureMath.reorderTarget(
            fromIndex = dropped.position,
            draggedCenterY = dropped.startTop + dragOffsetY + dropped.height / 2f,
            itemSpans = listState.layoutInfo.visibleItemsInfo.map {
                Triple(it.index, it.offset.toFloat(), (it.offset + it.size).toFloat())
            },
        )
        val toPart = latestParts.getOrNull(target)
        // The slides may have changed under the finger; then the drag no longer means anything.
        if (toPart != null && target != dropped.position && latestParts.getOrNull(dropped.position) == dropped.part) {
            latestOnMoveSlide(dropped.part.index, toPart.index)
        }
        drag = null
    }

    LaunchedEffect(drag) {
        val dragged = drag ?: return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val top = dragged.startTop + dragOffsetY
            val step = SlideGestureMath.edgeScrollStep(
                itemTop = top,
                itemBottom = top + dragged.height,
                listHeight = listState.layoutInfo.viewportSize.height.toFloat(),
                maxStep = dragged.height * MAX_EDGE_SCROLL_SHARE,
            )
            // A slide picked up half outside the list does not scroll it until it is dragged that way.
            if (step * dragOffsetY > 0f) listState.scrollBy(step)
        }
    }

    Box(modifier = modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            itemsIndexed(parts, key = { _, it -> "${it.index}_${it.hash}" }) { position, part ->
                // Pinned while dragged: scrolled out of view, the item would be disposed and drop the gesture.
                val pinnable = LocalPinnableContainer.current
                val dragGesture = Modifier.pointerInput(position, part.hash) {
                    var pin: PinnableContainer.PinnedHandle? = null
                    try {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == position }
                                if (item != null) {
                                    pin = pinnable?.pin()
                                    dragOffsetY = 0f
                                    drag = SlideDrag(part, position, item.offset.toFloat(), item.size.toFloat())
                                }
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffsetY += amount.y
                            },
                            onDragEnd = {
                                drop()
                                pin?.release()
                                pin = null
                            },
                            onDragCancel = {
                                drag = null
                                pin?.release()
                                pin = null
                            },
                        )
                    } finally {
                        if (pin != null) drag = null
                        pin?.release()
                    }
                }
                Box(
                    modifier = Modifier
                        .graphicsLayer { alpha = if (drag?.position == position) 0.35f else 1f }
                        .then(if (canReorder) dragGesture else Modifier),
                ) {
                    card(part)
                }
            }
        }
        // The slide under the finger, drawn over the list: its own item may be scrolled out of view.
        drag?.let { dragged ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = dragged.startTop + dragOffsetY
                        shadowElevation = 8.dp.toPx()
                        alpha = 0.92f
                    },
            ) {
                card(dragged.part)
            }
        }
    }
}

/** Fastest edge scroll per frame, as a share of a thumbnail's height. */
private const val MAX_EDGE_SCROLL_SHARE = 0.12f
