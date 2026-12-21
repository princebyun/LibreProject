package com.libreproject.feature.editorshell

import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DrawLayer
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.SlideshowState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.math.insertStarMathToken
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Impress/Draw slides, master view, transitions and layers, the slideshow and the StarMath editor. */
internal class EditorPresentationHandler(
    host: EditorHost,
    markModified: () -> Unit,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
) : EditorDomainHandler(host, markModified) {

    fun handle(intent: EditorIntent.Presentation) {
        when (intent) {
            EditorIntent.AddSlide -> editUno(UnoCommand.IMPRESS_INSERT_SLIDE)
            is EditorIntent.DuplicateSlide -> editUnoOnPart(intent.partIndex, UnoCommand.IMPRESS_DUPLICATE_SLIDE)
            is EditorIntent.DeleteSlide -> {
                val session = editableSession() ?: return
                if (session.parts.size <= 1) return
                editUnoOnPart(intent.partIndex, UnoCommand.IMPRESS_DELETE_SLIDE)
            }
            is EditorIntent.MoveSlide -> moveSlide(intent.fromIndex, intent.toIndex)
            is EditorIntent.ToggleHideSlide -> {
                val session = editableSession() ?: return
                val part = session.parts.getOrNull(intent.partIndex) ?: return
                val command = if (part.isVisible) UnoCommand.IMPRESS_HIDE_SLIDE else UnoCommand.IMPRESS_SHOW_SLIDE
                editUnoOnPart(intent.partIndex, command)
            }
            is EditorIntent.ToggleSlideSelection -> {
                val hash = uiState.value.session?.parts?.firstOrNull { it.index == intent.partIndex }?.hash ?: return
                updateImpressDraw { state ->
                    val existing = state.selectedSlideHashes
                    state.copy(selectedSlideHashes = if (hash in existing) existing - hash else existing + hash)
                }
            }
            EditorIntent.DuplicateSelectedSlides -> duplicateSelectedSlides()
            EditorIntent.ToggleHideSelectedSlides -> toggleHideSelectedSlides()
            EditorIntent.DeleteSelectedSlides -> deleteSelectedSlides()
            EditorIntent.ClearSlideSelection -> {
                updateImpressDraw { it.copy(selectedSlideHashes = emptySet()) }
            }
            EditorIntent.ToggleMasterView -> toggleMasterView()
            EditorIntent.ToggleBezierMode -> {
                val session = editableSession() ?: return
                val nextBezier = !uiState.value.impressDrawState.isBezierEditMode
                postUno(session, UnoCommand.DRAW_TOGGLE_BEZIER_MODE)
                updateImpressDraw { it.copy(isBezierEditMode = nextBezier) }
            }
            is EditorIntent.AddDrawLayer -> addDrawLayer(intent.name)
            is EditorIntent.SelectDrawLayer -> selectDrawLayer(intent.index)
            is EditorIntent.ToggleDrawLayerVisibility -> toggleDrawLayerVisibility(intent.index)
            is EditorIntent.DeleteDrawLayer -> deleteDrawLayer(intent.index)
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
            is EditorIntent.UpdateStarMathMarkup -> {
                if (editableSession() == null) return
                uiState.update { current ->
                    current.copy(
                        starMathState = current.starMathState.copy(
                            markupText = intent.markup,
                            cursorPosition = intent.markup.length,
                            isDirty = true,
                        ),
                    )
                }
            }
            is EditorIntent.UpdateStarMathCursor -> {
                uiState.update { current ->
                    val maxLen = current.starMathState.markupText.length
                    current.copy(
                        starMathState = current.starMathState.copy(
                            cursorPosition = intent.cursorPosition.coerceIn(0, maxLen),
                        ),
                    )
                }
            }
            is EditorIntent.InsertStarMathSymbol -> {
                if (editableSession() == null) return
                uiState.update { current ->
                    val cur = current.starMathState
                    val (nextText, nextCursor) = insertStarMathToken(cur.markupText, cur.cursorPosition, intent.token)
                    current.copy(
                        starMathState = cur.copy(
                            markupText = nextText,
                            cursorPosition = nextCursor,
                            isDirty = true,
                        ),
                    )
                }
            }
            is EditorIntent.CommitStarMathMarkup -> commitStarMathMarkup(intent.markup)
        }
    }

    private inline fun updateImpressDraw(crossinline transform: (ImpressDrawState) -> ImpressDrawState) {
        uiState.update { current -> current.copy(impressDrawState = transform(current.impressDrawState)) }
    }

    private inline fun updateSlideshow(crossinline transform: (SlideshowState) -> SlideshowState) {
        updateImpressDraw { it.copy(slideshow = transform(it.slideshow)) }
    }

    private fun toggleMasterView() {
        val session = uiState.value.session ?: return
        val nextMaster = !uiState.value.impressDrawState.isMasterView
        val command = if (nextMaster) UnoCommand.IMPRESS_SLIDE_MASTER_PAGE else UnoCommand.IMPRESS_NORMAL_VIEW
        postUno(session, command)
        uiState.update { current ->
            current.copy(
                impressDrawState = current.impressDrawState.copy(isMasterView = nextMaster),
                activeContext = if (nextMaster) EditingContext.MASTER_PAGE else EditingContext.SLIDE_PAGE,
            )
        }
    }

    private fun duplicateSelectedSlides() {
        val session = editableSession() ?: return
        val validIndices = selectedValidPartIndices(session).sortedDescending()
        if (validIndices.isEmpty()) return
        launchEngine {
            for (partIndex in validIndices) {
                gateway.selectPart(session.sessionId, partIndex).getOrThrow()
                gateway.postUnoCommand(session.sessionId, session.primaryViewId, UnoCommand.IMPRESS_DUPLICATE_SLIDE)
            }
        }
        updateImpressDraw { it.copy(selectedSlideHashes = emptySet()) }
        markModified()
    }

    private fun toggleHideSelectedSlides() {
        val session = editableSession() ?: return
        if (session.family != DocumentFamily.IMPRESS) return
        val selectedParts = selectedValidPartIndices(session)
            .sorted()
            .mapNotNull { idx -> session.parts.firstOrNull { it.index == idx } }
        if (selectedParts.isEmpty()) return
        val shouldHide = selectedParts.any { it.isVisible }
        val command = if (shouldHide) UnoCommand.IMPRESS_HIDE_SLIDE else UnoCommand.IMPRESS_SHOW_SLIDE
        val targets = selectedParts.filter { it.isVisible == shouldHide }
        if (targets.isEmpty()) return
        launchEngine {
            for (part in targets) {
                gateway.selectPart(session.sessionId, part.index).getOrThrow()
                gateway.postUnoCommand(session.sessionId, session.primaryViewId, command)
            }
        }
        updateImpressDraw { it.copy(selectedSlideHashes = emptySet()) }
        markModified()
    }

    private fun moveSlide(fromIndex: Int, toIndex: Int) {
        val session = editableSession() ?: return
        if (fromIndex == toIndex) return
        if (fromIndex !in session.parts.indices || toIndex !in session.parts.indices) return
        launchEngine {
            gateway.movePart(session.sessionId, fromIndex, toIndex).getOrThrow()
        }
        markModified()
    }

    private fun deleteSelectedSlides() {
        val session = editableSession() ?: return
        val maxDeletable = (session.parts.size - 1).coerceAtLeast(0)
        if (maxDeletable == 0) return
        // Delete from highest index down so earlier slide indices do not shift mid-batch.
        val toDelete = selectedValidPartIndices(session).sortedDescending().take(maxDeletable)
        if (toDelete.isEmpty()) return
        launchEngine {
            for (partIndex in toDelete) {
                gateway.selectPart(session.sessionId, partIndex).getOrThrow()
                gateway.postUnoCommand(
                    session.sessionId,
                    session.primaryViewId,
                    UnoCommand.IMPRESS_DELETE_SLIDE,
                )
            }
        }
        updateImpressDraw { it.copy(selectedSlideHashes = emptySet()) }
        markModified()
    }

    private fun selectedValidPartIndices(session: DocumentSession): List<Int> =
        uiState.value.impressDrawState.selectedSlideIndices(session.parts).toList()

    private fun addDrawLayer(name: String) {
        val session = editableSession() ?: return
        val clean = name.trim()
        if (clean.isEmpty()) return
        val existingLayers = uiState.value.impressDrawState.layers
        if (existingLayers.any { it.name.equals(clean, ignoreCase = true) || it.internalName.equals(clean, ignoreCase = true) }) {
            return
        }
        updateImpressDraw { state ->
            val nextIdx = (state.layers.maxOfOrNull { it.index } ?: -1) + 1
            // In LibreOffice Draw, standard layers occupy LayerTabBar ids 1 ("layout"), 4 ("controls"),
            // 5 ("measurelines"), and user layers append from id 6 onward (drviews1.cxx ResetActualLayer).
            val nextTabId = (state.layers.maxOfOrNull { it.tabId } ?: 5).coerceAtLeast(5) + 1
            val inserted = DrawLayer(
                index = nextIdx,
                name = clean,
                isVisible = true,
                isLocked = false,
                internalName = clean,
                tabId = nextTabId,
                isStandard = false,
            )
            // SID_INSERTLAYER calls ResetActualLayer(), advancing LayerTabBar's current tab to the new layer.
            state.copy(
                layers = state.layers + inserted,
                activeLayerIndex = nextIdx,
                engineActiveTabLayerIndex = nextIdx,
            )
        }
        // SID_INSERTLAYER requires all 4 args (drviews2.cxx: pArgs->Count() != 4 -> Ignore).
        postUno(
            session,
            UnoCommand.DRAW_INSERT_LAYER,
            mapOf(
                "LayerName" to UnoArgValue.Str(clean),
                "IsVisible" to UnoArgValue.Bool(true),
                "IsLocked" to UnoArgValue.Bool(false),
                "IsPrintable" to UnoArgValue.Bool(true),
            ),
        )
        markModified()
    }

    private fun selectDrawLayer(index: Int) {
        val session = editableSession() ?: return
        val target = uiState.value.impressDrawState.layers.firstOrNull { it.index == index } ?: return
        updateImpressDraw { it.copy(activeLayerIndex = target.index) }
        if (target.tabId > 0) {
            postUno(
                session,
                UnoCommand.DRAW_SWITCH_LAYER,
                mapOf("WhatLayer" to UnoArgValue.UnsignedInt32(target.tabId.toLong())),
            )
        }
    }

    private fun toggleDrawLayerVisibility(index: Int) {
        val session = editableSession() ?: return
        val state = uiState.value.impressDrawState
        val target = state.layers.firstOrNull { it.index == index } ?: return
        // SID_MODIFYLAYER always edits GetLayerTabControl()->GetCurPageId() and renames it to LayerName
        // (drviews2.cxx:2682), while SID_SWITCHLAYER does not move GetCurPageId(). Guarding against
        // non-matching tabs avoids corrupting or renaming a different layer in LibreOffice.
        if (target.index != state.engineActiveTabLayerIndex) return
        val nextVisible = !target.isVisible
        updateImpressDraw { cur ->
            cur.copy(
                layers = cur.layers.map { layer ->
                    if (layer.index == index) layer.copy(isVisible = nextVisible) else layer
                },
            )
        }
        // SID_MODIFYLAYER requires all 4 args (drviews2.cxx: pArgs->Count() == 4).
        postUno(
            session,
            UnoCommand.DRAW_MODIFY_LAYER,
            mapOf(
                "LayerName" to UnoArgValue.Str(target.internalName),
                "IsVisible" to UnoArgValue.Bool(nextVisible),
                "IsLocked" to UnoArgValue.Bool(target.isLocked),
                "IsPrintable" to UnoArgValue.Bool(true),
            ),
        )
        markModified()
    }

    private fun deleteDrawLayer(index: Int) {
        if (editableSession() == null) return
        val target = uiState.value.impressDrawState.layers.firstOrNull { it.index == index } ?: return
        if (target.isStandard) return
        // DrawViewShell::DeleteActualLayer() always opens a synchronous Yes/No MessageDialog
        // (unbundled messagedialog.ui) — blocked under ADR-05 (UnoDialogPolicy.ALWAYS_DIALOG).
        sideEffects.trySend(EditorSideEffect.ShowError(R.string.editor_error_dialog_unavailable))
    }

    private fun startSlideshow() {
        val session = uiState.value.session ?: return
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
            gateway.postUnoCommand(session.sessionId, session.primaryViewId, UnoCommand.IMPRESS_NOTES_MODE)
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

    private fun commitStarMathMarkup(markup: String) {
        val session = editableSession() ?: return
        if (markup.isBlank()) return
        // Replace existing formula text in one atomic sequence without double-sending `.uno:EnterString`.
        launchEngine {
            gateway.postUnoCommand(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                command = UnoCommand.SELECT_ALL,
            )
            gateway.postImeExtTextInput(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                phase = LokEngineGateway.ImeCompositionPhase.COMMITTED,
                text = markup,
            )
        }
        uiState.update { current ->
            current.copy(
                starMathState = current.starMathState.copy(
                    markupText = markup,
                    cursorPosition = markup.length,
                    isDirty = false,
                ),
            )
        }
        markModified()
    }
}
