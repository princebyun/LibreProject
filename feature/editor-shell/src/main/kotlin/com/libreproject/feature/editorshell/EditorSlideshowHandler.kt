package com.libreproject.feature.editorshell

import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.SlideshowState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** The slideshow and its presenter console: slides, timer, laser pointer, ink and speaker notes. */
internal class EditorSlideshowHandler(
    host: EditorHost,
    markModified: () -> Unit,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
) : EditorDomainHandler(host, markModified) {

    fun handle(intent: EditorIntent.Slideshow) {
        when (intent) {
            EditorIntent.StartSlideshow -> startSlideshow()
            EditorIntent.StopSlideshow -> {
                updateSlideshow { it.copy(isActive = false, isTimerRunning = false, laserPoint = null) }
            }
            is EditorIntent.SlideshowGoToSlide -> slideshowGoToSlide(intent.slideIndex)
            EditorIntent.ToggleSlideshowTimer -> updateSlideshow { it.copy(isTimerRunning = !it.isTimerRunning) }
            EditorIntent.ResetSlideshowTimer -> updateSlideshow { it.copy(elapsedSeconds = 0L) }
            EditorIntent.TickSlideshowTimer -> {
                updateSlideshow { show ->
                    if (!show.isActive || !show.isTimerRunning) show else show.copy(elapsedSeconds = show.elapsedSeconds + 1L)
                }
            }
            EditorIntent.ToggleSlideshowLaser -> {
                updateSlideshow { show ->
                    val nextLaser = !show.isLaserActive
                    show.copy(
                        isLaserActive = nextLaser,
                        isInkModeActive = if (nextLaser) false else show.isInkModeActive,
                        laserPoint = if (!nextLaser) null else show.laserPoint,
                    )
                }
            }
            is EditorIntent.UpdateSlideshowLaser -> updateSlideshow { it.copy(laserPoint = intent.point) }
            EditorIntent.ToggleSlideshowInk -> {
                updateSlideshow { show ->
                    val nextInk = !show.isInkModeActive
                    show.copy(
                        isInkModeActive = nextInk,
                        isLaserActive = if (nextInk) false else show.isLaserActive,
                        laserPoint = if (nextInk) null else show.laserPoint,
                    )
                }
            }
            is EditorIntent.SelectSlideshowInkColor -> updateSlideshow { it.copy(activeInkColorHex = intent.colorHex) }
            is EditorIntent.AppendSlideshowInkStroke -> {
                updateSlideshow { show ->
                    val existing = show.strokesBySlide[intent.slideIndex].orEmpty()
                    show.copy(strokesBySlide = show.strokesBySlide + (intent.slideIndex to (existing + intent.stroke)))
                }
            }
            is EditorIntent.ClearSlideshowInk -> {
                updateSlideshow { show -> show.copy(strokesBySlide = show.strokesBySlide - intent.slideIndex) }
            }
            is EditorIntent.UpdateSpeakerNotes -> {
                updateSlideshow { show ->
                    show.copy(speakerNotesBySlide = show.speakerNotesBySlide + (intent.slideIndex to intent.notes))
                }
            }
            is EditorIntent.EditSlideNotesInDocument -> editSlideNotesInDocument(intent.partIndex)
            is EditorIntent.UpdateExternalDisplayName -> {
                updateSlideshow { it.copy(externalDisplayName = intent.displayName) }
            }
        }
    }

    private inline fun updateSlideshow(crossinline transform: (SlideshowState) -> SlideshowState) {
        uiState.update { current ->
            val impressDraw = current.impressDrawState
            current.copy(impressDrawState = impressDraw.copy(slideshow = transform(impressDraw.slideshow)))
        }
    }

    private fun startSlideshow() {
        val session = uiState.value.session ?: return
        if (uiState.value.impressDrawState.viewMode == SlideViewMode.NORMAL) {
            showSlides(session)
            return
        }
        // Masters or notes pages are on screen: the show needs the slides, and their list, back first.
        launchEngine {
            gateway.setSlideViewMode(session.sessionId, SlideViewMode.NORMAL).getOrThrow()
            val state = withTimeout(VIEW_SWITCH_TIMEOUT_MS) {
                uiState.first { state ->
                    state.session?.sessionId != session.sessionId ||
                        state.impressDrawState.viewMode == SlideViewMode.NORMAL
                }
            }
            state.session?.takeIf { it.sessionId == session.sessionId }?.let(::showSlides)
        }
    }

    private fun showSlides(session: DocumentSession) {
        val visibleSlides = session.parts.filter { it.isVisible }.ifEmpty { session.parts }
        val startSlideIdx = visibleSlides.indexOfFirst { it.index == session.currentPartIndex }.coerceAtLeast(0)
        updateSlideshow {
            it.copy(
                isActive = true,
                currentSlideIndex = startSlideIdx,
                isTimerRunning = true,
                laserPoint = null,
            )
        }
        // Populate Presenter Console speaker notes from the presentation file without overwriting in-session edits.
        val sessionId = session.sessionId
        val workingPath = session.workingFilePath
        scope.launch {
            val docNotes = runCatching { workingCopyCoordinator.readPresentationSpeakerNotes(workingPath) }
                .getOrDefault(emptyMap())
            if (docNotes.isEmpty()) return@launch
            if (uiState.value.session?.sessionId != sessionId) return@launch
            updateSlideshow { show ->
                val merged = docNotes.toMutableMap()
                show.speakerNotesBySlide.forEach { (idx, existingNote) ->
                    if (existingNote.isNotBlank()) merged[idx] = existingNote
                }
                show.copy(speakerNotesBySlide = merged)
            }
        }
    }

    private fun editSlideNotesInDocument(partIndex: Int) {
        val session = editableSession() ?: return
        if (session.family != DocumentFamily.IMPRESS) return
        updateSlideshow { it.copy(isActive = false, isTimerRunning = false, laserPoint = null) }
        launchEngine {
            gateway.selectPart(session.sessionId, partIndex).getOrThrow()
            gateway.setSlideViewMode(session.sessionId, SlideViewMode.NOTES).getOrThrow()
        }
    }

    /** [slideIndex] counts visible slides only; the engine's current part follows it. */
    private fun slideshowGoToSlide(slideIndex: Int) {
        val session = uiState.value.session ?: return
        val visibleSlides = session.parts.filter { it.isVisible }.ifEmpty { session.parts }
        val bounded = slideIndex.coerceIn(0, (visibleSlides.size - 1).coerceAtLeast(0))
        val targetPart = visibleSlides.getOrNull(bounded)
        updateSlideshow { it.copy(currentSlideIndex = bounded, laserPoint = null) }
        if (targetPart != null) {
            launchEngine { gateway.selectPart(session.sessionId, targetPart.index).getOrThrow() }
        }
    }

    private companion object {
        const val VIEW_SWITCH_TIMEOUT_MS = 3_000L
    }
}
