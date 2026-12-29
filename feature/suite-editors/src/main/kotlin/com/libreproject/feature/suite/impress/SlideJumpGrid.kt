package com.libreproject.feature.suite.impress

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.SlideViewMode
import com.libreproject.feature.suite.R

private const val THUMBNAIL_WIDTH_PX = 320

/** All slides of the running show; the audience keeps seeing the current one until another is picked. */
@Composable
internal fun SlideJumpGrid(
    slides: List<DocumentPart>,
    currentIndex: Int,
    aspectRatio: Float,
    thumbnails: SlideThumbnailCache,
    loadSlideImage: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap?,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 150.dp),
        state = rememberLazyGridState(initialFirstVisibleItemIndex = currentIndex),
        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        modifier = modifier.fillMaxSize(),
    ) {
        itemsIndexed(slides, key = { _, slide -> slide.index }) { index, slide ->
            var image by remember(slide.hash) { mutableStateOf(thumbnails[slide.hash, SlideViewMode.NORMAL]?.image) }
            LaunchedEffect(slide.hash) {
                if (image != null) return@LaunchedEffect
                image = loadSlideImage(slide.index, THUMBNAIL_WIDTH_PX)?.also {
                    thumbnails.put(slide.hash, SlideViewMode.NORMAL, SlideThumbnailCache.Thumbnail(it, revision = 0, THUMBNAIL_WIDTH_PX))
                }
            }
            val name = slide.name.ifBlank { stringResource(R.string.suite_impress_slide_fallback, index + 1) }
            val isCurrent = index == currentIndex
            OutlinedCard(
                onClick = { onPick(index) },
                border = BorderStroke(
                    width = if (isCurrent) 3.dp else 1.dp,
                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Column {
                    Box(modifier = Modifier.fillMaxWidth().aspectRatio(aspectRatio), contentAlignment = Alignment.Center) {
                        image?.let {
                            Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                        }
                    }
                    Text(
                        text = "${index + 1}. $name",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(LibreSpacing.xs),
                    )
                }
            }
        }
    }
}
