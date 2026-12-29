package com.libreproject.feature.suite.impress

import android.os.SystemClock
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.designsystem.SlideshowColorTokens
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.SlideshowState
import com.libreproject.feature.suite.R
import kotlinx.coroutines.delay

/**
 * Fullscreen Impress slideshow with a presenter console: the slide, laser pointer and ink go to an
 * external display ([ExternalSlideOutput]) while this device also shows notes, timer and next slide.
 *
 * Ink and notes belong to a slide's [DocumentPart.hash], so they stay with it when slides are moved.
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
    /** How many seconds passed since the last call. */
    onTickTimer: (Long) -> Unit,
    onToggleLaser: () -> Unit,
    onToggleInk: () -> Unit,
    onSelectInkColor: (String) -> Unit,
    onAppendInkStroke: (slideHash: String, PresentationInkStroke) -> Unit,
    onClearInk: (slideHash: String) -> Unit,
    onUpdateSpeakerNotes: (slideHash: String, String) -> Unit,
    onExternalDisplayChanged: (String?) -> Unit,
    onExitSlideshow: () -> Unit,
    onToggleCover: () -> Unit,
    onTogglePicker: () -> Unit,
    modifier: Modifier = Modifier,
    isReadOnly: Boolean = false,
    onEditDocumentNotes: (partIndex: Int) -> Unit = {},
    /** Width / height of a slide. */
    slideAspectRatio: Float = 16f / 9f,
    /** Renders a slide (by part index) about `widthPx` wide; null shows the text placeholder. */
    loadSlideImage: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = { _, _ -> null },
) {
    val aspectRatio = slideAspectRatio.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)
    val visibleSlides = remember(parts) { parts.filter { it.isVisible }.ifEmpty { parts } }
    val lastSlideIndex = visibleSlides.lastIndex.coerceAtLeast(0)
    val slideIdx = state.currentSlideIndex.coerceIn(0, lastSlideIndex)
    val currentSlide = visibleSlides.getOrNull(slideIdx)
    val nextSlide = visibleSlides.getOrNull(slideIdx + 1)
    val previousSlide = visibleSlides.getOrNull(slideIdx - 1)
    val slideHash = currentSlide?.hash.orEmpty()
    val currentStrokes = state.strokesBySlide[slideHash].orEmpty()

    // Held outside composition reads so laser/ink drag frames only invalidate Canvas draw and external monitor.
    val liveAnnotations = remember { SlideshowLiveAnnotationState() }
    LaunchedEffect(state.isLaserActive, state.isInkModeActive) {
        if (!state.isLaserActive) liveAnnotations.laserPoint = null
        if (!state.isInkModeActive) liveAnnotations.draftPoints.clear()
    }
    LaunchedEffect(slideHash) {
        liveAnnotations.clear()
    }

    var stageWidthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current.density
    val stageImages = remember { SlideImages() }
    val externalImages = remember { SlideImages() }
    val currentImage = stageImages[currentSlide]
    // Until its own picture is ready, the external display enlarges the presenter's.
    val externalImage = externalImages[currentSlide] ?: currentImage
    // While a slide further away is being rendered, the audience keeps the one before.
    val lastExternalImage = remember { mutableStateOf<ImageBitmap?>(null) }
    SideEffect { if (externalImage != null) lastExternalImage.value = externalImage }

    val externalOutput = rememberExternalSlideOutput(
        buildFrame = {
            val draftStroke = liveAnnotations.draftPoints
                .takeIf { it.size >= 2 }
                ?.let { PresentationInkStroke(points = it.toList(), colorHex = state.activeInkColorHex) }
            ExternalSlideFrame(
                slideNumber = slideIdx + 1,
                slideName = currentSlide?.name.orEmpty(),
                laserPoint = if (state.isLaserActive) liveAnnotations.laserPoint else null,
                // Ink belongs to the new slide, not to the picture still standing in for it.
                strokes = if (externalImage == null && lastExternalImage.value != null) {
                    emptyList()
                } else {
                    currentStrokes + listOfNotNull(draftStroke)
                },
                slideBitmap = (externalImage ?: lastExternalImage.value)?.asAndroidBitmap(),
                slideAspectRatio = aspectRatio,
                presenterStageWidthDp = stageWidthPx / density,
                isCovered = state.isScreenCovered,
            )
        },
        onDisplayChanged = onExternalDisplayChanged,
    )
    val externalSlideWidthPx = externalOutput.stageSize.let { size ->
        if (size == IntSize.Zero) {
            0
        } else {
            computeLetterboxedSlideBounds(size.width.toFloat(), size.height.toFloat(), aspectRatio).width.toInt()
        }
    }

    // The slide on show first, then its neighbours, so stepping is instant both ways.
    val latestLoadSlideImage by rememberUpdatedState(loadSlideImage)
    LaunchedEffect(currentSlide, nextSlide, previousSlide, stageWidthPx, externalSlideWidthPx) {
        val wanted = listOfNotNull(currentSlide, nextSlide, previousSlide)
        stageImages.keepOnly(wanted)
        externalImages.keepOnly(if (externalSlideWidthPx > 0) wanted else emptyList())
        for (slide in wanted) {
            stageImages.load(slide, stageWidthPx) { index, width -> latestLoadSlideImage(index, width) }
            externalImages.load(slide, externalSlideWidthPx) { index, width -> latestLoadSlideImage(index, width) }
        }
    }

    // Everything but a running drag, which pushes its own frames.
    LaunchedEffect(
        currentSlide,
        slideIdx,
        state.isLaserActive,
        state.activeInkColorHex,
        currentStrokes,
        externalImage,
        aspectRatio,
        stageWidthPx,
        state.isScreenCovered,
    ) {
        externalOutput.pushFrame()
    }

    SlideshowFullscreenEffect()

    val latestOnTickTimer by rememberUpdatedState(onTickTimer)
    LaunchedEffect(state.isActive, state.isTimerRunning) {
        if (!state.isActive || !state.isTimerRunning) return@LaunchedEffect
        // Measured from the start: every single delay is a little longer than asked for.
        val startedAt = SystemClock.elapsedRealtime()
        var countedSeconds = 0L
        while (true) {
            delay(1_000L - (SystemClock.elapsedRealtime() - startedAt) % 1_000L)
            val passedSeconds = (SystemClock.elapsedRealtime() - startedAt) / 1_000L
            if (passedSeconds > countedSeconds) latestOnTickTimer(passedSeconds - countedSeconds)
            countedSeconds = passedSeconds
        }
    }

    val overlayFocusRequester = remember { FocusRequester() }
    var isNotesFocused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching { overlayFocusRequester.requestFocus() }
    }

    val pickerThumbnails = remember { SlideThumbnailCache() }

    val onStep: (Int) -> Unit = { step ->
        val target = SlideGestureMath.steppedIndex(slideIdx, step, lastSlideIndex)
        when {
            // The first press only brings back what was on show.
            state.isScreenCovered -> onToggleCover()
            target != slideIdx -> onGoToSlide(target)
        }
    }

    // Without a second screen the audience looks at this one: the slide alone, until the presenter asks for more.
    var prefersSlideOnly by rememberSaveable { mutableStateOf(true) }
    val isSlideOnly = prefersSlideOnly && state.externalDisplayName == null && !state.isSlidePickerOpen
    var areControlsShown by remember { mutableStateOf(false) }
    // The stage takes every touch for the laser or the pen: the way to switch them off has to stay.
    val isToolActive = state.isLaserActive || state.isInkModeActive
    val controlsTimeoutMs = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = CONTROLS_TIMEOUT_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
    ) ?: CONTROLS_TIMEOUT_MS
    LaunchedEffect(areControlsShown, isToolActive, state, controlsTimeoutMs) {
        if (areControlsShown && !isToolActive) {
            delay(controlsTimeoutMs)
            areControlsShown = false
        }
    }

    val stage: @Composable () -> Unit = {
        if (state.isScreenCovered) {
            CoveredStage(aspectRatio, onUncover = onToggleCover)
        } else InteractiveSlideStage(
            documentTitle = documentTitle,
            slideNumber = slideIdx + 1,
            totalSlides = visibleSlides.size.coerceAtLeast(1),
            slideName = currentSlide?.name.orEmpty(),
            isLaserActive = state.isLaserActive,
            isInkActive = state.isInkModeActive,
            activeInkColorHex = state.activeInkColorHex,
            strokes = currentStrokes,
            liveAnnotations = liveAnnotations,
            slideImage = currentImage,
            aspectRatio = aspectRatio,
            onStageWidthChanged = { stageWidthPx = it },
            onStep = onStep,
            onLiveAnnotationChanged = externalOutput::pushFrame,
            onFinishStroke = { points ->
                if (points.size >= 2) {
                    onAppendInkStroke(slideHash, PresentationInkStroke(points, state.activeInkColorHex))
                }
            },
            isFramed = !isSlideOnly,
            onTap = if (isSlideOnly) ({ areControlsShown = !areControlsShown }) else null,
        )
    }
    val console: @Composable (Modifier) -> Unit = { consoleModifier ->
        PresenterConsole(
            nextSlide = nextSlide,
            nextSlideNumber = slideIdx + 2,
            nextImage = stageImages[nextSlide],
            aspectRatio = aspectRatio,
            isStacked = !isExpanded,
            speakerNotes = state.notesOf(slideHash),
            isReadOnly = isReadOnly,
            onUpdateSpeakerNotes = { onUpdateSpeakerNotes(slideHash, it) },
            onEditDocumentNotes = { currentSlide?.let { onEditDocumentNotes(it.index) } },
            onNotesFocusChanged = { isNotesFocused = it },
            modifier = consoleModifier.verticalScroll(rememberScrollState()),
        )
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .focusRequester(overlayFocusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val action = SlideGestureMath.remoteKeyAction(keyEvent.nativeKeyEvent.keyCode, isNotesFocused)
                    ?: return@onPreviewKeyEvent false
                // Holding a clicker button down is still one press.
                if (keyEvent.nativeKeyEvent.repeatCount == 0) {
                    when (action) {
                        SlideshowRemoteAction.NEXT_SLIDE -> onStep(1)
                        SlideshowRemoteAction.PREVIOUS_SLIDE -> onStep(-1)
                        SlideshowRemoteAction.EXIT_SLIDESHOW ->
                            if (state.isSlidePickerOpen) onTogglePicker() else onExitSlideshow()
                        SlideshowRemoteAction.TOGGLE_COVER -> onToggleCover()
                    }
                }
                true
            },
        color = if (isSlideOnly) Color.Black else MaterialTheme.colorScheme.surface,
    ) {
        val topBar: @Composable () -> Unit = {
            SlideshowTopBar(
                state = state,
                onToggleTimer = onToggleTimer,
                onResetTimer = onResetTimer,
                onExitSlideshow = onExitSlideshow,
                isSlideOnly = isSlideOnly,
                onToggleSlideOnly = { prefersSlideOnly = !isSlideOnly }
                    .takeIf { state.externalDisplayName == null && !state.isSlidePickerOpen },
            )
        }
        val bottomBar: @Composable () -> Unit = {
            SlideshowBottomBar(
                state = state,
                slideIndex = slideIdx,
                slideCount = visibleSlides.size,
                canClearInk = currentStrokes.isNotEmpty(),
                onToggleLaser = onToggleLaser,
                onToggleInk = onToggleInk,
                onSelectInkColor = onSelectInkColor,
                onClearInk = { onClearInk(slideHash) },
                onToggleCover = onToggleCover,
                onTogglePicker = onTogglePicker,
                onStep = onStep,
            )
        }
        if (isSlideOnly) {
            Box(
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.Center,
            ) {
                stage()
                if (areControlsShown || isToolActive) {
                    Box(modifier = Modifier.align(Alignment.TopCenter)) { topBar() }
                    Box(modifier = Modifier.align(Alignment.BottomCenter)) { bottomBar() }
                }
            }
            return@Surface
        }
        // Fullscreen over the status/navigation bars and any cutout: controls stay reachable.
        Column(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            topBar()
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(if (isExpanded) LibreSpacing.md else LibreSpacing.sm),
            ) {
                if (state.isSlidePickerOpen) {
                    SlideJumpGrid(
                        slides = visibleSlides,
                        currentIndex = slideIdx,
                        aspectRatio = aspectRatio,
                        thumbnails = pickerThumbnails,
                        loadSlideImage = loadSlideImage,
                        onPick = onGoToSlide,
                    )
                } else if (isExpanded) {
                    Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.md)) {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            stage()
                        }
                        console(Modifier.width(300.dp).fillMaxHeight())
                    }
                } else {
                    val stageHeight = SlideGestureMath
                        .stackedStageHeight(maxWidth.value, maxHeight.value, aspectRatio)
                        .dp
                    Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm)) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(stageHeight),
                            contentAlignment = Alignment.Center,
                        ) {
                            stage()
                        }
                        console(Modifier.fillMaxWidth().weight(1f))
                    }
                }
            }
            HorizontalDivider()
            bottomBar()
        }
    }
}

/** How long the controls stay over a slide shown alone. */
private const val CONTROLS_TIMEOUT_MS = 4_000L

/** Stands where the slide was while the audience sees black. */
@Composable
private fun CoveredStage(aspectRatio: Float, onUncover: () -> Unit) {
    Surface(
        onClick = onUncover,
        shape = RoundedCornerShape(12.dp),
        color = Color.Black,
        contentColor = SlideshowColorTokens.OnStageMuted,
        modifier = Modifier.aspectRatio(aspectRatio),
    ) {
        Box(contentAlignment = Alignment.BottomCenter) {
            Text(
                text = stringResource(R.string.suite_slideshow_covered),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(LibreSpacing.md),
            )
        }
    }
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
                documentNotesBySlide = mapOf("s0" to "Emphasize dual-screen HDMI presenter console."),
                externalDisplayName = "HDMI-1 4K Display",
            ),
            isExpanded = true,
            onGoToSlide = {},
            onToggleTimer = {},
            onResetTimer = {},
            onTickTimer = {},
            onToggleLaser = {},
            onToggleInk = {},
            onSelectInkColor = {},
            onAppendInkStroke = { _, _ -> },
            onClearInk = {},
            onUpdateSpeakerNotes = { _, _ -> },
            onExternalDisplayChanged = {},
            onExitSlideshow = {},
            onToggleCover = {},
            onTogglePicker = {},
        )
    }
}
