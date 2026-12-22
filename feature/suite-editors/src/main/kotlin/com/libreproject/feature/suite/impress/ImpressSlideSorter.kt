package com.libreproject.feature.suite.impress

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
    val thumbnails = remember { SlideThumbnailCache() }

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

            if (isExpanded && !isReadOnly) {
                SlideBatchActions(
                    family = family,
                    parts = parts,
                    selectedSlideIndices = selectedSlideIndices,
                    onDuplicate = onDuplicateSelectedSlides,
                    onToggleHide = onToggleHideSelectedSlides,
                    onDelete = onDeleteSelectedSlides,
                    onClearSelection = onClearSlideSelection,
                    modifier = Modifier.padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
                )
            }

            HorizontalDivider(modifier = Modifier.padding(top = LibreSpacing.xxs))

            val listState = rememberLazyListState()
            LaunchedEffect(currentPartIndex, parts.size) {
                val targetPos = parts.indexOfFirst { it.index == currentPartIndex }
                if (targetPos >= 0) {
                    listState.animateScrollToItem(targetPos)
                }
            }
            SlideReorderList(
                parts = parts,
                listState = listState,
                canReorder = !isReadOnly && parts.size > 1,
                onMoveSlide = onMoveSlide,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(LibreSpacing.xs),
            ) { part ->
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
                    viewMode = viewMode,
                    thumbnails = thumbnails,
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
