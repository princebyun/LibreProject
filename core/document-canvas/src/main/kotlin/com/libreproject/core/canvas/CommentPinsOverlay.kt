package com.libreproject.core.canvas

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlin.math.roundToInt

data class CommentPinPlacement(
    val comment: DocumentComment,
    val xPx: Float,
    val yPx: Float,
)

/**
 * Projects a root [DocumentComment]'s twip anchor onto viewport coordinates docked cleanly
 * at the right margin so pins never obscure editable paragraph text.
 */
fun computeCommentPinPlacement(
    comment: DocumentComment,
    viewportController: ViewportController,
    pinSizePx: Float,
    edgeMarginPx: Float,
    anchor: TwipRect? = comment.anchorRect,
): CommentPinPlacement? {
    if (anchor == null) return null
    val snap = viewportController.currentSnapshot()
    if (snap.viewportWidthPx <= 0 || snap.viewportHeightPx <= 0) return null

    if (snap.isUnderFrozenPanes(Twip.ZERO, anchor.y)) return null
    val screenRect = viewportController.documentTwipRectToScreenRect(anchor)
    val yPx = screenRect.top.coerceIn(
        -pinSizePx,
        snap.viewportHeightPx.toFloat() + pinSizePx,
    )
    if (yPx < -pinSizePx * 0.5f || yPx > snap.viewportHeightPx.toFloat()) return null

    val dockedX = (snap.viewportWidthPx - pinSizePx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
    return CommentPinPlacement(comment = comment, xPx = dockedX, yPx = yPx)
}

/**
 * Transparent overlay rendering clickable document comment pins synchronized with
 * [ViewportController] via layout-phase offset reads (zero pan/zoom recompositions).
 */
@Composable
fun CommentPinsOverlay(
    comments: List<DocumentComment>,
    selectedCommentId: String?,
    viewportController: ViewportController,
    viewportRevisionProvider: () -> Long,
    onCommentPinClick: (DocumentComment) -> Unit,
    modifier: Modifier = Modifier,
    /** Where a comment on a Calc cell is; read while placing the pins, as it depends on the zoom. */
    cellRectOf: (CalcCell) -> TwipRect? = { null },
) {
    val rootComments = comments.filter { it.parentId == null && (it.anchorRect != null || it.cell != null) }
    if (rootComments.isEmpty()) return

    val density = LocalDensity.current
    val pinSizeDp = 32.dp
    val pinSizePx = with(density) { pinSizeDp.toPx() }
    val edgeMarginPx = with(density) { 8.dp.toPx() }

    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        rootComments.forEach { comment ->
            val isSelected = comment.id == selectedCommentId
            val containerColor = when {
                isSelected -> MaterialTheme.colorScheme.primary
                comment.resolved -> MaterialTheme.colorScheme.surfaceContainerHigh
                else -> MaterialTheme.colorScheme.tertiaryContainer
            }
            val contentColor = when {
                isSelected -> MaterialTheme.colorScheme.onPrimary
                comment.resolved -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.onTertiaryContainer
            }

            Surface(
                shape = CircleShape,
                color = containerColor,
                shadowElevation = if (isSelected) 4.dp else 2.dp,
                border = BorderStroke(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier
                    .offset {
                        // Read viewport revision strictly in layout phase to avoid recomposition on scroll/zoom.
                        viewportRevisionProvider()
                        val placement = computeCommentPinPlacement(
                            comment = comment,
                            viewportController = viewportController,
                            pinSizePx = pinSizePx,
                            edgeMarginPx = edgeMarginPx,
                            anchor = comment.anchorRect ?: comment.cell?.let(cellRectOf),
                        )
                        if (placement != null) {
                            IntOffset(placement.xPx.roundToInt(), placement.yPx.roundToInt())
                        } else {
                            IntOffset(-10_000, -10_000)
                        }
                    }
                    .size(pinSizeDp)
                    .clickable { onCommentPinClick(comment) },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (comment.resolved) {
                            Icons.Outlined.CheckCircleOutline
                        } else {
                            Icons.Outlined.ChatBubbleOutline
                        },
                        contentDescription = stringResource(R.string.canvas_comment_pin_desc, comment.author),
                        tint = contentColor,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 240)
@Composable
private fun CommentPinsOverlayPreview() {
    val controller = ViewportController(dpi = 96f).apply {
        configureDocument(TwipRect.A4_PAGE, partIndex = 0)
        updateViewportSize(widthPx = 900, heightPx = 600, fitWidthIfUnset = false)
    }
    LibreTheme {
        CommentPinsOverlay(
            comments = listOf(
                DocumentComment(
                    id = "c1",
                    author = "Kim",
                    dateTime = "2026-12-03",
                    text = "Check indentation",
                    anchorRect = TwipRect(Twip(1440), Twip(1200), Twip.ZERO, Twip(280)),
                    resolved = false,
                ),
                DocumentComment(
                    id = "c2",
                    author = "Lee",
                    dateTime = "2026-12-03",
                    text = "Approved",
                    anchorRect = TwipRect(Twip(1440), Twip(2800), Twip.ZERO, Twip(280)),
                    resolved = true,
                ),
            ),
            selectedCommentId = "c1",
            viewportController = controller,
            viewportRevisionProvider = { 0L },
            onCommentPinClick = {},
        )
    }
}
