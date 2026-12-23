package com.libreproject.feature.editorshell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libreproject.core.canvas.DocumentTiledSurface
import com.libreproject.core.canvas.LongPressDragPhase
import com.libreproject.core.canvas.rememberCanvasInputBridge
import com.libreproject.core.canvas.rememberViewportController
import com.libreproject.core.data.showShareSheet
import com.libreproject.core.designsystem.CollectSideEffects
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun EditorRoute(
    documentUri: DocumentUri,
    widthSizeClass: WindowWidthSizeClass,
    onCloseDocument: () -> Unit,
    heightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium,
    onActiveDocumentChanged: (DocumentUri, String) -> Unit = { _, _ -> },
    isOpenInAnotherWindow: (DocumentUri) -> Boolean = { false },
    viewModel: EditorViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val viewportController = rememberViewportController()
    val context = LocalContext.current
    var saveAsTrigger by remember { mutableIntStateOf(0) }
    var hyperlinkTrigger by remember { mutableIntStateOf(0) }
    var shortcutHelpTrigger by remember { mutableIntStateOf(0) }
    val canvasInput = rememberCanvasInputBridge()

    // Screen commands (toolbars, sheets, menus, Back) run after any text still composing in the canvas
    // was committed, so e.g. Bold or Save never overtakes the Hangul syllable being typed.
    val sendChromeIntent: (EditorIntent) -> Unit = remember(viewModel, canvasInput) {
        { intent -> canvasInput.runAfterComposition { viewModel.onIntent(intent) } }
    }

    // Keyboard focus goes back to the document whenever a sheet, dialog, search bar or formula edit
    // that had taken it closes, so a hardware keyboard keeps typing into the document.
    val chromeOverlayOpen = uiState.activeInspectorSheet != null ||
        uiState.activeModalJsDialog != null ||
        uiState.searchBarState != null ||
        uiState.calcState.isFormulaEditing
    LaunchedEffect(chromeOverlayOpen) {
        if (!chromeOverlayOpen) canvasInput.restoreCanvasFocus()
    }

    val noticeScope = rememberCoroutineScope()
    val pickers = rememberEditorDocumentPickers(
        isOpenInAnotherWindow = isOpenInAnotherWindow,
        onTargetInUse = {
            noticeScope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.editor_error_target_in_use))
            }
        },
        onIntent = viewModel::onIntent,
    )

    LaunchedEffect(documentUri) {
        viewModel.onIntent(EditorIntent.OpenDocument(documentUri))
    }

    LaunchedEffect(uiState.session?.originUri, uiState.session?.displayName) {
        val active = uiState.session ?: return@LaunchedEffect
        onActiveDocumentChanged(active.originUri, active.displayName)
    }

    // State-driven closure guarantees the Activity finishes even if a one-shot side effect was
    // emitted while the collector was inactive (never strands the screen in isClosing).
    LaunchedEffect(uiState.loadingPhase) {
        if (uiState.loadingPhase == EditorUiState.LoadingPhase.Closed) {
            snackbarHostState.currentSnackbarData?.dismiss()
            onCloseDocument()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.onIntent(EditorIntent.OnAppBackgrounded)
    }

    val caretRevealer = remember(viewModel, viewportController) {
        CaretRevealer(
            scope = noticeScope,
            viewportController = viewportController,
            caret = viewModel.uiState.map { it.selectionOverlay.caretRect },
            searchMatch = viewModel.uiState.map { it.searchMatchRect },
        )
    }

    CollectSideEffects(viewModel.sideEffects, snackbarHostState) { effect ->
        when (effect) {
            is EditorSideEffect.ShowRecoveryBanner -> {
                show(context.getString(R.string.editor_recovery_notice))
            }
            is EditorSideEffect.ShowRecoveryQuarantined -> {
                show(context.getString(R.string.editor_recovery_quarantined_notice))
            }
            EditorSideEffect.ShowSavedToast -> {
                show(context.getString(R.string.editor_saved_notice))
            }
            EditorSideEffect.ShowEncryptedToast -> {
                show(context.getString(R.string.editor_encrypted_notice))
            }
            EditorSideEffect.ShowSignedToast -> {
                show(context.getString(R.string.editor_signed_notice))
            }
            EditorSideEffect.ShowSignatureLossNotice -> {
                show(context.getString(R.string.editor_signature_loss_notice))
            }
            is EditorSideEffect.ShowSavedAsToast -> {
                show(context.getString(R.string.editor_saved_as_notice, effect.format.extension.uppercase()))
            }
            is EditorSideEffect.ShowExportedToast -> {
                show(context.getString(R.string.editor_exported_notice, effect.format.extension.uppercase()))
            }
            is EditorSideEffect.ShowTemplateSavedToast -> {
                show(context.getString(R.string.editor_template_saved_notice, effect.name))
            }
            is EditorSideEffect.ShareFile -> context.showShareSheet(effect.path, effect.needsPassword)
            is EditorSideEffect.LaunchSystemPrintJob -> {
                val launched = launchSystemPrintJob(context, effect.jobName, effect.pdfTempPath)
                if (!launched) {
                    show(context.getString(R.string.editor_print_unavailable))
                }
            }
            is EditorSideEffect.OpenConflictComparison -> {
                show(context.getString(R.string.editor_conflict_title))
            }
            EditorSideEffect.ShowConflictReloadedToast -> {
                show(context.getString(R.string.editor_conflict_reloaded_notice))
            }
            EditorSideEffect.ShowEditableCopyOpenedToast -> {
                show(context.getString(R.string.editor_edit_copy_opened_notice))
            }
            EditorSideEffect.ShowDroppedTextToast -> {
                show(context.getString(R.string.editor_dropped_text_notice))
            }
            is EditorSideEffect.ShowDroppedImageToast -> {
                show(context.getString(R.string.editor_dropped_image_notice, effect.fileName))
            }
            is EditorSideEffect.ShowError -> {
                val message = context.getString(effect.messageRes)
                val detail = effect.detailRes?.let(context::getString) ?: effect.detail?.takeIf { it.isNotBlank() }
                show(
                    if (detail == null) message else context.getString(R.string.editor_error_with_detail, message, detail),
                )
            }
            EditorSideEffect.RevealCaret -> caretRevealer.reveal()
            EditorSideEffect.RevealSearchMatch -> caretRevealer.revealSearchMatch()
            EditorSideEffect.FinishDocumentActivity -> {
                cancel()
                // Primary finish is driven by LoadingPhase.Closed above; keep this as an
                // immediate trigger when collected live.
                onCloseDocument()
            }
        }
    }

    BackHandler {
        sendChromeIntent(EditorIntent.RequestNavigateBack)
    }

    EditorScreen(
        uiState = uiState,
        widthSizeClass = EditorLayout.effectiveWidthClass(widthSizeClass, heightSizeClass),
        presenterSideBySide = EditorLayout.presenterSideBySide(widthSizeClass, heightSizeClass),
        snackbarHostState = snackbarHostState,
        onIntent = sendChromeIntent,
        onRequestExport = { format ->
            val session = uiState.session ?: return@EditorScreen
            pickers.exportDocument(format, session.displayName)
        },
        onRequestSaveAs = { format ->
            val session = uiState.session ?: return@EditorScreen
            pickers.saveAsDocument(format, session.displayName)
        },
        onRequestInsertImage = pickers.insertImage,
        onZoomReset = {
            val updated = viewportController.setZoomMilli(1000)
            viewModel.onIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
        },
        saveAsTrigger = saveAsTrigger,
        hyperlinkTrigger = hyperlinkTrigger,
        shortcutHelpTrigger = shortcutHelpTrigger,
        onRequestCompareDocument = pickers.compareDocument,
        onZoomStep = { deltaMilli ->
            val current = viewportController.currentSnapshot().zoomMilli
            val updated = viewportController.setZoomMilli(current + deltaMilli)
            viewModel.onIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
        },
        onRequestEditAsCopy = {
            val session = uiState.session ?: return@EditorScreen
            val copyFormat = ExportFormat.editableCopyFor(session.family, session.displayName)
            pickers.saveEditableCopy(copyFormat, session.displayName)
        },
        renderPartImage = { partIndex, widthPx ->
            viewModel.renderPartImage(partIndex, widthPx, PartImageRenderer.Purpose.THUMBNAIL)
        },
        renderSlideImage = { partIndex, widthPx ->
            viewModel.renderPartImage(partIndex, widthPx, PartImageRenderer.Purpose.SLIDESHOW)
        },
        canvasSlot = { session ->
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
                session.family.name,
            )
            val canvasA11yState = if (session.family == DocumentFamily.CALC) {
                val cellText = remember(uiState.calcState.engineFormulaText) {
                    spokenCellText(uiState.calcState.engineFormulaText)
                } ?: stringResource(R.string.editor_canvas_a11y_empty_cell)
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

            Box(modifier = Modifier.fillMaxSize()) {
                DocumentTiledSurface(
                    // The page of an `.odf` only shows the formula; it is edited in the formula panel.
                    session = if (session.family == DocumentFamily.MATH) session.copy(isReadOnly = true) else session,
                    lokEngineGateway = viewModel.lokEngineGateway,
                    viewportController = viewportController,
                    openZoomMilli = uiState.openZoomMilli,
                    selectionOverlay = uiState.selectionOverlay,
                    comments = uiState.comments,
                    selectedCommentId = uiState.selectedCommentId,
                    onCommentPinClick = { comment ->
                        viewModel.onIntent(EditorIntent.SelectComment(comment.id))
                    },
                    // Masters have no comments, and on a notes page the slide's positions mean nothing.
                    showCommentPins = uiState.impressDrawState.viewMode == SlideViewMode.NORMAL,
                    calcState = if (session.family == DocumentFamily.CALC) uiState.calcState else null,
                    onCalcHeaderResize = { axis, index, newSizeTwips ->
                        viewModel.onIntent(EditorIntent.ResizeCalcHeader(axis, index, newSizeTwips))
                    },
                    onCalcRevealHidden = { axis, hidden ->
                        viewModel.onIntent(EditorIntent.RevealHiddenCalcHeaders(axis, hidden))
                    },
                    onCalcHeaderTap = { axis, index ->
                        viewModel.onIntent(EditorIntent.SelectCalcHeader(axis, index))
                    },
                    onCalcSelectAll = {
                        viewModel.onIntent(EditorIntent.SelectAllCalcCells)
                    },
                    onZoomChanged = { zoomMilli ->
                        viewModel.onIntent(EditorIntent.UpdateZoomMilli(zoomMilli))
                    },
                    onDocumentTap = { tx, ty ->
                        contextMenuAnchor = null
                        caretRevealer.cancel()
                        viewModel.onIntent(EditorIntent.SendDocumentTap(tx, ty))
                    },
                    onDocumentDoubleTap = { tx, ty ->
                        viewModel.onIntent(EditorIntent.SendDocumentDoubleTap(tx, ty))
                    },
                    onDocumentLongPressDrag = { phase, tx, ty ->
                        if (phase == LongPressDragPhase.START) contextMenuAnchor = null
                        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(phase, tx, ty))
                    },
                    onDocumentMouse = { action, tx, ty, clickCount, modifiers ->
                        if (action == LokEngineGateway.TouchAction.DOWN) {
                            contextMenuAnchor = null
                            caretRevealer.cancel()
                        }
                        viewModel.onIntent(EditorIntent.SendDocumentMouse(action, tx, ty, clickCount, modifiers))
                    },
                    onSelectionHandleDrag = { handle, action, tx, ty ->
                        viewModel.onIntent(EditorIntent.DragSelectionHandle(handle, action, tx, ty))
                    },
                    onHardwareShortcut = { command ->
                        when (command) {
                            UnoCommand.ZOOM_IN -> {
                                val current = viewportController.currentSnapshot().zoomMilli
                                val updated = viewportController.setZoomMilli(current + 200)
                                viewModel.onIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
                            }
                            UnoCommand.ZOOM_OUT -> {
                                val current = viewportController.currentSnapshot().zoomMilli
                                val updated = viewportController.setZoomMilli(current - 200)
                                viewModel.onIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
                            }
                            UnoCommand.ZOOM_RESET -> {
                                val updated = viewportController.setZoomMilli(1000)
                                viewModel.onIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
                            }
                            UnoCommand.SAVE_AS -> {
                                saveAsTrigger += 1
                            }
                            UnoCommand.HYPERLINK_DIALOG -> {
                                hyperlinkTrigger += 1
                            }
                            UnoCommand.HELP_INDEX -> {
                                shortcutHelpTrigger += 1
                            }
                            else -> viewModel.onIntent(EditorIntent.HandleDesktopShortcut(command))
                        }
                    },
                    onDocumentEdited = {
                        viewModel.onIntent(EditorIntent.MarkDocumentModified)
                    },
                    onSecondaryContextClick = { screenX, screenY, tx, ty ->
                        viewModel.onIntent(EditorIntent.SendDocumentTap(tx, ty))
                        contextMenuAnchor = with(density) {
                            DpOffset(x = screenX.toDp(), y = screenY.toDp())
                        }
                    },
                    onDroppedText = { text, tx, ty ->
                        viewModel.onIntent(EditorIntent.HandleDroppedText(text, tx, ty))
                    },
                    onDroppedImageUri = { uriRaw, tx, ty, onSourceReleased ->
                        viewModel.onIntent(
                            EditorIntent.HandleDroppedImage(DocumentUri(uriRaw), tx, ty, onSourceReleased),
                        )
                    },
                    canvasAccessibilityDescription = canvasA11yDesc,
                    canvasAccessibilityStateDescription = canvasA11yState,
                    canvasInputBridge = canvasInput,
                    modifier = Modifier.fillMaxSize(),
                )

                // Anchored to a 1px box at the click point, so the menu opens there and Material's
                // positioner flips/clamps it to stay on screen (anchored to the whole canvas, the
                // offset counted from the canvas bottom and the menu could open off-screen).
                val menuAnchor = contextMenuAnchor
                Box(
                    modifier = Modifier
                        .offset(x = menuAnchor?.x ?: 0.dp, y = menuAnchor?.y ?: 0.dp)
                        .size(1.dp),
                ) {
                DropdownMenu(
                    expanded = menuAnchor != null,
                    onDismissRequest = { contextMenuAnchor = null },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.editor_context_copy)) },
                        onClick = {
                            contextMenuAnchor = null
                            sendChromeIntent(EditorIntent.ExecuteUno(UnoCommand.COPY))
                        },
                    )
                    if (!session.isReadOnly) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_context_cut)) },
                            onClick = {
                                contextMenuAnchor = null
                                sendChromeIntent(EditorIntent.ExecuteUno(UnoCommand.CUT))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_context_paste)) },
                            onClick = {
                                contextMenuAnchor = null
                                sendChromeIntent(EditorIntent.ExecuteUno(UnoCommand.PASTE))
                            },
                        )
                        if (session.family != DocumentFamily.MATH) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_context_paste_unformatted)) },
                                onClick = {
                                    contextMenuAnchor = null
                                    sendChromeIntent(EditorIntent.ExecuteUno(UnoCommand.PASTE_UNFORMATTED))
                                },
                            )
                        }
                    }
                    if (session.family != DocumentFamily.MATH) {
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_context_select_all)) },
                            onClick = {
                                contextMenuAnchor = null
                                sendChromeIntent(EditorIntent.ExecuteUno(UnoCommand.SELECT_ALL))
                            },
                        )
                    }
                    if (!session.isReadOnly) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_context_insert_comment)) },
                            onClick = {
                                contextMenuAnchor = null
                                sendChromeIntent(EditorIntent.ToggleInspectorDeck(InspectorDeckType.COMMENTS))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_context_hyperlink)) },
                            onClick = {
                                contextMenuAnchor = null
                                hyperlinkTrigger += 1
                            },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.editor_context_find)) },
                        onClick = {
                            contextMenuAnchor = null
                            sendChromeIntent(EditorIntent.HandleDesktopShortcut(UnoCommand.SEARCH_DIALOG))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.editor_context_print)) },
                        onClick = {
                            contextMenuAnchor = null
                            sendChromeIntent(EditorIntent.PrintDocument)
                        },
                    )
                }
                }
            }
        },
    )
}
