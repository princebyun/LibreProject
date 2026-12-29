package com.libreproject.feature.suite.impress

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.SlideshowColorTokens
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.PresentationLaserPoint
import com.libreproject.core.model.PresentationStrokePoint
import com.libreproject.feature.suite.R

/** Laser pointer size on the presenter's stage; the external display scales it with the slide. */
internal const val LASER_HALO_RADIUS_DP = 16f
internal const val LASER_CORE_RADIUS_DP = 6f

/**
 * Draw-phase state for transient slideshow laser and ink strokes.
 * Reading these snapshot properties ONLY inside `Canvas { ... }` guarantees pointer drag frames
 * redraw the annotation overlay without recomposing [ImpressSlideshowOverlay] or the ViewModel tree.
 */
@Stable
internal class SlideshowLiveAnnotationState {
    var laserPoint by mutableStateOf<PresentationLaserPoint?>(null)
    val draftPoints = mutableStateListOf<PresentationStrokePoint>()

    fun clear() {
        laserPoint = null
        draftPoints.clear()
    }
}

@Composable
internal fun InteractiveSlideStage(
    documentTitle: String,
    slideNumber: Int,
    totalSlides: Int,
    slideName: String,
    isLaserActive: Boolean,
    isInkActive: Boolean,
    activeInkColorHex: String,
    strokes: List<PresentationInkStroke>,
    liveAnnotations: SlideshowLiveAnnotationState,
    slideImage: ImageBitmap?,
    aspectRatio: Float,
    onStageWidthChanged: (Int) -> Unit,
    onStep: (Int) -> Unit,
    onLiveAnnotationChanged: () -> Unit,
    onFinishStroke: (List<PresentationStrokePoint>) -> Unit,
    /** `false` where the slide fills the screen: no rounded corners or border around it. */
    isFramed: Boolean = true,
    /** Taken by a tap instead of changing the slide; swipes still do. */
    onTap: (() -> Unit)? = null,
) {
    val tapLabel = stringResource(R.string.suite_slideshow_show_controls)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestIsLaser by rememberUpdatedState(isLaserActive)
    val latestIsInk by rememberUpdatedState(isInkActive)
    val latestOnStep by rememberUpdatedState(onStep)
    val latestOnFinishStroke by rememberUpdatedState(onFinishStroke)
    val latestOnLiveChanged by rememberUpdatedState(onLiveAnnotationChanged)

    Surface(
        shape = if (isFramed) RoundedCornerShape(12.dp) else RectangleShape,
        color = SlideshowColorTokens.Stage,
        border = if (isFramed) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        // Largest slide-shaped box that fits: letterboxed rather than cropped or overflowing.
        modifier = Modifier
            .aspectRatio(aspectRatio)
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

            // Laser pointer + real-time stylus/touch ink annotation canvas (draw-phase only)
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics {
                        if (onTap != null) {
                            onClick(label = tapLabel) {
                                onTap()
                                true
                            }
                        }
                    }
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
                                        val tap = latestOnTap
                                        if (!moved && tap != null) {
                                            tap()
                                            break
                                        }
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
                                liveAnnotations.laserPoint = PresentationLaserPoint(startPt.normX, startPt.normY)
                                latestOnLiveChanged()
                                try {
                                    drag(down.id) { change ->
                                        change.consume()
                                        val pt = toNormalized(change.position)
                                        liveAnnotations.laserPoint = PresentationLaserPoint(pt.normX, pt.normY)
                                        latestOnLiveChanged()
                                    }
                                } finally {
                                    // Also when the gesture is cancelled, or the dot would stay on the slide.
                                    liveAnnotations.laserPoint = null
                                    latestOnLiveChanged()
                                }
                            } else if (latestIsInk) {
                                liveAnnotations.draftPoints.clear()
                                liveAnnotations.draftPoints.add(toNormalized(down.position))
                                latestOnLiveChanged()
                                try {
                                    drag(down.id) { change ->
                                        change.consume()
                                        liveAnnotations.draftPoints.add(toNormalized(change.position))
                                        latestOnLiveChanged()
                                    }
                                } finally {
                                    // A cancelled gesture keeps what was drawn so far instead of leaving a
                                    // half stroke stuck in the live draft layer.
                                    val finished = liveAnnotations.draftPoints.toList()
                                    liveAnnotations.draftPoints.clear()
                                    latestOnLiveChanged()
                                    latestOnFinishStroke(finished)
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
                val draftPoints = liveAnnotations.draftPoints
                if (draftPoints.size >= 2) {
                    drawInkList(draftPoints, activeInkColorHex, 3f)
                }

                val activeLaser = if (isLaserActive) liveAnnotations.laserPoint else null
                if (activeLaser != null) {
                    val cx = activeLaser.normX * size.width
                    val cy = activeLaser.normY * size.height
                    drawCircle(color = SlideshowColorTokens.LaserHalo, radius = LASER_HALO_RADIUS_DP.dp.toPx(), center = Offset(cx, cy))
                    drawCircle(color = SlideshowColorTokens.Laser, radius = LASER_CORE_RADIUS_DP.dp.toPx(), center = Offset(cx, cy))
                    drawCircle(color = SlideshowColorTokens.OnStage, radius = 2.dp.toPx(), center = Offset(cx, cy))
                }
            }
        }
    }
}

/** Next slide and speaker notes, beside the slide or ([isStacked], on a phone) below it. */
@Composable
internal fun PresenterConsole(
    nextSlide: DocumentPart?,
    /** Counts the slides of the show, like the slide buttons: hidden ones have no number. */
    nextSlideNumber: Int,
    nextImage: ImageBitmap?,
    aspectRatio: Float,
    isStacked: Boolean,
    speakerNotes: String,
    isReadOnly: Boolean,
    onUpdateSpeakerNotes: (String) -> Unit,
    onEditDocumentNotes: () -> Unit,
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
                val preview: @Composable (Modifier) -> Unit = { previewModifier ->
                    if (nextImage != null) {
                        Image(
                            bitmap = nextImage,
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = previewModifier.aspectRatio(aspectRatio),
                        )
                    }
                }
                val label: @Composable () -> Unit = {
                    Text(
                        text = nextSlide?.let { "#$nextSlideNumber · ${it.name}" }
                            ?: stringResource(R.string.suite_slideshow_last_slide),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                val frame = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(6.dp))
                    .padding(LibreSpacing.sm)
                if (isStacked) {
                    Row(
                        modifier = frame,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                    ) {
                        preview(Modifier.width(120.dp))
                        label()
                    }
                } else {
                    Column(modifier = frame, verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs)) {
                        preview(Modifier.fillMaxWidth())
                        label()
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
                Text(
                    text = stringResource(R.string.suite_slideshow_notes_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!isReadOnly) {
                    OutlinedButton(
                        onClick = onEditDocumentNotes,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(R.string.suite_slideshow_edit_notes_in_doc))
                    }
                }
            }
        }
    }
}
