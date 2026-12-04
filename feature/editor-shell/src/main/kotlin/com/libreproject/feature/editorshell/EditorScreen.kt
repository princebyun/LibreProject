package com.libreproject.feature.editorshell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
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
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.LibreErrorState
import com.libreproject.core.designsystem.LibreLoadingState
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.jsdialog.JsDialogModalHost
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import com.libreproject.feature.suite.InPlaceOleContextualBar
import com.libreproject.feature.suite.SuiteContextualBottomBar
import com.libreproject.feature.suite.WriterFormattingBar
import com.libreproject.feature.suite.calc.CalcFormulaBar
import com.libreproject.feature.suite.calc.CalcFunctionWizardSheet
import com.libreproject.feature.suite.calc.CalcInspectorDecks
import com.libreproject.feature.suite.calc.CalcSheetTabBar
import com.libreproject.feature.suite.calc.CalcToolbarStrip
import com.libreproject.feature.suite.draw.DrawShapeToolbarStrip
import com.libreproject.feature.suite.draw.ImpressDrawInspectorDecks
import com.libreproject.feature.suite.impress.ImpressCompactSlidePillBar
import com.libreproject.feature.suite.impress.ImpressSlideSorterPanel
import com.libreproject.feature.suite.impress.ImpressSlideshowOverlay
import com.libreproject.feature.suite.math.StarMathEditorPanel
import com.libreproject.feature.suite.writer.WriterFindReplaceBar
import com.libreproject.feature.suite.writer.WriterInspectorDecks

private data class SafExportRequest(
    val format: ExportFormat,
    val suggestedFileName: String,
)

private class CreateTypedDocumentContract : ActivityResultContract<SafExportRequest, Uri?>() {
    override fun createIntent(context: Context, input: SafExportRequest): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.format.mimeType
            putExtra(Intent.EXTRA_TITLE, input.suggestedFileName)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        return if (resultCode == Activity.RESULT_OK) intent?.data else null
    }
}

@Composable
fun EditorRoute(
    documentUri: DocumentUri,
    widthSizeClass: WindowWidthSizeClass,
    onCloseDocument: () -> Unit,
    heightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium,
    viewModel: EditorViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val viewportController = rememberViewportController()
    val context = LocalContext.current
    var pendingExportFormat by remember { mutableStateOf<ExportFormat?>(null) }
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

    val exportDocumentLauncher = rememberLauncherForActivityResult(
        contract = CreateTypedDocumentContract(),
    ) { targetUri ->
        val format = pendingExportFormat
        pendingExportFormat = null
        if (targetUri != null && format != null) {
            viewModel.onIntent(
                EditorIntent.ExportDocument(
                    format = format,
                    targetUri = DocumentUri(targetUri.toString()),
                ),
            )
        }
    }

    val compareDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { selectedUri ->
        if (selectedUri != null) {
            viewModel.onIntent(EditorIntent.CompareWithDocument(DocumentUri(selectedUri.toString())))
        }
    }

    LaunchedEffect(documentUri) {
        viewModel.onIntent(EditorIntent.OpenDocument(documentUri))
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.onIntent(EditorIntent.OnAppBackgrounded)
    }

    LaunchedEffect(Unit) {
        viewModel.sideEffects.collect { effect ->
            when (effect) {
                is EditorSideEffect.ShowRecoveryBanner -> {
                    snackbarHostState.showSnackbar(context.getString(R.string.editor_recovery_notice))
                }
                EditorSideEffect.ShowSavedToast -> {
                    snackbarHostState.showSnackbar(context.getString(R.string.editor_saved_notice))
                }
                EditorSideEffect.ShowEncryptedToast -> {
                    snackbarHostState.showSnackbar(context.getString(R.string.editor_encrypted_notice))
                }
                EditorSideEffect.ShowSignedToast -> {
                    snackbarHostState.showSnackbar(context.getString(R.string.editor_signed_notice))
                }
                is EditorSideEffect.ShowMacroExecutedToast -> {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.editor_macro_executed_notice, effect.macroName),
                    )
                }
                is EditorSideEffect.ShowExportedToast -> {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.editor_exported_notice, effect.format.extension.uppercase()),
                    )
                }
                is EditorSideEffect.LaunchSystemPrintJob -> {
                    val launched = launchSystemPrintJob(context, effect.jobName, effect.pdfTempPath)
                    if (!launched) {
                        snackbarHostState.showSnackbar(context.getString(R.string.editor_print_unavailable))
                    }
                }
                is EditorSideEffect.OpenConflictComparison -> {
                    snackbarHostState.showSnackbar(context.getString(R.string.editor_conflict_title))
                }
                EditorSideEffect.ShowDroppedTextToast -> {
                    snackbarHostState.showSnackbar(context.getString(R.string.editor_dropped_text_notice))
                }
                is EditorSideEffect.ShowDroppedImageToast -> {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.editor_dropped_image_notice, effect.fileName),
                    )
                }
                is EditorSideEffect.ShowError -> {
                    val message = context.getString(effect.messageRes)
                    val detail = effect.detail?.takeIf { it.isNotBlank() }
                    snackbarHostState.showSnackbar(
                        if (detail == null) message else context.getString(R.string.editor_error_with_detail, message, detail),
                    )
                }
                EditorSideEffect.FinishDocumentActivity -> onCloseDocument()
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
            pendingExportFormat = format
            exportDocumentLauncher.launch(
                SafExportRequest(
                    format = format,
                    suggestedFileName = format.suggestedFileName(session.displayName),
                ),
            )
        },
        onRequestCompareDocument = {
            compareDocumentLauncher.launch(
                arrayOf(
                    "application/vnd.oasis.opendocument.text",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.oasis.opendocument.spreadsheet",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.oasis.opendocument.presentation",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/vnd.oasis.opendocument.graphics",
                    "application/msword",
                    "application/rtf",
                    "text/plain",
                    "*/*",
                ),
            )
        },
        onZoomStep = { deltaMilli ->
            val current = viewportController.currentSnapshot().zoomMilli
            val updated = viewportController.setZoomMilli(current + deltaMilli)
            viewModel.onIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
        },
        renderPartImage = { partIndex, widthPx -> viewModel.renderPartImage(partIndex, widthPx) },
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
                stringResource(
                    R.string.editor_canvas_a11y_state_calc,
                    currentPartName,
                    uiState.calcState.activeAddressLabel,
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
                    session = session,
                    lokEngineGateway = viewModel.lokEngineGateway,
                    viewportController = viewportController,
                    selectionOverlay = uiState.selectionOverlay,
                    comments = uiState.comments,
                    selectedCommentId = uiState.selectedCommentId,
                    onCommentPinClick = { comment ->
                        viewModel.onIntent(EditorIntent.SelectComment(comment.id))
                    },
                    calcState = if (session.family == DocumentFamily.CALC) uiState.calcState else null,
                    onCalcHeaderResize = { axis, index, newSizeTwips ->
                        viewModel.onIntent(EditorIntent.ResizeCalcHeader(axis, index, newSizeTwips))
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
                        viewModel.onIntent(EditorIntent.SendDocumentTap(tx, ty))
                    },
                    onDocumentDoubleTap = { tx, ty ->
                        viewModel.onIntent(EditorIntent.SendDocumentDoubleTap(tx, ty))
                    },
                    onDocumentLongPressDrag = { phase, tx, ty ->
                        if (phase == LongPressDragPhase.START) contextMenuAnchor = null
                        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(phase, tx, ty))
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
                                val defaultExport = ExportFormat.supportedFor(session.family).first()
                                pendingExportFormat = defaultExport
                                exportDocumentLauncher.launch(
                                    SafExportRequest(
                                        format = defaultExport,
                                        suggestedFileName = defaultExport.suggestedFileName(session.displayName),
                                    ),
                                )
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
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_context_paste_unformatted)) },
                            onClick = {
                                contextMenuAnchor = null
                                sendChromeIntent(EditorIntent.ExecuteUno(UnoCommand.PASTE_UNFORMATTED))
                            },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.editor_context_select_all)) },
                        onClick = {
                            contextMenuAnchor = null
                            sendChromeIntent(EditorIntent.ExecuteUno(UnoCommand.SELECT_ALL))
                        },
                    )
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
                                sendChromeIntent(EditorIntent.ExecuteUno(UnoCommand.HYPERLINK_DIALOG))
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    uiState: EditorUiState,
    widthSizeClass: WindowWidthSizeClass,
    snackbarHostState: SnackbarHostState,
    onIntent: (EditorIntent) -> Unit,
    onRequestExport: (ExportFormat) -> Unit,
    onRequestCompareDocument: () -> Unit,
    onZoomStep: (Int) -> Unit,
    canvasSlot: @Composable (DocumentSession) -> Unit,
    modifier: Modifier = Modifier,
    renderPartImage: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = { _, _ -> null },
    /** Lay the slideshow presenter console beside the slide (wide or short windows). */
    presenterSideBySide: Boolean = widthSizeClass == WindowWidthSizeClass.Expanded,
) {
    val isCompact = widthSizeClass == WindowWidthSizeClass.Compact
    val isExpanded = widthSizeClass == WindowWidthSizeClass.Expanded
    val readySession = uiState.session?.takeIf { uiState.loadingPhase == EditorUiState.LoadingPhase.Ready }
    val isCalc = uiState.session?.family == DocumentFamily.CALC
    val isImpressOrDraw = uiState.session?.family == DocumentFamily.IMPRESS ||
        uiState.session?.family == DocumentFamily.DRAW
    val isMath = uiState.session?.family == DocumentFamily.MATH
    var showExportMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showCalcFunctionWizard by remember { mutableStateOf(false) }
    var showEncryptDialog by remember { mutableStateOf(false) }
    var showSignatureSheet by remember { mutableStateOf(false) }
    var showMacroSandboxSheet by remember { mutableStateOf(false) }

    if (uiState.impressDrawState.slideshow.isActive && uiState.session != null) {
        val activeSession = uiState.session
        ImpressSlideshowOverlay(
            documentTitle = activeSession.displayName,
            parts = activeSession.parts,
            state = uiState.impressDrawState.slideshow,
            isExpanded = presenterSideBySide,
            onGoToSlide = { onIntent(EditorIntent.SlideshowGoToSlide(it)) },
            onToggleTimer = { onIntent(EditorIntent.ToggleSlideshowTimer) },
            onResetTimer = { onIntent(EditorIntent.ResetSlideshowTimer) },
            onTickTimer = { onIntent(EditorIntent.TickSlideshowTimer) },
            onToggleLaser = { onIntent(EditorIntent.ToggleSlideshowLaser) },
            onUpdateLaser = { onIntent(EditorIntent.UpdateSlideshowLaser(it)) },
            onToggleInk = { onIntent(EditorIntent.ToggleSlideshowInk) },
            onSelectInkColor = { onIntent(EditorIntent.SelectSlideshowInkColor(it)) },
            onAppendInkStroke = { slideIdx, stroke ->
                onIntent(EditorIntent.AppendSlideshowInkStroke(slideIdx, stroke))
            },
            onClearInk = { onIntent(EditorIntent.ClearSlideshowInk(it)) },
            onUpdateSpeakerNotes = { slideIdx, notes ->
                onIntent(EditorIntent.UpdateSpeakerNotes(slideIdx, notes))
            },
            onExternalDisplayChanged = { onIntent(EditorIntent.UpdateExternalDisplayName(it)) },
            onExitSlideshow = { onIntent(EditorIntent.StopSlideshow) },
            modifier = modifier,
            slideAspectRatio = activeSession.documentSizeTwips.let { size ->
                if (size.isEmpty) 16f / 9f else size.width.value.toFloat() / size.height.value.toFloat()
            },
            loadSlideImage = renderPartImage,
        )
        return
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { onIntent(EditorIntent.RequestNavigateBack) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.editor_action_back),
                        )
                    }
                },
                title = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        uiState.session?.let { session ->
                            DocumentFamilyBadge(family = session.family)
                            Text(
                                text = session.displayName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .semantics { heading() },
                            )
                            SyncStatusPill(syncStatus = uiState.syncStatus)
                            if (uiState.securityState.isPasswordEncrypted) {
                                Icon(
                                    imageVector = Icons.Outlined.Lock,
                                    contentDescription = stringResource(R.string.editor_action_encrypt),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            if (uiState.securityState.signatureState != SignatureState.NONE) {
                                Icon(
                                    imageVector = Icons.Outlined.VerifiedUser,
                                    contentDescription = stringResource(R.string.editor_action_signature),
                                    tint = if (uiState.securityState.signatureState == SignatureState.VALID) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (uiState.session != null) {
                        val session = uiState.session
                        IconButton(onClick = { onIntent(EditorIntent.ToggleSearchBar) }) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = stringResource(R.string.editor_action_search),
                                tint = if (uiState.searchBarState != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }

                        if (!session.isReadOnly) {
                            IconButton(
                                onClick = { onIntent(EditorIntent.SaveToOrigin) },
                                enabled = uiState.syncStatus != SyncBadgeState.SYNCING,
                            ) {
                                if (uiState.syncStatus == SyncBadgeState.SYNCING) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.Save,
                                        contentDescription = stringResource(R.string.editor_action_save),
                                        tint = if (session.isModified) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                        }

                        Box {
                            IconButton(
                                onClick = { showExportMenu = true },
                                enabled = !uiState.isExporting,
                            ) {
                                if (uiState.isExporting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.IosShare,
                                        contentDescription = stringResource(R.string.editor_action_export),
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = showExportMenu,
                                onDismissRequest = { showExportMenu = false },
                            ) {
                                ExportFormat.supportedFor(session.family).forEach { format ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(
                                                    R.string.editor_export_format_item,
                                                    format.extension.uppercase(),
                                                ),
                                            )
                                        },
                                        onClick = {
                                            showExportMenu = false
                                            onRequestExport(format)
                                        },
                                    )
                                }
                            }
                        }

                        if (!isCompact) {
                            IconButton(onClick = { onZoomStep(-200) }) {
                                Icon(
                                    Icons.Outlined.ZoomOut,
                                    contentDescription = stringResource(R.string.editor_action_zoom_out),
                                )
                            }
                            Text(
                                text = stringResource(R.string.editor_zoom_percent, uiState.zoomPercent),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            IconButton(onClick = { onZoomStep(200) }) {
                                Icon(
                                    Icons.Outlined.ZoomIn,
                                    contentDescription = stringResource(R.string.editor_action_zoom_in),
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                val nextDeck = if (uiState.activeInspectorSheet == null) {
                                    InspectorDeckType.NAVIGATOR
                                } else {
                                    null
                                }
                                onIntent(EditorIntent.ToggleInspectorDeck(nextDeck))
                            },
                        ) {
                            Icon(
                                Icons.Outlined.Tune,
                                contentDescription = stringResource(R.string.editor_action_inspector),
                                tint = if (uiState.activeInspectorSheet != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }

                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(
                                    imageVector = Icons.Outlined.MoreVert,
                                    contentDescription = stringResource(R.string.editor_action_more),
                                )
                            }
                            DropdownMenu(
                                expanded = showMoreMenu,
                                onDismissRequest = { showMoreMenu = false },
                            ) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.Print, contentDescription = null) },
                                    text = { Text(stringResource(R.string.editor_action_print)) },
                                    enabled = !uiState.isPrinting,
                                    onClick = {
                                        showMoreMenu = false
                                        onIntent(EditorIntent.PrintDocument)
                                    },
                                )
                                if (!session.isReadOnly) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                                        text = { Text(stringResource(R.string.editor_action_encrypt)) },
                                        onClick = {
                                            showMoreMenu = false
                                            showEncryptDialog = true
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.VerifiedUser, contentDescription = null) },
                                    text = { Text(stringResource(R.string.editor_action_signature)) },
                                    onClick = {
                                        showMoreMenu = false
                                        showSignatureSheet = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                R.string.editor_action_macros,
                                                uiState.detectedMacros.size,
                                            ),
                                        )
                                    },
                                    onClick = {
                                        showMoreMenu = false
                                        showMacroSandboxSheet = true
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            uiState.session?.let { session ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        // Above the keyboard when it is open, above the navigation bar otherwise;
                        // sideways clear of a landscape navigation bar / cutout.
                        .windowInsetsPadding(
                            WindowInsets.ime.union(WindowInsets.navigationBars).union(WindowInsets.displayCutout)
                                .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                        ),
                ) {
                    if (isCompact && readySession != null) {
                        if (isCalc) {
                            HorizontalDivider()
                            CalcFormulaBar(
                                calcState = uiState.calcState,
                                isCompact = true,
                                isExpanded = false,
                                isReadOnly = readySession.isReadOnly,
                                onFormulaInputChange = { onIntent(EditorIntent.UpdateFormulaInput(it)) },
                                onCommitFormula = { onIntent(EditorIntent.CommitFormulaBarText(it)) },
                                onCancelFormula = { onIntent(EditorIntent.CancelFormulaEdit) },
                                onNavigateAddress = { onIntent(EditorIntent.NavigateToCellAddress(it)) },
                                onOpenFunctionWizard = { showCalcFunctionWizard = true },
                                onAutoSum = { onIntent(EditorIntent.ExecuteUno(UnoCommand.CALC_AUTO_SUM)) },
                            )
                            if (!readySession.isReadOnly || uiState.calcState.activeChartEditing) {
                                HorizontalDivider()
                                CalcToolbarStrip(
                                    formattingState = uiState.formattingState,
                                    calcState = uiState.calcState,
                                    isReadOnly = readySession.isReadOnly,
                                    onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                    onSelectFreezeMode = { onIntent(EditorIntent.ToggleCalcFreezePanes(it)) },
                                    onExitChartEditing = { onIntent(EditorIntent.ExitInPlaceOle) },
                                )
                            }
                        } else if (isImpressOrDraw && !readySession.isReadOnly) {
                            HorizontalDivider()
                            DrawShapeToolbarStrip(
                                family = readySession.family,
                                formattingState = uiState.formattingState,
                                impressDrawState = uiState.impressDrawState,
                                isReadOnly = readySession.isReadOnly,
                                onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                onToggleBezierMode = { onIntent(EditorIntent.ToggleBezierMode) },
                                onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
                                onStartSlideshow = { onIntent(EditorIntent.StartSlideshow) },
                            )
                        } else if (!isMath && !readySession.isReadOnly) {
                            HorizontalDivider()
                            WriterFormattingBar(
                                formattingState = uiState.formattingState,
                                isReadOnly = readySession.isReadOnly,
                                onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                customFontFamilies = uiState.customFontFamilies,
                            )
                        }
                    }
                    if (isMath && readySession != null) {
                        HorizontalDivider()
                        StarMathEditorPanel(
                            state = uiState.starMathState,
                            isReadOnly = readySession.isReadOnly,
                            compactInline = false,
                            onMarkupChange = { onIntent(EditorIntent.UpdateStarMathMarkup(it)) },
                            onInsertSymbol = { onIntent(EditorIntent.InsertStarMathSymbol(it)) },
                            onApplyMarkup = { onIntent(EditorIntent.CommitStarMathMarkup(it)) },
                            onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                        )
                    }
                    HorizontalDivider()
                    when {
                        isCalc -> {
                            CalcSheetTabBar(
                                parts = session.parts,
                                currentPartIndex = session.currentPartIndex,
                                isReadOnly = session.isReadOnly,
                                onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                                onAddSheet = { name -> onIntent(EditorIntent.AddCalcSheet(name)) },
                                onRenameSheet = { idx, newName -> onIntent(EditorIntent.RenameCalcSheet(idx, newName)) },
                                onDuplicateSheet = { idx -> onIntent(EditorIntent.DuplicateCalcSheet(idx)) },
                                onMoveSheet = { from, to -> onIntent(EditorIntent.MoveCalcSheet(from, to)) },
                                onSetTabColor = { idx, hex -> onIntent(EditorIntent.SetCalcSheetTabColor(idx, hex)) },
                                onToggleProtectSheet = { idx -> onIntent(EditorIntent.ToggleCalcSheetProtection(idx)) },
                                onDeleteSheet = { idx -> onIntent(EditorIntent.DeleteCalcSheet(idx)) },
                            )
                        }
                        isImpressOrDraw && isCompact -> {
                            ImpressCompactSlidePillBar(
                                family = session.family,
                                parts = session.parts,
                                currentPartIndex = session.currentPartIndex,
                                isMasterView = uiState.impressDrawState.isMasterView,
                                isReadOnly = session.isReadOnly,
                                onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                                onAddSlide = { onIntent(EditorIntent.AddSlide) },
                                onDuplicateSlide = { idx -> onIntent(EditorIntent.DuplicateSlide(idx)) },
                                onDeleteSlide = { idx -> onIntent(EditorIntent.DeleteSlide(idx)) },
                                onMoveSlide = { from, to -> onIntent(EditorIntent.MoveSlide(from, to)) },
                                onToggleHideSlide = { idx -> onIntent(EditorIntent.ToggleHideSlide(idx)) },
                                onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
                            )
                        }
                        else -> {
                            SuiteContextualBottomBar(
                                family = session.family,
                                editingContext = uiState.activeContext,
                                parts = session.parts,
                                currentPartIndex = session.currentPartIndex,
                                onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (val phase = uiState.loadingPhase) {
                EditorUiState.LoadingPhase.Initializing -> {
                    LibreLoadingState(message = stringResource(R.string.editor_loading_document))
                }
                is EditorUiState.LoadingPhase.FatalError -> {
                    LibreErrorState(
                        title = stringResource(R.string.editor_error_title),
                        detail = phase.reason ?: stringResource(R.string.editor_error_unknown),
                        onRetry = { onIntent(EditorIntent.RetryOpen) },
                    )
                }
                is EditorUiState.LoadingPhase.PasswordPrompt -> {
                    PasswordPromptDialog(
                        isToModify = phase.isToModify,
                        wrongPassword = phase.wrongPassword,
                        onSubmit = { pw -> onIntent(EditorIntent.SubmitPassword(pw)) },
                        onCancel = { onIntent(EditorIntent.RequestNavigateBack) },
                    )
                }
                EditorUiState.LoadingPhase.Ready -> {
                    val session = uiState.session
                    if (session != null) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            EditorLayout.readOnlyReason(session)?.let { reason -> ReadOnlyNotice(reason) }
                            if (!isCompact) {
                                if (isCalc) {
                                    if (!session.isReadOnly || uiState.calcState.activeChartEditing) {
                                        CalcToolbarStrip(
                                            formattingState = uiState.formattingState,
                                            calcState = uiState.calcState,
                                            isReadOnly = session.isReadOnly,
                                            onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                            onSelectFreezeMode = { onIntent(EditorIntent.ToggleCalcFreezePanes(it)) },
                                            onExitChartEditing = { onIntent(EditorIntent.ExitInPlaceOle) },
                                        )
                                        HorizontalDivider()
                                    }
                                    CalcFormulaBar(
                                        calcState = uiState.calcState,
                                        isCompact = false,
                                        isExpanded = isExpanded,
                                        isReadOnly = session.isReadOnly,
                                        onFormulaInputChange = { onIntent(EditorIntent.UpdateFormulaInput(it)) },
                                        onCommitFormula = { onIntent(EditorIntent.CommitFormulaBarText(it)) },
                                        onCancelFormula = { onIntent(EditorIntent.CancelFormulaEdit) },
                                        onNavigateAddress = { onIntent(EditorIntent.NavigateToCellAddress(it)) },
                                        onOpenFunctionWizard = { showCalcFunctionWizard = true },
                                        onAutoSum = { onIntent(EditorIntent.ExecuteUno(UnoCommand.CALC_AUTO_SUM)) },
                                    )
                                    HorizontalDivider()
                                } else if (isImpressOrDraw) {
                                    DrawShapeToolbarStrip(
                                        family = session.family,
                                        formattingState = uiState.formattingState,
                                        impressDrawState = uiState.impressDrawState,
                                        isReadOnly = session.isReadOnly,
                                        onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                        onToggleBezierMode = { onIntent(EditorIntent.ToggleBezierMode) },
                                        onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
                                        onStartSlideshow = { onIntent(EditorIntent.StartSlideshow) },
                                    )
                                    HorizontalDivider()
                                } else if (!isMath && !session.isReadOnly) {
                                    WriterFormattingBar(
                                        formattingState = uiState.formattingState,
                                        isReadOnly = session.isReadOnly,
                                        onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                        customFontFamilies = uiState.customFontFamilies,
                                    )
                                    HorizontalDivider()
                                }
                            }

                            val showInPlaceOleBar = (!isMath && uiState.activeContext == EditingContext.EMBEDDED_MATH) ||
                                (!isCalc && uiState.activeContext == EditingContext.EMBEDDED_CHART) ||
                                uiState.activeContext == EditingContext.WRITER_TABLE
                            if (showInPlaceOleBar) {
                                InPlaceOleContextualBar(
                                    editingContext = uiState.activeContext,
                                    starMathState = uiState.starMathState,
                                    isReadOnly = session.isReadOnly,
                                    onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                    onMathMarkupChange = { onIntent(EditorIntent.UpdateStarMathMarkup(it)) },
                                    onInsertMathSymbol = { onIntent(EditorIntent.InsertStarMathSymbol(it)) },
                                    onApplyMathMarkup = { onIntent(EditorIntent.CommitStarMathMarkup(it)) },
                                    onExitOleEditing = { onIntent(EditorIntent.ExitInPlaceOle) },
                                )
                                HorizontalDivider()
                            }

                            uiState.searchBarState?.let { searchState ->
                                WriterFindReplaceBar(
                                    state = searchState,
                                    isReadOnly = session.isReadOnly,
                                    onQueryChange = { onIntent(EditorIntent.UpdateSearchQuery(it)) },
                                    onReplaceQueryChange = { onIntent(EditorIntent.UpdateReplaceQuery(it)) },
                                    onToggleReplaceExpanded = { onIntent(EditorIntent.ToggleReplaceExpanded) },
                                    onToggleMatchCase = { onIntent(EditorIntent.ToggleSearchMatchCase) },
                                    onToggleRegex = { onIntent(EditorIntent.ToggleSearchRegex) },
                                    onFindPrevious = { onIntent(EditorIntent.ExecuteSearch(backward = true)) },
                                    onFindNext = { onIntent(EditorIntent.ExecuteSearch(backward = false)) },
                                    onReplaceCurrent = { onIntent(EditorIntent.ExecuteReplace(replaceAll = false)) },
                                    onReplaceAll = { onIntent(EditorIntent.ExecuteReplace(replaceAll = true)) },
                                    onClose = { onIntent(EditorIntent.ToggleSearchBar) },
                                )
                                HorizontalDivider()
                            }

                            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                if (isImpressOrDraw && !isCompact) {
                                    ImpressSlideSorterPanel(
                                        family = session.family,
                                        parts = session.parts,
                                        currentPartIndex = session.currentPartIndex,
                                        selectedSlideIndices = uiState.impressDrawState.selectedSlideIndices,
                                        isMasterView = uiState.impressDrawState.isMasterView,
                                        isExpanded = isExpanded,
                                        isReadOnly = session.isReadOnly,
                                        onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                                        onToggleSelectSlide = { idx -> onIntent(EditorIntent.ToggleSlideSelection(idx)) },
                                        onAddSlide = { onIntent(EditorIntent.AddSlide) },
                                        onDuplicateSlide = { idx -> onIntent(EditorIntent.DuplicateSlide(idx)) },
                                        onDeleteSlide = { idx -> onIntent(EditorIntent.DeleteSlide(idx)) },
                                        onMoveSlide = { from, to -> onIntent(EditorIntent.MoveSlide(from, to)) },
                                        onToggleHideSlide = { idx -> onIntent(EditorIntent.ToggleHideSlide(idx)) },
                                        onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
                                    )
                                    VerticalDivider()
                                }
                                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                    canvasSlot(session)
                                }
                                if (isExpanded && uiState.activeInspectorSheet != null) {
                                    VerticalDivider()
                                    when {
                                        isCalc -> CalcInspectorDecks(
                                            activeDeck = uiState.activeInspectorSheet,
                                            session = session,
                                            calcState = uiState.calcState,
                                            zoomPercent = uiState.zoomPercent,
                                            showZoomControls = false,
                                            activeSidebarJsDialog = uiState.activeSidebarJsDialog,
                                            comments = uiState.comments,
                                            selectedCommentId = uiState.selectedCommentId,
                                            trackChangesState = uiState.trackChangesState,
                                            onSelectDeck = { onIntent(EditorIntent.SelectInspectorDeck(it)) },
                                            onZoomStep = onZoomStep,
                                            onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                                            onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                            onSelectFreezeMode = { onIntent(EditorIntent.ToggleCalcFreezePanes(it)) },
                                            onJsDialogAction = { dialogId, widgetId, action, data ->
                                                onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
                                            },
                                            onAddComment = { onIntent(EditorIntent.AddComment(it)) },
                                            onReplyComment = { parentId, text ->
                                                onIntent(EditorIntent.ReplyToComment(parentId, text))
                                            },
                                            onResolveComment = { onIntent(EditorIntent.ResolveComment(it)) },
                                            onDeleteComment = { onIntent(EditorIntent.DeleteComment(it)) },
                                            onRequestCompareDocument = onRequestCompareDocument,
                                            modifier = Modifier
                                                .width(340.dp)
                                                .fillMaxHeight(),
                                        )
                                        isImpressOrDraw -> ImpressDrawInspectorDecks(
                                            activeDeck = uiState.activeInspectorSheet,
                                            session = session,
                                            impressDrawState = uiState.impressDrawState,
                                            zoomPercent = uiState.zoomPercent,
                                            showZoomControls = false,
                                            activeSidebarJsDialog = uiState.activeSidebarJsDialog,
                                            comments = uiState.comments,
                                            selectedCommentId = uiState.selectedCommentId,
                                            trackChangesState = uiState.trackChangesState,
                                            onSelectDeck = { onIntent(EditorIntent.SelectInspectorDeck(it)) },
                                            onZoomStep = onZoomStep,
                                            onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                                            onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                            onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
                                            onApplyTransition = { id, dur ->
                                                onIntent(EditorIntent.ApplySlideTransition(id, dur))
                                            },
                                            onAddDrawLayer = { onIntent(EditorIntent.AddDrawLayer(it)) },
                                            onSelectDrawLayer = { onIntent(EditorIntent.SelectDrawLayer(it)) },
                                            onToggleDrawLayerVisibility = { onIntent(EditorIntent.ToggleDrawLayerVisibility(it)) },
                                            onDeleteDrawLayer = { onIntent(EditorIntent.DeleteDrawLayer(it)) },
                                            onJsDialogAction = { dialogId, widgetId, action, data ->
                                                onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
                                            },
                                            onAddComment = { onIntent(EditorIntent.AddComment(it)) },
                                            onReplyComment = { parentId, text ->
                                                onIntent(EditorIntent.ReplyToComment(parentId, text))
                                            },
                                            onResolveComment = { onIntent(EditorIntent.ResolveComment(it)) },
                                            onDeleteComment = { onIntent(EditorIntent.DeleteComment(it)) },
                                            onRequestCompareDocument = onRequestCompareDocument,
                                            modifier = Modifier
                                                .width(340.dp)
                                                .fillMaxHeight(),
                                        )
                                        else -> WriterInspectorDecks(
                                            activeDeck = uiState.activeInspectorSheet,
                                            session = session,
                                            zoomPercent = uiState.zoomPercent,
                                            showZoomControls = false,
                                            activeSidebarJsDialog = uiState.activeSidebarJsDialog,
                                            comments = uiState.comments,
                                            selectedCommentId = uiState.selectedCommentId,
                                            trackChangesState = uiState.trackChangesState,
                                            onSelectDeck = { onIntent(EditorIntent.SelectInspectorDeck(it)) },
                                            onZoomStep = onZoomStep,
                                            onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                                            onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                            onJsDialogAction = { dialogId, widgetId, action, data ->
                                                onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
                                            },
                                            onAddComment = { onIntent(EditorIntent.AddComment(it)) },
                                            onReplyComment = { parentId, text ->
                                                onIntent(EditorIntent.ReplyToComment(parentId, text))
                                            },
                                            onResolveComment = { onIntent(EditorIntent.ResolveComment(it)) },
                                            onDeleteComment = { onIntent(EditorIntent.DeleteComment(it)) },
                                            onRequestCompareDocument = onRequestCompareDocument,
                                            modifier = Modifier
                                                .width(340.dp)
                                                .fillMaxHeight(),
                                        )
                                    }
                                }
                            }
                        }

                        if (!isExpanded && uiState.activeInspectorSheet != null) {
                            ModalBottomSheet(
                                onDismissRequest = { onIntent(EditorIntent.ToggleInspectorDeck(null)) },
                            ) {
                                when {
                                    isCalc -> CalcInspectorDecks(
                                        activeDeck = uiState.activeInspectorSheet,
                                        session = session,
                                        calcState = uiState.calcState,
                                        zoomPercent = uiState.zoomPercent,
                                        showZoomControls = isCompact,
                                        activeSidebarJsDialog = uiState.activeSidebarJsDialog,
                                        comments = uiState.comments,
                                        selectedCommentId = uiState.selectedCommentId,
                                        trackChangesState = uiState.trackChangesState,
                                        onSelectDeck = { onIntent(EditorIntent.SelectInspectorDeck(it)) },
                                        onZoomStep = onZoomStep,
                                        onSelectPart = { idx ->
                                            onIntent(EditorIntent.SelectPart(idx))
                                            onIntent(EditorIntent.ToggleInspectorDeck(null))
                                        },
                                        onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                        onSelectFreezeMode = { onIntent(EditorIntent.ToggleCalcFreezePanes(it)) },
                                        onJsDialogAction = { dialogId, widgetId, action, data ->
                                            onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
                                        },
                                        onAddComment = { onIntent(EditorIntent.AddComment(it)) },
                                        onReplyComment = { parentId, text ->
                                            onIntent(EditorIntent.ReplyToComment(parentId, text))
                                        },
                                        onResolveComment = { onIntent(EditorIntent.ResolveComment(it)) },
                                        onDeleteComment = { onIntent(EditorIntent.DeleteComment(it)) },
                                        onRequestCompareDocument = onRequestCompareDocument,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = LibreSpacing.lg),
                                    )
                                    isImpressOrDraw -> ImpressDrawInspectorDecks(
                                        activeDeck = uiState.activeInspectorSheet,
                                        session = session,
                                        impressDrawState = uiState.impressDrawState,
                                        zoomPercent = uiState.zoomPercent,
                                        showZoomControls = isCompact,
                                        activeSidebarJsDialog = uiState.activeSidebarJsDialog,
                                        comments = uiState.comments,
                                        selectedCommentId = uiState.selectedCommentId,
                                        trackChangesState = uiState.trackChangesState,
                                        onSelectDeck = { onIntent(EditorIntent.SelectInspectorDeck(it)) },
                                        onZoomStep = onZoomStep,
                                        onSelectPart = { idx ->
                                            onIntent(EditorIntent.SelectPart(idx))
                                            onIntent(EditorIntent.ToggleInspectorDeck(null))
                                        },
                                        onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                        onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
                                        onApplyTransition = { id, dur ->
                                            onIntent(EditorIntent.ApplySlideTransition(id, dur))
                                        },
                                        onAddDrawLayer = { onIntent(EditorIntent.AddDrawLayer(it)) },
                                        onSelectDrawLayer = { onIntent(EditorIntent.SelectDrawLayer(it)) },
                                        onToggleDrawLayerVisibility = { onIntent(EditorIntent.ToggleDrawLayerVisibility(it)) },
                                        onDeleteDrawLayer = { onIntent(EditorIntent.DeleteDrawLayer(it)) },
                                        onJsDialogAction = { dialogId, widgetId, action, data ->
                                            onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
                                        },
                                        onAddComment = { onIntent(EditorIntent.AddComment(it)) },
                                        onReplyComment = { parentId, text ->
                                            onIntent(EditorIntent.ReplyToComment(parentId, text))
                                        },
                                        onResolveComment = { onIntent(EditorIntent.ResolveComment(it)) },
                                        onDeleteComment = { onIntent(EditorIntent.DeleteComment(it)) },
                                        onRequestCompareDocument = onRequestCompareDocument,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = LibreSpacing.lg),
                                    )
                                    else -> WriterInspectorDecks(
                                        activeDeck = uiState.activeInspectorSheet,
                                        session = session,
                                        zoomPercent = uiState.zoomPercent,
                                        showZoomControls = isCompact,
                                        activeSidebarJsDialog = uiState.activeSidebarJsDialog,
                                        comments = uiState.comments,
                                        selectedCommentId = uiState.selectedCommentId,
                                        trackChangesState = uiState.trackChangesState,
                                        onSelectDeck = { onIntent(EditorIntent.SelectInspectorDeck(it)) },
                                        onZoomStep = onZoomStep,
                                        onSelectPart = { idx ->
                                            onIntent(EditorIntent.SelectPart(idx))
                                            onIntent(EditorIntent.ToggleInspectorDeck(null))
                                        },
                                        onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                                        onJsDialogAction = { dialogId, widgetId, action, data ->
                                            onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
                                        },
                                        onAddComment = { onIntent(EditorIntent.AddComment(it)) },
                                        onReplyComment = { parentId, text ->
                                            onIntent(EditorIntent.ReplyToComment(parentId, text))
                                        },
                                        onResolveComment = { onIntent(EditorIntent.ResolveComment(it)) },
                                        onDeleteComment = { onIntent(EditorIntent.DeleteComment(it)) },
                                        onRequestCompareDocument = onRequestCompareDocument,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = LibreSpacing.lg),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (showCalcFunctionWizard && isCalc) {
                CalcFunctionWizardSheet(
                    onSelectFunction = { spec ->
                        onIntent(EditorIntent.InsertCalcFunctionTemplate(spec.name))
                    },
                    onOpenNativeFunctionDialog = {
                        onIntent(EditorIntent.ExecuteUno(UnoCommand.CALC_FUNCTION_DIALOG))
                    },
                    onDismiss = { showCalcFunctionWizard = false },
                )
            }

            uiState.activeModalJsDialog?.let { payload ->
                JsDialogModalHost(
                    payload = payload,
                    isCompact = isCompact,
                    onWidgetAction = { dialogId, widgetId, action, data ->
                        onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
                    },
                    onDismiss = { dialogId -> onIntent(EditorIntent.DismissJsDialog(dialogId)) },
                )
            }

            if (showEncryptDialog) {
                EncryptDocumentDialog(
                    onConfirmPassword = { pw ->
                        showEncryptDialog = false
                        onIntent(EditorIntent.SaveEncryptedCopy(pw))
                    },
                    onDismiss = { showEncryptDialog = false },
                )
            }

            if (showSignatureSheet) {
                DigitalSignatureSheet(
                    securityState = uiState.securityState,
                    isReadOnly = uiState.session?.isReadOnly == true,
                    onSignDocument = { signer ->
                        onIntent(EditorIntent.SignDocumentWithX509(signer))
                    },
                    onOpenNativeSignatureDialog = {
                        showSignatureSheet = false
                        onIntent(EditorIntent.ExecuteUno(UnoCommand.SIGNATURE_DIALOG))
                    },
                    onDismiss = { showSignatureSheet = false },
                )
            }

            if (showMacroSandboxSheet) {
                MacroSandboxSheet(
                    macros = uiState.detectedMacros,
                    policy = uiState.macroPolicy,
                    onChangePolicy = { onIntent(EditorIntent.SetMacroPolicy(it)) },
                    onApproveAndRun = { macro ->
                        showMacroSandboxSheet = false
                        onIntent(EditorIntent.ApproveAndRunMacro(macro))
                    },
                    onDismiss = { showMacroSandboxSheet = false },
                )
            }

            uiState.activeConflict?.let { conflict ->
                SyncConflictDialog(
                    conflict = conflict,
                    onCompareNow = { onIntent(EditorIntent.ResolveConflictByCompare) },
                    onDismiss = { onIntent(EditorIntent.DismissConflictDialog) },
                )
            }
        }
    }
}

@Composable
private fun SyncStatusPill(
    syncStatus: SyncBadgeState,
    modifier: Modifier = Modifier,
) {
    val (labelRes, containerColor, contentColor) = when (syncStatus) {
        SyncBadgeState.SAVED -> Triple(
            R.string.editor_sync_saved,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        SyncBadgeState.SYNCING -> Triple(
            R.string.editor_sync_syncing,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        SyncBadgeState.OFFLINE_QUEUED -> Triple(
            R.string.editor_sync_offline_queued,
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SyncBadgeState.CONFLICT -> Triple(
            R.string.editor_sync_conflict,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        else -> Triple(
            R.string.editor_sync_modified,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }

    Surface(
        modifier = modifier.semantics {
            liveRegion = LiveRegionMode.Polite
        },
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = LibreSpacing.xs, vertical = 2.dp),
        )
    }
}

@Composable
private fun PasswordPromptDialog(
    isToModify: Boolean,
    wrongPassword: Boolean,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                text = stringResource(
                    if (isToModify) R.string.editor_password_to_modify_title else R.string.editor_password_title,
                ),
            )
        },
        text = {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                placeholder = { Text(text = stringResource(R.string.editor_password_hint)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                isError = wrongPassword,
                supportingText = if (wrongPassword) {
                    { Text(text = stringResource(R.string.editor_password_wrong)) }
                } else {
                    null
                },
            )
        },
        confirmButton = {
            Button(onClick = { onSubmit(password) }) {
                Text(text = stringResource(R.string.editor_password_confirm))
            }
        },
    )
}

private fun samplePreviewUiState(
    inspectorOpen: Boolean = false,
    searchOpen: Boolean = false,
): EditorUiState {
    val sampleSession = DocumentSession(
        sessionId = SessionId("preview"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///sample.odt"),
        workingFilePath = "/tmp/sample.odt",
        displayName = "Architecture_Spec.odt",
        mimeType = "application/vnd.oasis.opendocument.text",
        family = DocumentFamily.WRITER,
        pageOrPartCount = 2,
        currentPartIndex = 0,
        parts = listOf(DocumentPart(0, "Page 1", "h0"), DocumentPart(1, "Page 2", "h1")),
        documentSizeTwips = TwipRect.A4_PAGE,
        isReadOnly = false,
        isModified = true,
        signatureState = SignatureState.NONE,
    )
    return EditorUiState(
        loadingPhase = EditorUiState.LoadingPhase.Ready,
        session = sampleSession,
        formattingState = FormattingToolbarState(
            isBold = true,
            canUndo = true,
            fontName = "Noto Sans KR",
            fontSizePt = 12f,
            alignment = TextAlignment.LEFT,
        ),
        syncStatus = SyncBadgeState.MODIFIED_LOCAL,
        searchBarState = if (searchOpen) SearchBarState(query = "Libre.*", useRegex = true, matchCount = 3) else null,
        activeInspectorSheet = if (inspectorOpen) InspectorDeckType.PROPERTIES else null,
    )
}

@Preview(showBackground = true, widthDp = 412, heightDp = 760)
@Composable
private fun EditorScreenCompactPreview() {
    LibreTheme {
        EditorScreen(
            uiState = samplePreviewUiState(searchOpen = true),
            widthSizeClass = WindowWidthSizeClass.Compact,
            snackbarHostState = remember { SnackbarHostState() },
            onIntent = {},
            onRequestExport = {},
            onRequestCompareDocument = {},
            onZoomStep = {},
            canvasSlot = {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "HardwareBuffer Tile Viewport Preview")
                }
            },
        )
    }
}

@Preview(showBackground = true, widthDp = 1024, heightDp = 640)
@Composable
private fun EditorScreenExpandedPreview() {
    LibreTheme {
        EditorScreen(
            uiState = samplePreviewUiState(inspectorOpen = true),
            widthSizeClass = WindowWidthSizeClass.Expanded,
            snackbarHostState = remember { SnackbarHostState() },
            onIntent = {},
            onRequestExport = {},
            onRequestCompareDocument = {},
            onZoomStep = {},
            canvasSlot = {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "Tablet Adaptive Ribbon + Multi-Deck Inspector Preview")
                }
            },
        )
    }
}

/** Why the document cannot be edited, so a read-only session never looks like a broken editor. */
@Composable
private fun ReadOnlyNotice(reason: EditorLayout.ReadOnlyReason) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(
                when (reason) {
                    EditorLayout.ReadOnlyReason.PREVIEW_ENGINE -> R.string.editor_read_only_preview_engine
                    EditorLayout.ReadOnlyReason.ORIGIN_NOT_WRITABLE -> R.string.editor_read_only_origin
                },
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
        )
    }
}
