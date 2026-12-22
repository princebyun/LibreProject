package com.libreproject.feature.editorshell

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DrawLayer
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.flow.update

/** Impress/Draw slides, slide views and layers. */
internal class EditorPresentationHandler(
    host: EditorHost,
    markModified: () -> Unit,
) : EditorDomainHandler(host, markModified) {

    fun handle(intent: EditorIntent.Presentation) {
        when (intent) {
            EditorIntent.AddSlide -> {
                if (sessionShowingSlides() == null) return
                editUno(UnoCommand.IMPRESS_INSERT_SLIDE)
            }
            is EditorIntent.DuplicateSlide -> {
                if (sessionShowingSlides() == null) return
                editUnoOnPart(intent.partIndex, UnoCommand.IMPRESS_DUPLICATE_SLIDE)
            }
            is EditorIntent.DeleteSlide -> {
                val session = sessionShowingSlides() ?: return
                if (session.parts.size <= 1) return
                editUnoOnPart(intent.partIndex, UnoCommand.IMPRESS_DELETE_SLIDE)
            }
            is EditorIntent.MoveSlide -> moveSlide(intent.fromIndex, intent.toIndex)
            is EditorIntent.ToggleHideSlide -> {
                val session = sessionShowingSlides() ?: return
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
            is EditorIntent.SetSlideViewMode -> showSlidesAs(intent.mode)
            EditorIntent.ToggleMasterView -> {
                val showsSlides = uiState.value.impressDrawState.viewMode == SlideViewMode.NORMAL
                showSlidesAs(if (showsSlides) SlideViewMode.MASTER else SlideViewMode.NORMAL)
            }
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
        }
    }

    private inline fun updateImpressDraw(crossinline transform: (ImpressDrawState) -> ImpressDrawState) {
        uiState.update { current -> current.copy(impressDrawState = transform(current.impressDrawState)) }
    }

    /** The engine reports the view it switched to; the state follows that. */
    private fun showSlidesAs(mode: SlideViewMode) {
        val session = uiState.value.session ?: return
        launchEngine { gateway.setSlideViewMode(session.sessionId, mode).getOrThrow() }
    }

    /**
     * The editable session, for commands on whole slides. While masters or notes pages are shown the
     * parts are not the slides and the engine would change the wrong page, so the user is told.
     */
    private fun sessionShowingSlides(): DocumentSession? {
        val session = editableSession() ?: return null
        if (uiState.value.impressDrawState.viewMode == SlideViewMode.NORMAL) return session
        emitError(R.string.editor_error_not_showing_slides)
        return null
    }

    private fun duplicateSelectedSlides() {
        val session = sessionShowingSlides() ?: return
        val validIndices = selectedValidPartIndices(session).sortedDescending()
        if (validIndices.isEmpty()) return
        launchEngine {
            for (partIndex in validIndices) {
                host.selectPart(session.sessionId, partIndex)
                gateway.postUnoCommand(session.sessionId, session.primaryViewId, UnoCommand.IMPRESS_DUPLICATE_SLIDE)
            }
        }
        updateImpressDraw { it.copy(selectedSlideHashes = emptySet()) }
        markModified()
    }

    private fun toggleHideSelectedSlides() {
        val session = sessionShowingSlides() ?: return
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
                host.selectPart(session.sessionId, part.index)
                gateway.postUnoCommand(session.sessionId, session.primaryViewId, command)
            }
        }
        updateImpressDraw { it.copy(selectedSlideHashes = emptySet()) }
        markModified()
    }

    private fun moveSlide(fromIndex: Int, toIndex: Int) {
        val session = sessionShowingSlides() ?: return
        if (fromIndex == toIndex) return
        if (fromIndex !in session.parts.indices || toIndex !in session.parts.indices) return
        launchEngine {
            gateway.movePart(session.sessionId, fromIndex, toIndex).getOrThrow()
        }
        markModified()
    }

    private fun deleteSelectedSlides() {
        val session = sessionShowingSlides() ?: return
        val maxDeletable = (session.parts.size - 1).coerceAtLeast(0)
        if (maxDeletable == 0) return
        // Delete from highest index down so earlier slide indices do not shift mid-batch.
        val toDelete = selectedValidPartIndices(session).sortedDescending().take(maxDeletable)
        if (toDelete.isEmpty()) return
        launchEngine {
            for (partIndex in toDelete) {
                host.selectPart(session.sessionId, partIndex)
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
        if (editableSession() == null) return
        val clean = name.trim()
        if (clean.isEmpty()) return
        val existingLayers = uiState.value.impressDrawState.layers
        if (existingLayers.any { it.name.equals(clean, ignoreCase = true) || it.internalName.equals(clean, ignoreCase = true) }) {
            emitError(R.string.editor_error_layer_exists)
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
        editUno(EngineCommands.insertLayer(DrawLayer(index = 0, name = clean)))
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
        if (editableSession() == null) return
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
        editUno(EngineCommands.modifyLayer(target.copy(isVisible = nextVisible)))
    }

    private fun deleteDrawLayer(index: Int) {
        if (editableSession() == null) return
        val target = uiState.value.impressDrawState.layers.firstOrNull { it.index == index } ?: return
        if (target.isStandard) return
        // DrawViewShell::DeleteActualLayer() always opens a synchronous Yes/No MessageDialog
        // (unbundled messagedialog.ui) — blocked under ADR-05 (UnoCommandPolicy.ALWAYS_DIALOG).
        sideEffects.trySend(EditorSideEffect.ShowError(R.string.editor_error_dialog_unavailable))
    }
}
