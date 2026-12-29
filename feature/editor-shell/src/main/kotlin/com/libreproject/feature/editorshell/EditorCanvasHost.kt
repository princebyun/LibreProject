package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.libreproject.core.canvas.CanvasInputBridge
import com.libreproject.core.canvas.DocumentTiledSurface
import com.libreproject.core.canvas.LongPressDragPhase
import com.libreproject.core.canvas.ViewportController
import com.libreproject.core.canvas.isPointInsideActiveSelection
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.designsystem.displayLabel
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.delay

/** The document canvas with its context menu, wired to the editor's intents. */
@Composable
internal fun EditorCanvasHost(
    uiState: EditorUiState,
    session: DocumentSession,
    lokEngineGateway: LokEngineGateway,
    viewportController: ViewportController,
    canvasInput: CanvasInputBridge,
    caretRevealer: CaretRevealer,
    /** Canvas events. The canvas already ordered them after typed text: never the chrome path. */
    onCanvasIntent: (EditorIntent) -> Unit,
    /** Menu commands: they run after text still composing was committed. */
    onChromeIntent: (EditorIntent) -> Unit,
    onOpenSaveAs: () -> Unit,
    onOpenHyperlink: () -> Unit,
    onOpenShortcutHelp: () -> Unit,
) {
    val density = LocalDensity.current
    var contextMenuAnchor by remember(session.sessionId) { mutableStateOf<DpOffset?>(null) }
    val contextMenuOpen = contextMenuAnchor != null
    LaunchedEffect(contextMenuOpen) {
        if (!contextMenuOpen) canvasInput.restoreCanvasFocus()
    }
    val currentPartName = session.parts.getOrNull(session.currentPartIndex)?.name
        ?: (session.currentPartIndex + 1).toString()
    val canvasA11yDesc = stringResource(
        R.string.editor_canvas_a11y_desc,
        session.displayName,
        session.family.displayLabel(),
    )
    val canvasA11yState = if (session.family == DocumentFamily.CALC) {
        val cellText = spokenCellText(settledCellText(session, uiState)) ?: stringResource(R.string.editor_canvas_a11y_empty_cell)
        stringResource(
            R.string.editor_canvas_a11y_state_calc,
            currentPartName,
            uiState.calcState.activeAddressLabel,
            cellText,
            uiState.zoomPercent,
        )
    } else {
        stringResource(
            R.string.editor_canvas_a11y_state,
            currentPartName,
            uiState.zoomPercent,
        )
    }

    // A screen reader cannot read the page itself: this leads straight to its text.
    val readingViewLabel = stringResource(R.string.editor_reading_view_open)
    val canReadText = session.family == DocumentFamily.WRITER &&
        session.runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT
    val canvasA11yActions = remember(canReadText, readingViewLabel, onChromeIntent) {
        if (!canReadText) return@remember emptyList()
        listOf(
            CustomAccessibilityAction(readingViewLabel) {
                onChromeIntent(EditorIntent.OpenReadingView)
                true
            },
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        DocumentTiledSurface(
            // The page of an `.odf` only shows the formula; during Save As / close, key input is also blocked.
            session = if (session.family == DocumentFamily.MATH || uiState.isClosing) {
                session.copy(isReadOnly = true)
            } else {
                session
            },
            lokEngineGateway = lokEngineGateway,
            viewportController = viewportController,
            openZoomMilli = uiState.openZoomMilli,
            selectionOverlay = uiState.selectionOverlay,
            comments = uiState.comments,
            selectedCommentId = uiState.selectedCommentId,
            onCommentPinClick = { comment ->
                onCanvasIntent(EditorIntent.SelectComment(comment.id))
            },
            // Masters have no comments, and on a notes page the slide's positions mean nothing.
            showCommentPins = uiState.impressDrawState.viewMode == SlideViewMode.NORMAL,
            calcState = if (session.family == DocumentFamily.CALC) uiState.calcState else null,
            onCalcHeaderResize = { axis, index, newSizeTwips ->
                onCanvasIntent(EditorIntent.ResizeCalcHeader(axis, index, newSizeTwips))
            },
            onCalcRevealHidden = { axis, hidden ->
                onCanvasIntent(EditorIntent.RevealHiddenCalcHeaders(axis, hidden))
            },
            onCalcHeaderTap = { axis, index ->
                onCanvasIntent(EditorIntent.SelectCalcHeader(axis, index))
            },
            onCalcSelectAll = {
                onCanvasIntent(EditorIntent.SelectAllCalcCells)
            },
            onCalcCellPick = if (uiState.calcState.canPickReference) {
                { cell -> onCanvasIntent(EditorIntent.PickFormulaReference(cell)) }
            } else {
                null
            },
            onZoomChanged = { zoomMilli ->
                onCanvasIntent(EditorIntent.UpdateZoomMilli(zoomMilli))
            },
            onDocumentTap = { tx, ty ->
                contextMenuAnchor = null
                caretRevealer.cancel()
                onCanvasIntent(EditorIntent.SendDocumentTap(tx, ty))
            },
            onDocumentDoubleTap = { tx, ty ->
                onCanvasIntent(EditorIntent.SendDocumentDoubleTap(tx, ty))
            },
            onDocumentLongPressDrag = { phase, tx, ty ->
                if (phase == LongPressDragPhase.START) contextMenuAnchor = null
                onCanvasIntent(EditorIntent.SendDocumentLongPressDrag(phase, tx, ty))
            },
            onDocumentMouse = { action, tx, ty, clickCount, modifiers ->
                if (action == LokEngineGateway.TouchAction.DOWN) {
                    contextMenuAnchor = null
                    caretRevealer.cancel()
                }
                onCanvasIntent(EditorIntent.SendDocumentMouse(action, tx, ty, clickCount, modifiers))
            },
            onSelectionHandleDrag = { handle, action, tx, ty ->
                onCanvasIntent(EditorIntent.DragSelectionHandle(handle, action, tx, ty))
            },
            onHardwareShortcut = { command ->
                when (command) {
                    UnoCommand.ZOOM_IN -> {
                        val current = viewportController.currentSnapshot().zoomMilli
                        val updated = viewportController.setZoomMilli(current + 200)
                        onCanvasIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
                    }
                    UnoCommand.ZOOM_OUT -> {
                        val current = viewportController.currentSnapshot().zoomMilli
                        val updated = viewportController.setZoomMilli(current - 200)
                        onCanvasIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
                    }
                    UnoCommand.ZOOM_RESET -> {
                        val updated = viewportController.setZoomMilli(1000)
                        onCanvasIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
                    }
                    UnoCommand.SAVE_AS -> {
                        onOpenSaveAs()
                    }
                    UnoCommand.HYPERLINK_DIALOG -> {
                        onOpenHyperlink()
                    }
                    UnoCommand.HELP_INDEX -> {
                        onOpenShortcutHelp()
                    }
                    else -> onCanvasIntent(EditorIntent.HandleDesktopShortcut(command))
                }
            },
            onDocumentEdited = {
                onCanvasIntent(EditorIntent.MarkDocumentModified)
            },
            onSecondaryContextClick = { screenX, screenY, tx, ty ->
                // Preserve an existing text/cell/graphic selection when right-clicking inside it (#29).
                if (!isPointInsideActiveSelection(uiState.selectionOverlay, tx, ty)) {
                    onCanvasIntent(EditorIntent.SendDocumentTap(tx, ty))
                }
                contextMenuAnchor = with(density) {
                    DpOffset(x = screenX.toDp(), y = screenY.toDp())
                }
            },
            onDroppedText = { text, tx, ty ->
                onCanvasIntent(EditorIntent.HandleDroppedText(text, tx, ty))
            },
            onDroppedTextUri = { uriRaw, tx, ty, onSourceReleased ->
                onCanvasIntent(
                    EditorIntent.HandleDroppedTextUri(DocumentUri(uriRaw), tx, ty, onSourceReleased),
                )
            },
            onDroppedImageUri = { uriRaw, tx, ty, onSourceReleased ->
                onCanvasIntent(
                    EditorIntent.HandleDroppedImage(DocumentUri(uriRaw), tx, ty, onSourceReleased),
                )
            },
            canvasAccessibilityDescription = canvasA11yDesc,
            canvasAccessibilityStateDescription = canvasA11yState,
            canvasAccessibilityActions = canvasA11yActions,
            canvasInputBridge = canvasInput,
            modifier = Modifier.fillMaxSize(),
        )

        CanvasContextMenu(
            anchor = contextMenuAnchor,
            isReadOnly = session.isReadOnly,
            isMath = session.family == DocumentFamily.MATH,
            onDismiss = { contextMenuAnchor = null },
            onIntent = onChromeIntent,
            onOpenHyperlink = onOpenHyperlink,
        )
    }
}

@Composable
private fun CanvasContextMenu(
    anchor: DpOffset?,
    isReadOnly: Boolean,
    isMath: Boolean,
    onDismiss: () -> Unit,
    onIntent: (EditorIntent) -> Unit,
    onOpenHyperlink: () -> Unit,
) {
    // Anchored to a 1px box at the click point, so the menu opens there and Material's
    // positioner flips/clamps it to stay on screen (anchored to the whole canvas, the
    // offset counted from the canvas bottom and the menu could open off-screen).
    Box(
        modifier = Modifier
            .offset(x = anchor?.x ?: 0.dp, y = anchor?.y ?: 0.dp)
            .size(1.dp),
    ) {
        DropdownMenu(
            expanded = anchor != null,
            onDismissRequest = onDismiss,
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_context_copy)) },
                onClick = {
                    onDismiss()
                    onIntent(EditorIntent.ExecuteUno(UnoCommand.COPY))
                },
            )
            if (!isReadOnly) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_context_cut)) },
                    onClick = {
                        onDismiss()
                        onIntent(EditorIntent.ExecuteUno(UnoCommand.CUT))
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_context_paste)) },
                    onClick = {
                        onDismiss()
                        onIntent(EditorIntent.ExecuteUno(UnoCommand.PASTE))
                    },
                )
                if (!isMath) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.editor_context_paste_unformatted)) },
                        onClick = {
                            onDismiss()
                            onIntent(EditorIntent.ExecuteUno(UnoCommand.PASTE_UNFORMATTED))
                        },
                    )
                }
            }
            if (!isMath) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_context_select_all)) },
                    onClick = {
                        onDismiss()
                        onIntent(EditorIntent.ExecuteUno(UnoCommand.SELECT_ALL))
                    },
                )
            }
            if (!isReadOnly && !isMath) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_context_insert_comment)) },
                    onClick = {
                        onDismiss()
                        onIntent(EditorIntent.ToggleInspectorDeck(InspectorDeckType.COMMENTS))
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_context_hyperlink)) },
                    onClick = {
                        onDismiss()
                        onOpenHyperlink()
                    },
                )
            }
            HorizontalDivider()
            if (!isMath) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_context_find)) },
                    onClick = {
                        onDismiss()
                        onIntent(EditorIntent.HandleDesktopShortcut(UnoCommand.SEARCH_DIALOG))
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_context_print)) },
                onClick = {
                    onDismiss()
                    onIntent(EditorIntent.PrintDocument)
                },
            )
        }
    }
}

/**
 * What the current cell held before the edit going on: the engine reports the text with every letter
 * typed, and a screen reader would say all of it each time.
 */
@Composable
private fun settledCellText(session: DocumentSession, uiState: EditorUiState): String {
    val calc = uiState.calcState
    var settled by remember(session.sessionId, session.currentPartIndex, calc.activeAddressLabel) {
        mutableStateOf(calc.engineFormulaText)
    }
    val isEditing = uiState.selectionOverlay.isCaretVisible
    LaunchedEffect(calc.engineFormulaText, calc.activeAddressLabel, isEditing) {
        if (isEditing) return@LaunchedEffect
        // The text of the first letter may come before the text cursor, and that of a new cell after its address.
        delay(CELL_TEXT_SETTLE_MILLIS)
        settled = calc.engineFormulaText
    }
    return settled
}

private const val CELL_TEXT_SETTLE_MILLIS = 300L
