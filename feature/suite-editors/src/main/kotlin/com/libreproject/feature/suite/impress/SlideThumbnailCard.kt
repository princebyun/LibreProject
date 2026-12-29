package com.libreproject.feature.suite.impress

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.SlideViewMode
import com.libreproject.feature.suite.R

/** Names the toggle that opens the masters and, from any other view, leads back to the slides. */
internal val SlideViewMode.toggleLabelRes: Int
    @StringRes get() = when (this) {
        SlideViewMode.NORMAL -> R.string.suite_impress_master_mode
        SlideViewMode.MASTER -> R.string.suite_impress_master_active
        SlideViewMode.NOTES -> R.string.suite_impress_notes_active
    }

@Composable
internal fun SlideDeleteConfirmDialog(
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.suite_impress_delete_confirm_title)) },
        text = { Text(message) },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(R.string.suite_impress_delete_confirm_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.suite_calc_dialog_cancel))
            }
        },
    )
}

@Composable
internal fun SlideThumbnailCard(
    part: DocumentPart,
    isCurrent: Boolean,
    isSelected: Boolean,
    showMultiSelectAndActions: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    canDelete: Boolean,
    isImpress: Boolean,
    slideAspectRatio: Float,
    viewMode: SlideViewMode,
    thumbnails: SlideThumbnailCache,
    loadSlideThumbnail: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap?,
    thumbnailRevision: Int,
    onSelect: () -> Unit,
    onToggleSelect: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDuplicate: () -> Unit,
    onToggleHide: () -> Unit,
    onDelete: () -> Unit,
) {
    // An edit re-renders in place: the old picture stays until the new one is ready (no blank flash).
    var thumbnail by remember(part.hash, viewMode) { mutableStateOf(thumbnails[part.hash, viewMode]) }
    var renderWidthPx by remember { mutableIntStateOf(0) }
    LaunchedEffect(part.index, part.hash, viewMode, thumbnailRevision, renderWidthPx) {
        if (renderWidthPx == 0) return@LaunchedEffect
        val shown = thumbnail
        if (shown?.revision == thumbnailRevision && shown.requestedWidthPx >= renderWidthPx) return@LaunchedEffect
        loadSlideThumbnail(part.index, renderWidthPx)?.let { image ->
            thumbnail = SlideThumbnailCache.Thumbnail(image, thumbnailRevision, renderWidthPx)
                .also { thumbnails.put(part.hash, viewMode, it) }
        }
    }
    val selectLabel = stringResource(R.string.suite_impress_select_slide, part.index + 1)
    OutlinedCard(
        border = BorderStroke(
            width = if (isCurrent) 2.dp else 1.dp,
            color = if (isCurrent) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
    ) {
        Column(modifier = Modifier.padding(LibreSpacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${part.index + 1}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!part.isVisible) {
                    Text(
                        text = stringResource(R.string.suite_impress_hidden_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (showMultiSelectAndActions) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { onToggleSelect() },
                            modifier = Modifier.semantics { contentDescription = selectLabel },
                        )
                        SlideActionsMenu(
                            part = part,
                            canMoveUp = canMoveUp,
                            canMoveDown = canMoveDown,
                            canDelete = canDelete,
                            isImpress = isImpress,
                            onMoveUp = onMoveUp,
                            onMoveDown = onMoveDown,
                            onDuplicate = onDuplicate,
                            onToggleHide = onToggleHide,
                            onDelete = onDelete,
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { renderWidthPx = SlideThumbnailCache.renderWidthPx(it.width) }
                    .padding(top = LibreSpacing.xxs)
                    .aspectRatio(slideAspectRatio.coerceIn(0.5f, 2.5f))
                    .background(
                        color = if (part.isVisible) {
                            MaterialTheme.colorScheme.surfaceContainerLowest
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        shape = RoundedCornerShape(4.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val rendered = thumbnail?.image
                if (rendered != null) {
                    Image(
                        bitmap = rendered,
                        contentDescription = part.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(
                        text = part.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(LibreSpacing.xs),
                    )
                }
            }
        }
    }
}

/** Per-slide actions behind one full-size (48dp) button instead of a row of tiny icons. */
@Composable
private fun SlideActionsMenu(
    part: DocumentPart,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    canDelete: Boolean,
    isImpress: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDuplicate: () -> Unit,
    onToggleHide: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.suite_impress_slide_actions))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            fun pick(action: () -> Unit): () -> Unit = {
                open = false
                action()
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.suite_impress_move_up)) },
                leadingIcon = { Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = null) },
                enabled = canMoveUp,
                onClick = pick(onMoveUp),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.suite_impress_move_down)) },
                leadingIcon = { Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null) },
                enabled = canMoveDown,
                onClick = pick(onMoveDown),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.suite_impress_duplicate_slide)) },
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                onClick = pick(onDuplicate),
            )
            if (isImpress) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (part.isVisible) R.string.suite_impress_hide_slide else R.string.suite_impress_show_slide,
                            ),
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (part.isVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = null,
                        )
                    },
                    onClick = pick(onToggleHide),
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.suite_impress_delete_slide)) },
                leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                enabled = canDelete,
                onClick = pick(onDelete),
            )
        }
    }
}
