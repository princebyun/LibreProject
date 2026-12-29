package com.libreproject.core.canvas

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.model.TwipRect
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Pure math helpers for the draggable fast scrollbar and Writer page badge (G14). */
internal object FastScrollbarMath {
    /** Show the fast scrollbar only when the document exceeds 1.5× the viewport height. */
    const val MIN_SCROLLABLE_RATIO = 1.5f
    const val MIN_THUMB_HEIGHT_DP = 44f
    const val MAX_THUMB_HEIGHT_FRACTION = 0.35f

    data class Metrics(
        val visible: Boolean,
        val scrollFraction: Float,
        val thumbHeightPx: Float,
        val thumbOffsetPx: Float,
        val maxThumbOffsetPx: Float,
    )

    fun compute(
        snapshot: ViewportSnapshot,
        trackHeightPx: Float,
        minThumbHeightPx: Float,
    ): Metrics {
        val contentHeight = (snapshot.viewportHeightPx - snapshot.contentInsetTopPx).coerceAtLeast(1f)
        val docHeightPx = TwipConverter.twipToPx(snapshot.documentSizeTwips.height, snapshot.dpi, snapshot.zoomMilli)
        if (trackHeightPx <= minThumbHeightPx || docHeightPx < contentHeight * MIN_SCROLLABLE_RATIO) {
            return Metrics(visible = false, scrollFraction = 0f, thumbHeightPx = 0f, thumbOffsetPx = 0f, maxThumbOffsetPx = 0f)
        }
        val maxScrollY = (docHeightPx - contentHeight).coerceAtLeast(1f)
        val fraction = (snapshot.scrollYPx / maxScrollY).coerceIn(0f, 1f)
        val proportionalThumb = (contentHeight / docHeightPx) * trackHeightPx
        val thumbHeight = proportionalThumb.coerceIn(minThumbHeightPx, trackHeightPx * MAX_THUMB_HEIGHT_FRACTION)
        val maxThumbOffset = (trackHeightPx - thumbHeight).coerceAtLeast(1f)
        return Metrics(
            visible = true,
            scrollFraction = fraction,
            thumbHeightPx = thumbHeight,
            thumbOffsetPx = fraction * maxThumbOffset,
            maxThumbOffsetPx = maxThumbOffset,
        )
    }

    /** Maps a pointer Y inside the track to a `0f..1f` vertical scroll fraction. */
    fun fractionForPointerY(pointerYPx: Float, thumbHeightPx: Float, trackHeightPx: Float): Float {
        val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        return ((pointerYPx - thumbHeightPx * 0.5f) / travel).coerceIn(0f, 1f)
    }

    /**
     * Returns the 1-based page number currently centered in [visibleRect] from [pageRects]
     * (supplied by LibreOffice `getPartPageRectangles`), or `null` when unavailable.
     */
    fun currentPageNumber(visibleRect: TwipRect, pageRects: List<TwipRect>): Int? {
        if (pageRects.isEmpty() || visibleRect.isEmpty) return null
        val anchorY = visibleRect.y.value + visibleRect.height.value / 3L
        val exactIndex = pageRects.indexOfFirst { page ->
            anchorY >= page.y.value && anchorY <= page.bottom.value
        }
        if (exactIndex >= 0) return exactIndex + 1
        var bestIdx = 0
        var bestDist = Long.MAX_VALUE
        pageRects.forEachIndexed { idx, page ->
            val center = page.y.value + page.height.value / 2L
            val dist = kotlin.math.abs(center - anchorY)
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = idx
            }
        }
        return bestIdx + 1
    }
}

/**
 * Right-edge draggable fast scrollbar with auto-hide and a Material 3 page / percentage indicator
 * bubble while dragging (G14).
 */
@Composable
internal fun DocumentFastScrollbar(
    viewportController: ViewportController,
    viewportRevisionProvider: () -> Long,
    pageRects: List<TwipRect>,
    onStartDrag: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val minThumbPx = with(density) { FastScrollbarMath.MIN_THUMB_HEIGHT_DP.dp.toPx() }
    val trackPaddingPx = with(density) { 12.dp.toPx() }
    val revision = viewportRevisionProvider()
    val snapshot = viewportController.currentSnapshot()
    val trackHeightPx = (snapshot.viewportHeightPx - snapshot.contentInsetTopPx - trackPaddingPx * 2f).coerceAtLeast(0f)
    val metrics = FastScrollbarMath.compute(snapshot, trackHeightPx, minThumbPx)

    var isDragging by remember { mutableStateOf(false) }
    var visibleAfterScroll by remember { mutableStateOf(false) }
    var lastObservedScrollY by remember { mutableStateOf(snapshot.scrollYPx) }

    LaunchedEffect(revision, isDragging) {
        val currentScrollY = viewportController.currentSnapshot().scrollYPx
        if (isDragging) {
            visibleAfterScroll = true
            lastObservedScrollY = currentScrollY
            return@LaunchedEffect
        }
        // Also when a drag just ended: the scroll position is no news then, but the bar still shows.
        if (visibleAfterScroll || kotlin.math.abs(currentScrollY - lastObservedScrollY) > 1f) {
            lastObservedScrollY = currentScrollY
            visibleAfterScroll = true
            delay(FAST_SCROLLBAR_HIDE_DELAY_MS)
            visibleAfterScroll = false
        }
    }

    if (!metrics.visible) return

    val showBar = isDragging || visibleAfterScroll
    val latestTrackHeightPx by rememberUpdatedState(trackHeightPx)
    val touchSlopPx = with(density) { 12.dp.toPx() }
    // Stays where the drag began: positions in it are relative to it.
    var dragOriginPx by remember { mutableStateOf<Float?>(null) }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .padding(top = with(density) { (snapshot.contentInsetTopPx + trackPaddingPx).toDp() }, bottom = 12.dp, end = 4.dp),
        contentAlignment = Alignment.TopEnd,
    ) {
        // Over the thumb only, and only while it shows: what lies beside it (selection and fill handles,
        // comment pins) has to stay reachable.
        if (showBar) Box(
            modifier = Modifier
                .offset { IntOffset(x = 0, y = (dragOriginPx ?: (metrics.thumbOffsetPx - touchSlopPx)).roundToInt()) }
                .size(width = 28.dp, height = with(density) { (metrics.thumbHeightPx + touchSlopPx * 2f).toDp() })
                .pointerInput(viewportController) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.isConsumed) return@awaitEachGesture
                        val trackPx = latestTrackHeightPx
                        val currentMetrics = FastScrollbarMath.compute(viewportController.currentSnapshot(), trackPx, minThumbPx)
                        if (!currentMetrics.visible) return@awaitEachGesture
                        down.consume()
                        val originPx = currentMetrics.thumbOffsetPx - touchSlopPx
                        dragOriginPx = originPx
                        isDragging = true
                        onStartDrag()
                        try {
                            val startFrac = FastScrollbarMath.fractionForPointerY(
                                originPx + down.position.y,
                                currentMetrics.thumbHeightPx,
                                trackPx,
                            )
                            viewportController.scrollToVerticalFraction(startFrac)
                            drag(down.id) { change ->
                                change.consume()
                                val frac = FastScrollbarMath.fractionForPointerY(
                                    originPx + change.position.y,
                                    currentMetrics.thumbHeightPx,
                                    trackPx,
                                )
                                viewportController.scrollToVerticalFraction(frac)
                            }
                        } finally {
                            isDragging = false
                            dragOriginPx = null
                        }
                    }
                },
        )
        AnimatedVisibility(
            visible = showBar,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(x = 0, y = metrics.thumbOffsetPx.roundToInt()) }
                    .size(
                        width = if (isDragging) 10.dp else 6.dp,
                        height = with(density) { metrics.thumbHeightPx.toDp() },
                    )
                    .background(
                        color = if (isDragging) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                        },
                        shape = RoundedCornerShape(999.dp),
                    ),
            )
        }

        AnimatedVisibility(
            visible = isDragging,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            val pageNum = FastScrollbarMath.currentPageNumber(viewportController.visibleDocumentTwipRect(), pageRects)
            val label = if (pageNum != null && pageRects.size > 1) {
                stringResource(R.string.canvas_fast_scroll_page, pageNum, pageRects.size)
            } else {
                stringResource(R.string.canvas_fast_scroll_percent, (metrics.scrollFraction * 100f).roundToInt())
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .padding(end = 36.dp)
                    .offset { IntOffset(x = 0, y = (metrics.thumbOffsetPx + metrics.thumbHeightPx * 0.25f).roundToInt()) },
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private const val FAST_SCROLLBAR_HIDE_DELAY_MS = 1_500L
