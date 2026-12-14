package com.libreproject.feature.suite.impress

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.SlideshowColorTokens
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.PresentationLaserPoint
import com.libreproject.core.model.PresentationStrokePoint
import com.libreproject.feature.suite.R

@Composable
internal fun InteractiveSlideStage(
    documentTitle: String,
    slideNumber: Int,
    totalSlides: Int,
    slideName: String,
    isLaserActive: Boolean,
    laserPoint: PresentationLaserPoint?,
    isInkActive: Boolean,
    activeInkColorHex: String,
    strokes: List<PresentationInkStroke>,
    liveDraftPoints: MutableList<PresentationStrokePoint>,
    slideImage: ImageBitmap?,
    aspectRatio: Float,
    onStageWidthChanged: (Int) -> Unit,
    onStep: (Int) -> Unit,
    onLaserMove: (PresentationLaserPoint?) -> Unit,
    onFinishStroke: (List<PresentationStrokePoint>) -> Unit,
) {
    val latestIsLaser by rememberUpdatedState(isLaserActive)
    val latestIsInk by rememberUpdatedState(isInkActive)
    val latestOnStep by rememberUpdatedState(onStep)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SlideshowColorTokens.Stage,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        // Largest slide-shaped box that fits: letterboxed rather than cropped or overflowing.
        modifier = Modifier
            .aspectRatio(aspectRatio.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f))
            .onSizeChanged { onStageWidthChanged(it.width) },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (slideImage != null) {
                Image(
                    bitmap = slideImage,
                    contentDescription = slideName.ifBlank { stringResource(R.string.suite_impress_slide_fallback, slideNumber) },
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
            } else Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(LibreSpacing.lg),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = slideName.ifBlank { stringResource(R.string.suite_impress_slide_fallback, slideNumber) },
                    style = MaterialTheme.typography.headlineMedium,
                    color = SlideshowColorTokens.OnStage,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "$documentTitle · $slideNumber / $totalSlides",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SlideshowColorTokens.OnStageMuted,
                    modifier = Modifier.padding(top = LibreSpacing.sm),
                )
            }

            // Laser pointer + real-time stylus/touch ink annotation canvas
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!latestIsLaser && !latestIsInk) {
                                // Plain presenting: swipe or tap to change slides.
                                var moved = false
                                var last = down.position
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    last = change.position
                                    if (!moved && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                        moved = true
                                    }
                                    if (!change.pressed) {
                                        val step = SlideGestureMath.stageGestureStep(
                                            moved = moved,
                                            totalDx = last.x - down.position.x,
                                            totalDy = last.y - down.position.y,
                                            upX = last.x,
                                            stageWidthPx = size.width,
                                            swipeThresholdPx = 48.dp.toPx(),
                                        )
                                        if (step != 0) latestOnStep(step)
                                        break
                                    }
                                }
                                return@awaitEachGesture
                            }
                            down.consume()

                            fun toNormalized(pos: Offset): PresentationStrokePoint {
                                val nx = (pos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (pos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                return PresentationStrokePoint(nx, ny)
                            }

                            if (latestIsLaser) {
                                val startPt = toNormalized(down.position)
                                onLaserMove(PresentationLaserPoint(startPt.normX, startPt.normY))
                                try {
                                    drag(down.id) { change ->
                                        change.consume()
                                        val pt = toNormalized(change.position)
                                        onLaserMove(PresentationLaserPoint(pt.normX, pt.normY))
                                    }
                                } finally {
                                    // Also when the gesture is cancelled, or the dot would stay on the slide.
                                    onLaserMove(null)
                                }
                            } else if (latestIsInk) {
                                liveDraftPoints.clear()
                                liveDraftPoints.add(toNormalized(down.position))
                                try {
                                    drag(down.id) { change ->
                                        change.consume()
                                        liveDraftPoints.add(toNormalized(change.position))
                                    }
                                } finally {
                                    // A cancelled gesture keeps what was drawn so far instead of leaving a
                                    // half stroke stuck in the live draft layer.
                                    val finished = liveDraftPoints.toList()
                                    liveDraftPoints.clear()
                                    onFinishStroke(finished)
                                }
                            }
                        }
                    },
            ) {
                fun drawInkList(points: List<PresentationStrokePoint>, colorHex: String, widthDp: Float) {
                    if (points.size < 2) return
                    val path = Path().apply {
                        moveTo(points[0].normX * size.width, points[0].normY * size.height)
                        for (i in 1 until points.size) {
                            lineTo(points[i].normX * size.width, points[i].normY * size.height)
                        }
                    }
                    drawPath(
                        path = path,
                        color = parseSlideshowColor(colorHex),
                        style = Stroke(
                            width = widthDp.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                }

                strokes.forEach { stroke ->
                    drawInkList(stroke.points, stroke.colorHex, stroke.strokeWidthDp)
                }
                if (liveDraftPoints.size >= 2) {
                    drawInkList(liveDraftPoints, activeInkColorHex, 3f)
                }

                if (isLaserActive && laserPoint != null) {
                    val cx = laserPoint.normX * size.width
                    val cy = laserPoint.normY * size.height
                    drawCircle(color = SlideshowColorTokens.LaserHalo, radius = 16.dp.toPx(), center = Offset(cx, cy))
                    drawCircle(color = SlideshowColorTokens.Laser, radius = 6.dp.toPx(), center = Offset(cx, cy))
                    drawCircle(color = SlideshowColorTokens.OnStage, radius = 2.dp.toPx(), center = Offset(cx, cy))
                }
            }
        }
    }
}

@Composable
internal fun PresenterConsoleSideColumn(
    nextSlide: DocumentPart?,
    nextImage: ImageBitmap?,
    aspectRatio: Float,
    speakerNotes: String,
    onUpdateSpeakerNotes: (String) -> Unit,
    onNotesFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(LibreSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                Text(
                    text = stringResource(R.string.suite_slideshow_next_preview),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(6.dp))
                        .padding(LibreSpacing.sm),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs)) {
                        if (nextImage != null) {
                            Image(
                                bitmap = nextImage,
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(aspectRatio.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)),
                            )
                        }
                        Text(
                            text = nextSlide?.let { "#${it.index + 1} · ${it.name}" }
                                ?: stringResource(R.string.suite_slideshow_last_slide),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }

        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(LibreSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                Text(
                    text = stringResource(R.string.suite_slideshow_speaker_notes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = speakerNotes,
                    onValueChange = onUpdateSpeakerNotes,
                    placeholder = { Text(stringResource(R.string.suite_slideshow_speaker_notes_hint)) },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { onNotesFocusChanged(it.isFocused) },
                )
            }
        }
    }
}
