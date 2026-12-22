package com.libreproject.feature.suite.impress

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.SlideViewMode
import com.libreproject.feature.suite.R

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
    selectedSlideIndices: Set<Int>,
    viewMode: SlideViewMode,
    isReadOnly: Boolean,
    onSelectPart: (Int) -> Unit,
    onToggleSelectSlide: (Int) -> Unit,
    onAddSlide: () -> Unit,
    onDuplicateSlide: (Int) -> Unit,
    onDeleteSlide: (Int) -> Unit,
    onMoveSlide: (fromIndex: Int, toIndex: Int) -> Unit,
    onToggleHideSlide: (Int) -> Unit,
    onToggleMasterView: () -> Unit,
    onDuplicateSelectedSlides: () -> Unit,
    onToggleHideSelectedSlides: () -> Unit,
    onDeleteSelectedSlides: () -> Unit,
    onClearSlideSelection: () -> Unit,
    modifier: Modifier = Modifier,
    slideAspectRatio: Float = 16f / 9f,
    loadSlideThumbnail: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = { _, _ -> null },
    /** Bumped per [DocumentPart.hash] when the slide's content changed: its thumbnail re-renders. */
    thumbnailRevisions: Map<String, Int> = emptyMap(),
) {
    var showCarouselSheet by remember { mutableStateOf(false) }
    // Outlives the sheet, so it opens with its pictures.
    val thumbnails = remember { SlideThumbnailCache() }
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

                if (!isReadOnly) {
                    SlideBatchActions(
                        family = family,
                        parts = parts,
                        selectedSlideIndices = selectedSlideIndices,
                        onDuplicate = onDuplicateSelectedSlides,
                        onToggleHide = onToggleHideSelectedSlides,
                        onDelete = onDeleteSelectedSlides,
                        onClearSelection = onClearSlideSelection,
                    )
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
                                isSelected = part.index in selectedSlideIndices,
                                showMultiSelectAndActions = !isReadOnly,
                                canMoveUp = part.index > 0,
                                canMoveDown = part.index < parts.lastIndex,
                                canDelete = parts.size > 1,
                                isImpress = family == DocumentFamily.IMPRESS,
                                slideAspectRatio = slideAspectRatio,
                                viewMode = viewMode,
                                thumbnails = thumbnails,
                                loadSlideThumbnail = loadSlideThumbnail,
                                thumbnailRevision = thumbnailRevisions[part.hash] ?: 0,
                                onSelect = {
                                    onSelectPart(part.index)
                                    showCarouselSheet = false
                                },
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
