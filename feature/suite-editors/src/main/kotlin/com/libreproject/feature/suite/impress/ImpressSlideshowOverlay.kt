package com.libreproject.feature.suite.impress

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PresentToAll
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.designsystem.SlideshowColorTokens
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.PresentationLaserPoint
import com.libreproject.core.model.PresentationStrokePoint
import com.libreproject.core.model.SlideshowState
import com.libreproject.feature.suite.R
import kotlinx.coroutines.delay
import java.util.Locale

private val PRESENTER_INK_COLORS = listOf("#D32F2F", "#1976D2", "#2E7D32", "#F57C00")

/** Formats elapsed slideshow seconds cleanly as `MM:SS` or `HH:MM:SS`. */
fun formatPresentationTimer(elapsedSeconds: Long): String {
    val safe = elapsedSeconds.coerceAtLeast(0L)
    val hours = safe / 3600L
    val minutes = (safe % 3600L) / 60L
    val seconds = safe % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

/**
 * Fullscreen Impress Slideshow engine & dual-screen External Display Presenter Console.
 * Uses Android [DisplayManager.DISPLAY_CATEGORY_PRESENTATION] and [Presentation] to mirror
 * the live slide, laser pointer, and stylus/touch ink annotations onto an external monitor
 * while presenting speaker notes, timer, and next-slide preview on the local device.
 */
@Composable
fun ImpressSlideshowOverlay(
    documentTitle: String,
    parts: List<DocumentPart>,
    state: SlideshowState,
    isExpanded: Boolean,
    onGoToSlide: (Int) -> Unit,
    onToggleTimer: () -> Unit,
    onResetTimer: () -> Unit,
    onTickTimer: () -> Unit,
    onToggleLaser: () -> Unit,
    onUpdateLaser: (PresentationLaserPoint?) -> Unit,
    onToggleInk: () -> Unit,
    onSelectInkColor: (String) -> Unit,
    onAppendInkStroke: (Int, PresentationInkStroke) -> Unit,
    onClearInk: (Int) -> Unit,
    onUpdateSpeakerNotes: (Int, String) -> Unit,
    onExternalDisplayChanged: (String?) -> Unit,
    onExitSlideshow: () -> Unit,
    modifier: Modifier = Modifier,
    /** Width / height of a slide. */
    slideAspectRatio: Float = 16f / 9f,
    /** Renders a slide (by part index) about `widthPx` wide; null shows the text placeholder. */
    loadSlideImage: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = { _, _ -> null },
) {
    val context = LocalContext.current
    val visibleSlides = remember(parts) { parts.filter { it.isVisible }.ifEmpty { parts } }
    val slideIdx = state.currentSlideIndex.coerceIn(0, (visibleSlides.size - 1).coerceAtLeast(0))
    val currentSlide = visibleSlides.getOrNull(slideIdx)
    val nextSlide = visibleSlides.getOrNull(slideIdx + 1)
    val currentSlideKey = currentSlide?.index ?: slideIdx
    val currentStrokes = state.strokesBySlide[currentSlideKey].orEmpty()
    val currentNotes = state.speakerNotesBySlide[currentSlideKey].orEmpty()

    val latestState by rememberUpdatedState(state)
    val latestSlideKey by rememberUpdatedState(currentSlideKey)
    val latestOnUpdateLaser by rememberUpdatedState(onUpdateLaser)
    val latestOnAppendStroke by rememberUpdatedState(onAppendInkStroke)
    val latestOnExternalDisplayChanged by rememberUpdatedState(onExternalDisplayChanged)

    val liveDraftPoints = remember { mutableStateListOf<PresentationStrokePoint>() }

    // Rendered slides, by part and size; the next slide is rendered ahead so stepping is instant.
    var stageWidthPx by remember { mutableIntStateOf(0) }
    val slideImages = remember { mutableStateMapOf<String, ImageBitmap>() }
    val latestLoadSlideImage by rememberUpdatedState(loadSlideImage)
    fun imageKey(part: DocumentPart, widthPx: Int) = "${part.index}_${part.hash}_$widthPx"
    LaunchedEffect(currentSlide, nextSlide, stageWidthPx) {
        if (stageWidthPx <= 0) return@LaunchedEffect
        val wanted = listOfNotNull(currentSlide, nextSlide)
        val wantedKeys = wanted.map { imageKey(it, stageWidthPx) }.toSet()
        slideImages.keys.retainAll(wantedKeys)
        for (part in wanted) {
            val key = imageKey(part, stageWidthPx)
            if (key in slideImages) continue
            latestLoadSlideImage(part.index, stageWidthPx)?.let { slideImages[key] = it }
        }
    }
    val currentImage = currentSlide?.let { slideImages[imageKey(it, stageWidthPx)] }
    val nextImage = nextSlide?.let { slideImages[imageKey(it, stageWidthPx)] }
    val lastSlideIndex = visibleSlides.lastIndex.coerceAtLeast(0)
    val latestSlideIdx by rememberUpdatedState(slideIdx)
    val latestOnGoToSlide by rememberUpdatedState(onGoToSlide)
    val onStageStep: (Int) -> Unit = { step ->
        val target = SlideGestureMath.steppedIndex(latestSlideIdx, step, lastSlideIndex)
        if (target != latestSlideIdx) latestOnGoToSlide(target)
    }

    // 1-second presentation timer loop
    LaunchedEffect(state.isActive, state.isTimerRunning) {
        if (!state.isActive || !state.isTimerRunning) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            onTickTimer()
        }
    }

    // Bind Android DisplayManager + Presentation API for external monitor dual-screen output
    val externalPresentationHolder = remember { arrayOfNulls<ExternalSlidePresentation>(1) }
    DisposableEffect(context) {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        fun syncPresentationDisplay() {
            val externalDisplay = displayManager
                ?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                ?.firstOrNull()
            val active = externalPresentationHolder[0]
            if (externalDisplay != null) {
                if (active == null || active.display.displayId != externalDisplay.displayId) {
                    active?.dismiss()
                    val created = runCatching {
                        ExternalSlidePresentation(context, externalDisplay).also { it.show() }
                    }.getOrNull()
                    externalPresentationHolder[0] = created
                }
                latestOnExternalDisplayChanged(externalDisplay.name)
            } else {
                active?.dismiss()
                externalPresentationHolder[0] = null
                latestOnExternalDisplayChanged(null)
            }
        }

        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = syncPresentationDisplay()
            override fun onDisplayRemoved(displayId: Int) = syncPresentationDisplay()
            override fun onDisplayChanged(displayId: Int) = syncPresentationDisplay()
        }
        syncPresentationDisplay()
        displayManager?.registerDisplayListener(listener, null)

        onDispose {
            displayManager?.unregisterDisplayListener(listener)
            externalPresentationHolder[0]?.dismiss()
            externalPresentationHolder[0] = null
            latestOnExternalDisplayChanged(null)
        }
    }

    // Push live slide, laser, and ink state to the external monitor Presentation view
    LaunchedEffect(
        documentTitle,
        currentSlide?.name,
        slideIdx,
        visibleSlides.size,
        state.laserPoint,
        currentStrokes,
        liveDraftPoints.size,
        currentImage,
    ) {
        val draftStroke = if (liveDraftPoints.size >= 2) {
            PresentationInkStroke(
                points = liveDraftPoints.toList(),
                colorHex = state.activeInkColorHex,
            )
        } else {
            null
        }
        externalPresentationHolder[0]?.updateFrame(
            ExternalSlideFrame(
                documentTitle = documentTitle,
                slideNumber = slideIdx + 1,
                totalSlides = visibleSlides.size.coerceAtLeast(1),
                slideName = currentSlide?.name.orEmpty(),
                laserPoint = if (state.isLaserActive) state.laserPoint else null,
                strokes = if (draftStroke != null) currentStrokes + draftStroke else currentStrokes,
                slideBitmap = currentImage?.asAndroidBitmap(),
            ),
        )
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        // Fullscreen over the status/navigation bars and any cutout: controls stay reachable.
        Column(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // Presenter Console Top Control Bar
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PresentToAll,
                        contentDescription = null,
                        tint = if (state.externalDisplayName != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Text(
                        text = state.externalDisplayName?.let {
                            stringResource(R.string.suite_slideshow_external_connected, it)
                        } ?: stringResource(R.string.suite_slideshow_local_mode),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatPresentationTimer(state.elapsedSeconds),
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    IconButton(onClick = onToggleTimer) {
                        Icon(
                            imageVector = if (state.isTimerRunning) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                            contentDescription = stringResource(R.string.suite_slideshow_timer_toggle),
                        )
                    }
                    IconButton(onClick = onResetTimer) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.suite_slideshow_timer_reset),
                        )
                    }
                    IconButton(onClick = onExitSlideshow) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.suite_slideshow_exit),
                        )
                    }
                }
            }

            // Stage + Presenter Console Content
            if (isExpanded) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(LibreSpacing.md),
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.md),
                ) {
                    Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        InteractiveSlideStage(
                            documentTitle = documentTitle,
                            slideNumber = slideIdx + 1,
                            totalSlides = visibleSlides.size.coerceAtLeast(1),
                            slideName = currentSlide?.name.orEmpty(),
                            isLaserActive = state.isLaserActive,
                            laserPoint = state.laserPoint,
                            isInkActive = state.isInkModeActive,
                            activeInkColorHex = state.activeInkColorHex,
                            strokes = currentStrokes,
                            liveDraftPoints = liveDraftPoints,
                            slideImage = currentImage,
                            aspectRatio = slideAspectRatio,
                            onStageWidthChanged = { stageWidthPx = it },
                            onStep = onStageStep,
                            onLaserMove = { pt -> latestOnUpdateLaser(pt) },
                            onFinishStroke = { pts ->
                                if (pts.size >= 2) {
                                    latestOnAppendStroke(
                                        latestSlideKey,
                                        PresentationInkStroke(pts, latestState.activeInkColorHex),
                                    )
                                }
                            },
                        )
                    }
                    PresenterConsoleSideColumn(
                        nextSlide = nextSlide,
                        nextImage = nextImage,
                        aspectRatio = slideAspectRatio,
                        speakerNotes = currentNotes,
                        onUpdateSpeakerNotes = { onUpdateSpeakerNotes(currentSlideKey, it) },
                        modifier = Modifier
                            .width(300.dp)
                            .fillMaxHeight(),
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(LibreSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        InteractiveSlideStage(
                            documentTitle = documentTitle,
                            slideNumber = slideIdx + 1,
                            totalSlides = visibleSlides.size.coerceAtLeast(1),
                            slideName = currentSlide?.name.orEmpty(),
                            isLaserActive = state.isLaserActive,
                            laserPoint = state.laserPoint,
                            isInkActive = state.isInkModeActive,
                            activeInkColorHex = state.activeInkColorHex,
                            strokes = currentStrokes,
                            liveDraftPoints = liveDraftPoints,
                            slideImage = currentImage,
                            aspectRatio = slideAspectRatio,
                            onStageWidthChanged = { stageWidthPx = it },
                            onStep = onStageStep,
                            onLaserMove = { pt -> latestOnUpdateLaser(pt) },
                            onFinishStroke = { pts ->
                                if (pts.size >= 2) {
                                    latestOnAppendStroke(
                                        latestSlideKey,
                                        PresentationInkStroke(pts, latestState.activeInkColorHex),
                                    )
                                }
                            },
                        )
                    }
                    PresenterConsoleSideColumn(
                        nextSlide = nextSlide,
                        nextImage = nextImage,
                        aspectRatio = slideAspectRatio,
                        speakerNotes = currentNotes,
                        onUpdateSpeakerNotes = { onUpdateSpeakerNotes(currentSlideKey, it) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Bottom Laser, Ink & Navigation Bar
            HorizontalDivider()
            Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    ) {
                        FilterChip(
                            selected = state.isLaserActive,
                            onClick = onToggleLaser,
                            leadingIcon = { Icon(Icons.Outlined.RadioButtonChecked, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text(stringResource(R.string.suite_slideshow_laser)) },
                        )
                        FilterChip(
                            selected = state.isInkModeActive,
                            onClick = onToggleInk,
                            leadingIcon = { Icon(Icons.Outlined.Create, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text(stringResource(R.string.suite_slideshow_ink)) },
                        )
                        if (state.isInkModeActive) {
                            PRESENTER_INK_COLORS.forEach { hex ->
                                val selected = hex.equals(state.activeInkColorHex, ignoreCase = true)
                                Surface(
                                    shape = CircleShape,
                                    color = parseSlideshowColor(hex),
                                    border = BorderStroke(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clickable { onSelectInkColor(hex) },
                                ) {}
                            }
                            IconButton(
                                onClick = { onClearInk(currentSlideKey) },
                                enabled = currentStrokes.isNotEmpty(),
                            ) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = stringResource(R.string.suite_slideshow_clear_ink),
                                )
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onGoToSlide((slideIdx - 1).coerceAtLeast(0)) },
                            enabled = slideIdx > 0,
                        ) {
                            Icon(Icons.Outlined.ChevronLeft, contentDescription = stringResource(R.string.suite_prev_part))
                        }
                        Text(
                            text = "${slideIdx + 1} / ${visibleSlides.size.coerceAtLeast(1)}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        IconButton(
                            onClick = { onGoToSlide((slideIdx + 1).coerceAtMost(visibleSlides.lastIndex.coerceAtLeast(0))) },
                            enabled = slideIdx < visibleSlides.lastIndex,
                        ) {
                            Icon(Icons.Outlined.ChevronRight, contentDescription = stringResource(R.string.suite_next_part))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InteractiveSlideStage(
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
private fun PresenterConsoleSideColumn(
    nextSlide: DocumentPart?,
    nextImage: ImageBitmap?,
    aspectRatio: Float,
    speakerNotes: String,
    onUpdateSpeakerNotes: (String) -> Unit,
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
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private data class ExternalSlideFrame(
    val documentTitle: String,
    val slideNumber: Int,
    val totalSlides: Int,
    val slideName: String,
    val laserPoint: PresentationLaserPoint?,
    val strokes: List<PresentationInkStroke>,
    val slideBitmap: android.graphics.Bitmap? = null,
)

/**
 * Android [Presentation] window projected onto a secondary HDMI / Miracast / USB-C display,
 * mirroring the live slide, laser pointer dot, and stylus ink annotations in real time.
 */
private class ExternalSlidePresentation(
    outerContext: Context,
    display: Display,
) : Presentation(outerContext, display) {

    private var stageView: ExternalSlideStageView? = null
    private var pendingFrame: ExternalSlideFrame? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = ExternalSlideStageView(context)
        stageView = view
        setContentView(view)
        pendingFrame?.let { view.setFrame(it) }
    }

    fun updateFrame(frame: ExternalSlideFrame) {
        pendingFrame = frame
        stageView?.setFrame(frame)
    }
}

private class ExternalSlideStageView(context: Context) : View(context) {
    private var frame: ExternalSlideFrame? = null
    private val titlePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = SlideshowColorTokens.OnStage.toArgb()
        textAlign = AndroidPaint.Align.CENTER
        textSize = 72f
    }
    private val subtitlePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = SlideshowColorTokens.SlideBorder.toArgb()
        textAlign = AndroidPaint.Align.CENTER
        textSize = 32f
    }
    private val inkPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    private val laserGlowPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = SlideshowColorTokens.LaserHaloExternal.toArgb()
        style = AndroidPaint.Style.FILL
    }
    private val bitmapPaint = AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG)
    private val slideRect = android.graphics.RectF()
    private val laserCorePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = SlideshowColorTokens.Laser.toArgb()
        style = AndroidPaint.Style.FILL
    }

    fun setFrame(next: ExternalSlideFrame) {
        frame = next
        invalidate()
    }

    override fun onDraw(canvas: AndroidCanvas) {
        super.onDraw(canvas)
        canvas.drawColor(SlideshowColorTokens.Stage.toArgb())
        val f = frame ?: return
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        val bitmap = f.slideBitmap?.takeUnless { it.isRecycled }
        if (bitmap != null) {
            // Letterboxed to the display, like a projector.
            val scale = minOf(w / bitmap.width, h / bitmap.height)
            val dw = bitmap.width * scale
            val dh = bitmap.height * scale
            slideRect.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            canvas.drawBitmap(bitmap, null, slideRect, bitmapPaint)
        } else {
            canvas.drawText(f.slideName.ifBlank { context.getString(R.string.suite_impress_slide_fallback, f.slideNumber) }, w * 0.5f, h * 0.48f, titlePaint)
            canvas.drawText("${f.documentTitle} · ${f.slideNumber} / ${f.totalSlides}", w * 0.5f, h * 0.58f, subtitlePaint)
        }

        for (stroke in f.strokes) {
            if (stroke.points.size < 2) continue
            val cleanHex = stroke.colorHex.trim().removePrefix("#")
            val rgb = cleanHex.toLongOrNull(16) ?: 0xD32F2FL
            inkPaint.color = (0xFF000000L or (rgb and 0xFFFFFFL)).toInt()
            inkPaint.strokeWidth = stroke.strokeWidthDp * 2.5f
            val path = AndroidPath().apply {
                moveTo(stroke.points[0].normX * w, stroke.points[0].normY * h)
                for (i in 1 until stroke.points.size) {
                    lineTo(stroke.points[i].normX * w, stroke.points[i].normY * h)
                }
            }
            canvas.drawPath(path, inkPaint)
        }

        f.laserPoint?.let { lp ->
            val lx = lp.normX * w
            val ly = lp.normY * h
            canvas.drawCircle(lx, ly, 26f, laserGlowPaint)
            canvas.drawCircle(lx, ly, 10f, laserCorePaint)
        }
    }
}

private fun parseSlideshowColor(hex: String): Color {
    val clean = hex.trim().removePrefix("#")
    val rgb = clean.toLongOrNull(16) ?: 0xD32F2FL
    return Color((0xFF000000L or (rgb and 0xFFFFFFL)).toInt())
}

@Preview(showBackground = true, widthDp = 920, heightDp = 540)
@Composable
private fun ImpressSlideshowOverlayPreview() {
    LibreTheme {
        ImpressSlideshowOverlay(
            documentTitle = "Q4_Roadmap.odp",
            parts = listOf(
                DocumentPart(0, "Executive Summary", "s0"),
                DocumentPart(1, "Milestone 5 Demo", "s1"),
            ),
            state = SlideshowState(
                isActive = true,
                currentSlideIndex = 0,
                elapsedSeconds = 185L,
                isLaserActive = true,
                laserPoint = PresentationLaserPoint(0.62f, 0.42f),
                speakerNotesBySlide = mapOf(0 to "Emphasize dual-screen HDMI presenter console."),
                externalDisplayName = "HDMI-1 4K Display",
            ),
            isExpanded = true,
            onGoToSlide = {},
            onToggleTimer = {},
            onResetTimer = {},
            onTickTimer = {},
            onToggleLaser = {},
            onUpdateLaser = {},
            onToggleInk = {},
            onSelectInkColor = {},
            onAppendInkStroke = { _, _ -> },
            onClearInk = {},
            onUpdateSpeakerNotes = { _, _ -> },
            onExternalDisplayChanged = {},
            onExitSlideshow = {},
        )
    }
}
