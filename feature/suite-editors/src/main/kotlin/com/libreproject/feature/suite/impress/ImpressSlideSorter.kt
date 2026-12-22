package com.libreproject.feature.suite.impress

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.zIndex
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.SlideViewMode
import com.libreproject.feature.suite.R

/**
 * Adaptive Left Slide/Page Sorter panel (ARCHITECTURE.md Section 6.2):
 * - Expanded (`isExpanded = true`): fixed `180.dp` panel with multi-select, reorder, duplicate, hide/show, delete, and Master toggle
 * - Medium (`isExpanded = false`): collapsible `120.dp` thumbnail rail
 */
@Composable
fun ImpressSlideSorterPanel(
    family: DocumentFamily,
    parts: List<DocumentPart>,
    currentPartIndex: Int,
    selectedSlideIndices: Set<Int>,
    viewMode: SlideViewMode,
    isExpanded: Boolean,
    isReadOnly: Boolean,
    onSelectPart: (Int) -> Unit,
    onToggleSelectSlide: (Int) -> Unit,
    onAddSlide: () -> Unit,
    onDuplicateSlide: (Int) -> Unit,
    onDeleteSlide: (Int) -> Unit,
    onMoveSlide: (fromIndex: Int, toIndex: Int) -> Unit,
    onToggleHideSlide: (Int) -> Unit,
    onToggleMasterView: () -> Unit,
    modifier: Modifier = Modifier,
    onDuplicateSelectedSlides: () -> Unit = {},
    onToggleHideSelectedSlides: () -> Unit = {},
    onDeleteSelectedSlides: () -> Unit = {},
    onClearSlideSelection: () -> Unit = {},
    slideAspectRatio: Float = 16f / 9f,
    loadSlideThumbnail: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = { _, _ -> null },
    /** Bumped per [DocumentPart.hash] when the slide's content changed: its thumbnail re-renders. */
    thumbnailRevisions: Map<String, Int> = emptyMap(),
) {
    var railCollapsed by remember { mutableStateOf(false) }
    var pendingDeletePart by remember { mutableStateOf<DocumentPart?>(null) }
    var pendingBatchDeleteCount by remember { mutableStateOf<Int?>(null) }

    if (!isExpanded && railCollapsed) {
        Surface(
            modifier = modifier
                .width(40.dp)
                .fillMaxHeight(),
            tonalElevation = 1.dp,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(vertical = LibreSpacing.xs),
            ) {
                IconButton(onClick = { railCollapsed = false }) {
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = stringResource(R.string.suite_impress_rail_toggle),
                    )
                }
            }
        }
        return
    }

    val panelWidth = if (isExpanded) 180.dp else 120.dp
    val headerTitle = if (family == DocumentFamily.IMPRESS) {
        stringResource(R.string.suite_impress_slide_sorter_title)
    } else {
        stringResource(R.string.suite_draw_page_sorter_title)
    }

    Surface(
        modifier = modifier
            .width(panelWidth)
            .fillMaxHeight(),
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxHeight()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!isReadOnly) {
                    IconButton(onClick = onAddSlide) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.suite_impress_add_slide),
                        )
                    }
                }
                if (!isExpanded) {
                    IconButton(onClick = { railCollapsed = true }) {
                        Icon(
                            imageVector = Icons.Outlined.ChevronLeft,
                            contentDescription = stringResource(R.string.suite_impress_rail_toggle),
                        )
                    }
                }
            }

            if (family == DocumentFamily.IMPRESS && isExpanded) {
                FilterChip(
                    selected = viewMode != SlideViewMode.NORMAL,
                    onClick = onToggleMasterView,
                    leadingIcon = { Icon(Icons.Outlined.Layers, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = {
                        Text(
                            text = stringResource(viewMode.toggleLabelRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LibreSpacing.xs),
                )
            }

            val validSelectedCount = selectedSlideIndices.count { idx -> parts.any { it.index == idx } }
            if (isExpanded && !isReadOnly && validSelectedCount > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
                ) {
                    Column(modifier = Modifier.padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.suite_impress_selected_count, validSelectedCount),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            IconButton(
                                onClick = onClearSlideSelection,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.suite_impress_clear_selection),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = onDuplicateSelectedSlides,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ContentCopy,
                                    contentDescription = stringResource(R.string.suite_impress_batch_duplicate),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            if (family == DocumentFamily.IMPRESS) {
                                IconButton(
                                    onClick = onToggleHideSelectedSlides,
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.VisibilityOff,
                                        contentDescription = stringResource(R.string.suite_impress_batch_toggle_hide),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { pendingBatchDeleteCount = validSelectedCount },
                                enabled = parts.size > 1,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = stringResource(R.string.suite_impress_batch_delete),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = LibreSpacing.xxs))

            val listState = rememberLazyListState()
            LaunchedEffect(currentPartIndex, parts.size) {
                val targetPos = parts.indexOfFirst { it.index == currentPartIndex }
                if (targetPos >= 0) {
                    listState.animateScrollToItem(targetPos)
                }
            }
            // Long-press a thumbnail and drag it to reorder; the move is sent once, on release.
            var draggingPosition by remember { mutableStateOf<Int?>(null) }
            var dragOffsetY by remember { mutableFloatStateOf(0f) }
            val latestParts by rememberUpdatedState(parts)
            val latestOnMoveSlide by rememberUpdatedState(onMoveSlide)
            val canReorder = !isReadOnly && parts.size > 1
            fun finishDrag() {
                val from = draggingPosition
                val visible = listState.layoutInfo.visibleItemsInfo
                val dragged = visible.firstOrNull { it.index == from }
                if (from != null && dragged != null) {
                    val target = SlideGestureMath.reorderTarget(
                        fromIndex = from,
                        draggedCenterY = dragged.offset + dragged.size / 2f + dragOffsetY,
                        itemSpans = visible.map { Triple(it.index, it.offset.toFloat(), (it.offset + it.size).toFloat()) },
                    )
                    val fromPart = latestParts.getOrNull(from)
                    val toPart = latestParts.getOrNull(target)
                    if (fromPart != null && toPart != null && target != from) {
                        latestOnMoveSlide(fromPart.index, toPart.index)
                    }
                }
                draggingPosition = null
                dragOffsetY = 0f
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                itemsIndexed(parts, key = { _, it -> "${it.index}_${it.hash}" }) { position, part ->
                    val isDragging = draggingPosition == position
                    Box(
                        modifier = Modifier
                            .zIndex(if (isDragging) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) dragOffsetY else 0f
                                shadowElevation = if (isDragging) 8.dp.toPx() else 0f
                                alpha = if (isDragging) 0.92f else 1f
                            }
                            .then(
                                if (canReorder) {
                                    Modifier.pointerInput(position, part.hash) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                draggingPosition = position
                                                dragOffsetY = 0f
                                            },
                                            onDrag = { change, amount ->
                                                change.consume()
                                                dragOffsetY += amount.y
                                            },
                                            onDragEnd = { finishDrag() },
                                            onDragCancel = {
                                                draggingPosition = null
                                                dragOffsetY = 0f
                                            },
                                        )
                                    }
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                    SlideThumbnailCard(
                        part = part,
                        isCurrent = part.index == currentPartIndex,
                        isSelected = part.index in selectedSlideIndices,
                        showMultiSelectAndActions = isExpanded && !isReadOnly,
                        canMoveUp = part.index > 0,
                        canMoveDown = part.index < parts.lastIndex,
                        canDelete = parts.size > 1,
                        isImpress = family == DocumentFamily.IMPRESS,
                        slideAspectRatio = slideAspectRatio,
                        loadSlideThumbnail = loadSlideThumbnail,
                        thumbnailRevision = thumbnailRevisions[part.hash] ?: 0,
                        onSelect = { onSelectPart(part.index) },
                        onToggleSelect = { onToggleSelectSlide(part.index) },
                        onMoveUp = { onMoveSlide(part.index, (part.index - 1).coerceAtLeast(0)) },
                        onMoveDown = { onMoveSlide(part.index, (part.index + 1).coerceAtMost(parts.lastIndex)) },
                        onDuplicate = { onDuplicateSlide(part.index) },
                        onToggleHide = { onToggleHideSlide(part.index) },
                        onDelete = { pendingDeletePart = part },
                    )
                    }
                }
            }
        }
    }

    pendingDeletePart?.let { target ->
        SlideDeleteConfirmDialog(
            message = stringResource(R.string.suite_impress_delete_confirm_message, target.name),
            onConfirm = {
                pendingDeletePart = null
                onDeleteSlide(target.index)
            },
            onDismiss = { pendingDeletePart = null },
        )
    }

    pendingBatchDeleteCount?.let { count ->
        SlideDeleteConfirmDialog(
            message = stringResource(R.string.suite_impress_batch_delete_confirm_message, count),
            onConfirm = {
                pendingBatchDeleteCount = null
                onDeleteSelectedSlides()
            },
            onDismiss = { pendingBatchDeleteCount = null },
        )
    }
}

/**
 * Compact bottom pill bar (ARCHITECTURE.md Section 6.2): tapping the slide number pill
 * opens a horizontal slide carousel bottom sheet with add, duplicate, reorder, hide, and delete controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImpressCompactSlidePillBar(
    family: DocumentFamily,
    parts: List<DocumentPart>,
    currentPartIndex: Int,
    viewMode: SlideViewMode,
    isReadOnly: Boolean,
    onSelectPart: (Int) -> Unit,
    onAddSlide: () -> Unit,
    onDuplicateSlide: (Int) -> Unit,
    onDeleteSlide: (Int) -> Unit,
    onMoveSlide: (fromIndex: Int, toIndex: Int) -> Unit,
    onToggleHideSlide: (Int) -> Unit,
    onToggleMasterView: () -> Unit,
    modifier: Modifier = Modifier,
    onDuplicateSelectedSlides: () -> Unit = {},
    onToggleHideSelectedSlides: () -> Unit = {},
    onDeleteSelectedSlides: () -> Unit = {},
    onClearSlideSelection: () -> Unit = {},
    slideAspectRatio: Float = 16f / 9f,
    loadSlideThumbnail: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = { _, _ -> null },
    /** Bumped per [DocumentPart.hash] when the slide's content changed: its thumbnail re-renders. */
    thumbnailRevisions: Map<String, Int> = emptyMap(),
) {
    var showCarouselSheet by remember { mutableStateOf(false) }
    var pendingDeletePart by remember { mutableStateOf<DocumentPart?>(null) }
    val total = parts.size.coerceAtLeast(1)
    val pillText = if (family == DocumentFamily.IMPRESS) {
        stringResource(R.string.suite_impress_slide_pill, currentPartIndex + 1, total)
    } else {
        stringResource(R.string.suite_draw_page_pill, currentPartIndex + 1, total)
    }

    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 2.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(
                onClick = { onSelectPart((currentPartIndex - 1).coerceAtLeast(0)) },
                enabled = currentPartIndex > 0,
            ) {
                Icon(Icons.Outlined.ChevronLeft, contentDescription = stringResource(R.string.suite_prev_part))
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.clickable { showCarouselSheet = true },
            ) {
                Text(
                    text = pillText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!isReadOnly) {
                    IconButton(onClick = onAddSlide) {
                        Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.suite_impress_add_slide))
                    }
                }
                IconButton(
                    onClick = { onSelectPart((currentPartIndex + 1).coerceAtMost(total - 1)) },
                    enabled = currentPartIndex < total - 1,
                ) {
                    Icon(Icons.Outlined.ChevronRight, contentDescription = stringResource(R.string.suite_next_part))
                }
            }
        }
    }

    if (showCarouselSheet) {
        ModalBottomSheet(onDismissRequest = { showCarouselSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LibreSpacing.md)
                    .padding(bottom = LibreSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (family == DocumentFamily.IMPRESS) {
                            stringResource(R.string.suite_impress_slide_sorter_title)
                        } else {
                            stringResource(R.string.suite_draw_page_sorter_title)
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                        if (family == DocumentFamily.IMPRESS) {
                            FilterChip(
                                selected = viewMode != SlideViewMode.NORMAL,
                                onClick = onToggleMasterView,
                                label = { Text(stringResource(viewMode.toggleLabelRes)) },
                            )
                        }
                        if (!isReadOnly) {
                            IconButton(onClick = onAddSlide) {
                                Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.suite_impress_add_slide))
                            }
                        }
                    }
                }

                val carouselListState = rememberLazyListState()
                LaunchedEffect(currentPartIndex, parts.size) {
                    val targetPos = parts.indexOfFirst { it.index == currentPartIndex }
                    if (targetPos >= 0) {
                        carouselListState.animateScrollToItem(targetPos)
                    }
                }

                LazyRow(
                    state = carouselListState,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(parts, key = { "${it.index}_${it.hash}" }) { part ->
                        Box(modifier = Modifier.width(164.dp)) {
                            SlideThumbnailCard(
                                part = part,
                                isCurrent = part.index == currentPartIndex,
                                isSelected = false,
                                showMultiSelectAndActions = !isReadOnly,
                                canMoveUp = part.index > 0,
                                canMoveDown = part.index < parts.lastIndex,
                                canDelete = parts.size > 1,
                                isImpress = family == DocumentFamily.IMPRESS,
                                slideAspectRatio = slideAspectRatio,
                                loadSlideThumbnail = loadSlideThumbnail,
                                thumbnailRevision = thumbnailRevisions[part.hash] ?: 0,
                                onSelect = {
                                    onSelectPart(part.index)
                                    showCarouselSheet = false
                                },
                                onToggleSelect = {},
                                onMoveUp = { onMoveSlide(part.index, (part.index - 1).coerceAtLeast(0)) },
                                onMoveDown = { onMoveSlide(part.index, (part.index + 1).coerceAtMost(parts.lastIndex)) },
                                onDuplicate = { onDuplicateSlide(part.index) },
                                onToggleHide = { onToggleHideSlide(part.index) },
                                onDelete = { pendingDeletePart = part },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDeletePart?.let { target ->
        SlideDeleteConfirmDialog(
            message = stringResource(R.string.suite_impress_delete_confirm_message, target.name),
            onConfirm = {
                pendingDeletePart = null
                onDeleteSlide(target.index)
            },
            onDismiss = { pendingDeletePart = null },
        )
    }
}

/** Names the toggle that opens the masters and, from any other view, leads back to the slides. */
internal val SlideViewMode.toggleLabelRes: Int
    @StringRes get() = when (this) {
        SlideViewMode.NORMAL -> R.string.suite_impress_master_mode
        SlideViewMode.MASTER -> R.string.suite_impress_master_active
        SlideViewMode.NOTES -> R.string.suite_impress_notes_active
    }

@Composable
private fun SlideDeleteConfirmDialog(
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
private fun SlideThumbnailCard(
    part: DocumentPart,
    isCurrent: Boolean,
    isSelected: Boolean,
    showMultiSelectAndActions: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    canDelete: Boolean,
    isImpress: Boolean,
    slideAspectRatio: Float,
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
    var thumbnail by remember(part.hash) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(part.index, part.hash, thumbnailRevision) {
        loadSlideThumbnail(part.index, 240)?.let { thumbnail = it }
    }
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
                val rendered = thumbnail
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

@Preview(showBackground = true, widthDp = 180, heightDp = 520)
@Composable
private fun ImpressSlideSorterExpandedPreview() {
    LibreTheme {
        ImpressSlideSorterPanel(
            family = DocumentFamily.IMPRESS,
            parts = listOf(
                DocumentPart(0, "Title Slide", "s0"),
                DocumentPart(1, "Architecture", "s1"),
                DocumentPart(2, "Appendix", "s2", isVisible = false),
            ),
            currentPartIndex = 1,
            selectedSlideIndices = setOf(1),
            viewMode = SlideViewMode.NORMAL,
            isExpanded = true,
            isReadOnly = false,
            onSelectPart = {},
            onToggleSelectSlide = {},
            onAddSlide = {},
            onDuplicateSlide = {},
            onDeleteSlide = {},
            onMoveSlide = { _, _ -> },
            onToggleHideSlide = {},
            onToggleMasterView = {},
        )
    }
}
