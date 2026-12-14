package com.libreproject.feature.suite.impress

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.View
import android.view.WindowInsets as PlatformWindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.PresentationLaserPoint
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
    isReadOnly: Boolean = false,
    onEditDocumentNotes: (Int) -> Unit = {},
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
    val latestOnAppendStroke by rememberUpdatedState(onAppendInkStroke)
    val latestOnExternalDisplayChanged by rememberUpdatedState(onExternalDisplayChanged)
    val latestDocumentTitle by rememberUpdatedState(documentTitle)
    val latestSlideNumber by rememberUpdatedState(slideIdx + 1)
    val latestTotalSlides by rememberUpdatedState(visibleSlides.size.coerceAtLeast(1))
    val latestSlideName by rememberUpdatedState(currentSlide?.name.orEmpty())
    val latestCurrentStrokes by rememberUpdatedState(currentStrokes)
    val latestAspectRatio by rememberUpdatedState(slideAspectRatio)

    // Held outside composition reads so laser/ink drag frames only invalidate Canvas draw and external monitor.
    val liveAnnotations = remember { SlideshowLiveAnnotationState() }
    LaunchedEffect(state.isLaserActive, state.isInkModeActive, currentSlideKey) {
        if (!state.isLaserActive) liveAnnotations.laserPoint = null
        if (!state.isInkModeActive) liveAnnotations.draftPoints.clear()
    }
    LaunchedEffect(currentSlideKey) {
        liveAnnotations.clear()
    }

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
    val latestOnExitSlideshow by rememberUpdatedState(onExitSlideshow)
    val onStageStep: (Int) -> Unit = { step ->
        val target = SlideGestureMath.steppedIndex(latestSlideIdx, step, lastSlideIndex)
        if (target != latestSlideIdx) latestOnGoToSlide(target)
    }

    // Keep the presenter screen awake and enter immersive fullscreen (system bars hidden with swipe reveal).
    DisposableEffect(context) {
        val window = context.findActivity()?.window
        val hadKeepScreenOn = window != null &&
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        if (window != null && !hadKeepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        var previousLegacyVisibility: Int? = null
        var previousBarsBehavior: Int? = null
        if (window != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val controller = window.insetsController
                if (controller != null) {
                    previousBarsBehavior = controller.systemBarsBehavior
                    controller.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(PlatformWindowInsets.Type.systemBars())
                }
            } else {
                @Suppress("DEPRECATION")
                val decor = window.decorView
                @Suppress("DEPRECATION")
                run {
                    previousLegacyVisibility = decor.systemUiVisibility
                    decor.systemUiVisibility = decor.systemUiVisibility or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                        View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                }
            }
        }
        onDispose {
            if (window != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val controller = window.insetsController
                    if (controller != null) {
                        previousBarsBehavior?.let { controller.systemBarsBehavior = it }
                        controller.show(PlatformWindowInsets.Type.systemBars())
                    }
                } else {
                    @Suppress("DEPRECATION")
                    previousLegacyVisibility?.let { window.decorView.systemUiVisibility = it }
                }
                if (!hadKeepScreenOn) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }

    val overlayFocusRequester = remember { FocusRequester() }
    var isNotesFocused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching { overlayFocusRequester.requestFocus() }
    }

    // 1-second presentation timer loop
    LaunchedEffect(state.isActive, state.isTimerRunning) {
        if (!state.isActive || !state.isTimerRunning) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            onTickTimer()
        }
    }

    val latestCurrentImage by rememberUpdatedState(currentImage)

    fun buildExternalFrame(): ExternalSlideFrame {
        val draftPoints = liveAnnotations.draftPoints
        val draftStroke = if (draftPoints.size >= 2) {
            PresentationInkStroke(
                points = draftPoints.toList(),
                colorHex = latestState.activeInkColorHex,
            )
        } else {
            null
        }
        val baseStrokes = latestCurrentStrokes
        return ExternalSlideFrame(
            documentTitle = latestDocumentTitle,
            slideNumber = latestSlideNumber,
            totalSlides = latestTotalSlides,
            slideName = latestSlideName,
            laserPoint = if (latestState.isLaserActive) liveAnnotations.laserPoint ?: latestState.laserPoint else null,
            strokes = if (draftStroke != null) baseStrokes + draftStroke else baseStrokes,
            slideBitmap = latestCurrentImage?.asAndroidBitmap(),
            slideAspectRatio = latestAspectRatio,
        )
    }

    // Bind Android DisplayManager + Presentation API for external monitor dual-screen output
    val externalPresentationHolder = remember { arrayOfNulls<ExternalSlidePresentation>(1) }
    var externalPresentationGeneration by remember { mutableIntStateOf(0) }
    fun pushExternalFrameNow() {
        externalPresentationHolder[0]?.updateFrame(buildExternalFrame())
    }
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
                        ExternalSlidePresentation(context, externalDisplay).also { presentation ->
                            // Push the live frame right away so mid-slideshow HDMI hot-plug renders immediately.
                            presentation.updateFrame(buildExternalFrame())
                            presentation.show()
                        }
                    }.getOrNull()
                    externalPresentationHolder[0] = created
                    externalPresentationGeneration += 1
                }
                latestOnExternalDisplayChanged(externalDisplay.name)
            } else {
                active?.dismiss()
                externalPresentationHolder[0] = null
                externalPresentationGeneration += 1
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

    // Push non-transient slide/strokes/image changes to the external monitor (live drag updates push imperatively).
    LaunchedEffect(
        externalPresentationGeneration,
        documentTitle,
        currentSlide?.name,
        slideIdx,
        visibleSlides.size,
        state.isLaserActive,
        state.activeInkColorHex,
        currentStrokes,
        currentImage,
        slideAspectRatio,
    ) {
        pushExternalFrameNow()
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .focusRequester(overlayFocusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (SlideGestureMath.remoteKeyAction(keyEvent.nativeKeyEvent.keyCode, isNotesFocused)) {
                    SlideshowRemoteAction.NEXT_SLIDE -> {
                        onStageStep(1)
                        true
                    }
                    SlideshowRemoteAction.PREVIOUS_SLIDE -> {
                        onStageStep(-1)
                        true
                    }
                    SlideshowRemoteAction.EXIT_SLIDESHOW -> {
                        latestOnExitSlideshow()
                        true
                    }
                    null -> false
                }
            },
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
                            fallbackLaserPoint = state.laserPoint,
                            isInkActive = state.isInkModeActive,
                            activeInkColorHex = state.activeInkColorHex,
                            strokes = currentStrokes,
                            liveAnnotations = liveAnnotations,
                            slideImage = currentImage,
                            aspectRatio = slideAspectRatio,
                            onStageWidthChanged = { stageWidthPx = it },
                            onStep = onStageStep,
                            onLiveAnnotationChanged = { pushExternalFrameNow() },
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
                        isReadOnly = isReadOnly,
                        onUpdateSpeakerNotes = { onUpdateSpeakerNotes(currentSlideKey, it) },
                        onEditDocumentNotes = { onEditDocumentNotes(currentSlideKey) },
                        onNotesFocusChanged = { isNotesFocused = it },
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
                            fallbackLaserPoint = state.laserPoint,
                            isInkActive = state.isInkModeActive,
                            activeInkColorHex = state.activeInkColorHex,
                            strokes = currentStrokes,
                            liveAnnotations = liveAnnotations,
                            slideImage = currentImage,
                            aspectRatio = slideAspectRatio,
                            onStageWidthChanged = { stageWidthPx = it },
                            onStep = onStageStep,
                            onLiveAnnotationChanged = { pushExternalFrameNow() },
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
                        isReadOnly = isReadOnly,
                        onUpdateSpeakerNotes = { onUpdateSpeakerNotes(currentSlideKey, it) },
                        onEditDocumentNotes = { onEditDocumentNotes(currentSlideKey) },
                        onNotesFocusChanged = { isNotesFocused = it },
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

internal fun parseSlideshowColor(hex: String): Color {
    val clean = hex.trim().removePrefix("#")
    val rgb = clean.toLongOrNull(16) ?: 0xD32F2FL
    return Color((0xFF000000L or (rgb and 0xFFFFFFL)).toInt())
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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
