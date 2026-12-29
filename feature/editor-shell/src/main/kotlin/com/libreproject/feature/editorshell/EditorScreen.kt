package com.libreproject.feature.editorshell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreErrorState
import com.libreproject.core.designsystem.LibreLoadingState
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import com.libreproject.feature.suite.LocalCommentDrafts
import com.libreproject.feature.suite.calc.nextSheetName
import com.libreproject.feature.suite.impress.ImpressSlideshowOverlay
import com.libreproject.feature.suite.rememberCommentDrafts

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
    onRequestSaveAs: (ExportFormat) -> Unit = onRequestExport,
    onRequestInsertImage: () -> Unit = {},
    onRequestPickPkcs12Certificate: () -> Unit = {},
    onRequestPickKeyChainCertificate: () -> Unit = {},
    pendingPkcs12CertificateUri: DocumentUri? = null,
    onConsumePendingPkcs12Uri: () -> Unit = {},
    onZoomReset: () -> Unit = {},
    saveAsTrigger: Int = 0,
    /** Bumped by Ctrl+K and the canvas context menu to open the native hyperlink dialog. */
    hyperlinkTrigger: Int = 0,
    /** Bumped by Ctrl+/ to open the list of keyboard shortcuts. */
    shortcutHelpTrigger: Int = 0,
    onRequestEditAsCopy: () -> Unit = {},
    /** Slide thumbnails (sorter, navigator): rendered at background priority. */
    renderPartImage: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = { _, _ -> null },
    /** The slideshow stage and its next-slide preview: rendered ahead of thumbnails. */
    renderSlideImage: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = renderPartImage,
    /** Ends the app and starts it again: the way out when the engine hangs. */
    onRestartApp: () -> Unit = {},
    /** Lay the slideshow presenter console beside the slide (wide or short windows). */
    presenterSideBySide: Boolean = widthSizeClass == WindowWidthSizeClass.Expanded,
) {
    val isCompact = widthSizeClass == WindowWidthSizeClass.Compact
    val isExpanded = widthSizeClass == WindowWidthSizeClass.Expanded
    val dialogs = remember { EditorDialogState() }
    // Out here so that a slideshow in between does not cost what was written.
    val commentDrafts = rememberCommentDrafts(uiState.session?.originUri?.raw)

    LaunchedEffect(saveAsTrigger) {
        if (saveAsTrigger > 0) {
            dialogs.showSaveAsSheet = true
        }
    }
    LaunchedEffect(hyperlinkTrigger) {
        if (hyperlinkTrigger > 0 && uiState.session?.isReadOnly == false) {
            dialogs.showHyperlinkDialog = true
        }
    }
    LaunchedEffect(shortcutHelpTrigger) {
        if (shortcutHelpTrigger > 0) {
            dialogs.showShortcutHelp = true
        }
    }
    LaunchedEffect(pendingPkcs12CertificateUri) {
        if (pendingPkcs12CertificateUri != null) {
            dialogs.pendingPkcs12Uri = pendingPkcs12CertificateUri
            onConsumePendingPkcs12Uri()
        }
    }

    // Reads the session when an action runs. Capturing uiState would make this a new lambda on every
    // state change (each cursor move), and the whole menu bar would run again with it.
    val latestSession by rememberUpdatedState(uiState.session)
    // A PDF has options to choose before its target is.
    val requestExport: (ExportFormat) -> Unit = { format ->
        if (format == ExportFormat.PDF) dialogs.pdfPurpose = PdfPurpose.SAVE else onRequestExport(format)
    }
    val dispatchMenuAction: (LibreMenuAction) -> Unit = { action ->
        val session = latestSession
        when (action) {
            is LibreMenuAction.Uno -> onIntent(EditorIntent.ExecuteUno(action.command, action.args))
            LibreMenuAction.Save -> onIntent(EditorIntent.SaveToOrigin)
            LibreMenuAction.OpenSaveAsSheet -> dialogs.showSaveAsSheet = true
            LibreMenuAction.OpenRenameDialog -> dialogs.showRenameDialog = true
            LibreMenuAction.OpenSaveAsTemplateDialog -> dialogs.showSaveAsTemplateDialog = true
            is LibreMenuAction.QuickExport -> requestExport(action.format)
            LibreMenuAction.ShareDocument -> onIntent(EditorIntent.ShareDocument)
            LibreMenuAction.OpenSharePdfDialog -> dialogs.pdfPurpose = PdfPurpose.SHARE
            LibreMenuAction.Print -> onIntent(EditorIntent.PrintDocument)
            LibreMenuAction.OpenEncryptDialog -> dialogs.showEncryptDialog = true
            LibreMenuAction.OpenRemovePasswordDialog -> dialogs.showRemovePasswordDialog = true
            LibreMenuAction.OpenSignatureSheet -> dialogs.showSignatureSheet = true
            LibreMenuAction.ToggleSearchBar -> onIntent(EditorIntent.ToggleSearchBar)
            LibreMenuAction.CompareDocument -> onRequestCompareDocument()
            LibreMenuAction.PickImageToInsert -> onRequestInsertImage()
            is LibreMenuAction.ZoomDelta -> onZoomStep(action.deltaMilli)
            LibreMenuAction.ZoomReset -> onZoomReset()
            is LibreMenuAction.OpenInspector -> onIntent(EditorIntent.SelectInspectorDeck(action.deck))
            is LibreMenuAction.CalcFreeze -> onIntent(EditorIntent.ToggleCalcFreezePanes(action.mode))
            LibreMenuAction.OpenCalcFunctionWizard -> dialogs.openFunctionWizard()
            LibreMenuAction.AddCalcSheet -> {
                onIntent(EditorIntent.AddCalcSheet(nextSheetName(session?.parts.orEmpty().map { it.name })))
            }
            LibreMenuAction.AddSlide -> onIntent(EditorIntent.AddSlide)
            LibreMenuAction.DuplicateCurrentSlide -> session?.let { onIntent(EditorIntent.DuplicateSlide(it.currentPartIndex)) }
            LibreMenuAction.DeleteCurrentSlide -> session?.let { onIntent(EditorIntent.DeleteSlide(it.currentPartIndex)) }
            LibreMenuAction.ToggleHideCurrentSlide -> session?.let { onIntent(EditorIntent.ToggleHideSlide(it.currentPartIndex)) }
            is LibreMenuAction.SlideView -> onIntent(EditorIntent.SetSlideViewMode(action.mode))
            LibreMenuAction.ToggleBezierMode -> onIntent(EditorIntent.ToggleBezierMode)
            LibreMenuAction.ToggleObjectRotateMode -> onIntent(EditorIntent.ToggleObjectRotateMode)
            LibreMenuAction.StartSlideshow -> onIntent(EditorIntent.StartSlideshow)
            LibreMenuAction.OpenInsertTableDialog -> dialogs.showInsertTableDialog = true
            LibreMenuAction.OpenHyperlinkDialog -> dialogs.showHyperlinkDialog = true
            LibreMenuAction.OpenSpecialCharacterDialog -> dialogs.showSpecialCharacterDialog = true
            LibreMenuAction.OpenBookmarkDialog -> dialogs.showBookmarkDialog = true
            LibreMenuAction.OpenPageSetupDialog -> dialogs.showPageSetupDialog = true
            LibreMenuAction.OpenShortcutHelp -> dialogs.showShortcutHelp = true
            LibreMenuAction.StartViewMode -> onIntent(EditorIntent.SetViewMode(enabled = true))
            LibreMenuAction.OpenReadingView -> onIntent(EditorIntent.OpenReadingView)
            LibreMenuAction.OpenCalcSortDialog -> dialogs.showCalcSortDialog = true
            LibreMenuAction.UnprotectCurrentSheet ->
                session?.let { onIntent(EditorIntent.UnprotectCalcSheet(it.currentPartIndex)) }
        }
    }

    if (uiState.isEngineStalled) {
        EngineStalledDialog(
            onKeepWaiting = { onIntent(EditorIntent.KeepWaitingForEngine) },
            onRestartApp = onRestartApp,
        )
    }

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
            onTickTimer = { onIntent(EditorIntent.TickSlideshowTimer(it)) },
            onToggleLaser = { onIntent(EditorIntent.ToggleSlideshowLaser) },
            onToggleInk = { onIntent(EditorIntent.ToggleSlideshowInk) },
            onSelectInkColor = { onIntent(EditorIntent.SelectSlideshowInkColor(it)) },
            onAppendInkStroke = { slideHash, stroke ->
                onIntent(EditorIntent.AppendSlideshowInkStroke(slideHash, stroke))
            },
            onClearInk = { onIntent(EditorIntent.ClearSlideshowInk(it)) },
            onUpdateSpeakerNotes = { slideHash, notes ->
                onIntent(EditorIntent.UpdateSpeakerNotes(slideHash, notes))
            },
            onExternalDisplayChanged = { onIntent(EditorIntent.UpdateExternalDisplayName(it)) },
            onExitSlideshow = { onIntent(EditorIntent.StopSlideshow) },
            onToggleCover = { onIntent(EditorIntent.ToggleSlideshowCover) },
            onTogglePicker = { onIntent(EditorIntent.ToggleSlideshowPicker) },
            modifier = modifier,
            isReadOnly = activeSession.isReadOnly,
            onEditDocumentNotes = { partIdx -> onIntent(EditorIntent.EditSlideNotesInDocument(partIdx)) },
            slideAspectRatio = activeSession.documentSizeTwips.let { size ->
                if (size.isEmpty) 16f / 9f else size.width.value.toFloat() / size.height.value.toFloat()
            },
            loadSlideImage = renderSlideImage,
        )
        return
    }

    CompositionLocalProvider(LocalCommentDrafts provides commentDrafts) {
        BoxWithConstraints(modifier = modifier.fillMaxSize()) {
            // Usable height = window minus status/navigation bars and the soft keyboard.
            val density = LocalDensity.current
            val systemBars = WindowInsets.systemBars
            val reservedBottomPx = maxOf(WindowInsets.ime.getBottom(density), systemBars.getBottom(density))
            val usableHeight = maxHeight - with(density) { (systemBars.getTop(density) + reservedBottomPx).toDp() }
            val condensed = EditorLayout.isChromeCondensed(usableHeight)
            var ribbonCollapsedByUser by rememberSaveable { mutableStateOf(false) }
            var ribbonRevealedWhileCondensed by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(condensed) { ribbonRevealedWhileCondensed = false }
            val showRibbon = EditorLayout.isRibbonVisible(condensed, ribbonCollapsedByUser, ribbonRevealedWhileCondensed)
            val readySession = uiState.session?.takeIf { uiState.loadingPhase == EditorUiState.LoadingPhase.Ready }

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    Column {
                        EditorTopBar(
                            uiState = uiState,
                            isCompact = isCompact,
                            actions = EditorLayout.topBarActions(
                                width = widthSizeClass,
                                isReadOnly = uiState.session?.isReadOnly ?: false,
                                canSearch = uiState.session?.family != DocumentFamily.MATH,
                            ),
                            condensed = condensed,
                            dialogs = dialogs,
                            onIntent = onIntent,
                            onRequestExport = requestExport,
                            onZoomStep = onZoomStep,
                        )
                        // Desktop menu bar sits in the top bar slot, physically apart from the canvas.
                        if (!isCompact && readySession != null) {
                            LibreMenuBar(
                                family = readySession.family,
                                isReadOnly = readySession.isReadOnly,
                                isExporting = uiState.isExporting,
                                isPrinting = uiState.isPrinting,
                                onAction = dispatchMenuAction,
                                isPasswordEncrypted = uiState.securityState.isPasswordEncrypted,
                                isOriginRenameable = uiState.isOriginRenameable,
                                isRibbonVisible = showRibbon,
                                onToggleRibbon = {
                                    if (condensed) {
                                        ribbonRevealedWhileCondensed = !ribbonRevealedWhileCondensed
                                    } else {
                                        ribbonCollapsedByUser = !ribbonCollapsedByUser
                                    }
                                },
                            )
                            HorizontalDivider()
                        }
                    }
                },
                bottomBar = {
                    uiState.session?.let { session ->
                        EditorBottomChrome(
                            uiState = uiState,
                            session = session,
                            isCompact = isCompact,
                            showCalcToolbar = !condensed,
                            onIntent = onIntent,
                            onOpenFunctionWizard = dialogs::openFunctionWizard,
                            renderPartImage = renderPartImage,
                        )
                    }
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .clipToBounds(),
                ) {
                    when (val phase = uiState.loadingPhase) {
                        EditorUiState.LoadingPhase.Initializing -> {
                            LibreLoadingState(message = stringResource(R.string.editor_loading_document))
                        }
                        is EditorUiState.LoadingPhase.FatalError -> {
                            LibreErrorState(
                                title = stringResource(R.string.editor_error_title),
                                detail = phase.reasonRes?.let { stringResource(it) }
                                    ?: phase.reason
                                    ?: stringResource(R.string.editor_error_unknown),
                                onRetry = { onIntent(EditorIntent.RetryOpen) },
                            )
                        }
                        is EditorUiState.LoadingPhase.PasswordPrompt -> {
                            PasswordPromptDialog(
                                isToModify = phase.isToModify,
                                wrongPassword = phase.wrongPassword,
                                onSubmit = { pw -> onIntent(EditorIntent.SubmitPassword(pw)) },
                                onCancel = { onIntent(EditorIntent.RequestNavigateBack) },
                                onOpenReadOnly = { onIntent(EditorIntent.OpenReadOnlyWithoutModifyPassword) },
                            )
                        }
                        EditorUiState.LoadingPhase.Closed -> {
                            // Host Activity is finishing; keep screen clear without a spinner lock.
                        }
                        EditorUiState.LoadingPhase.Ready -> {
                            val session = uiState.session
                            if (session != null) {
                                EditorAdaptiveWorkspace(
                                    uiState = uiState,
                                    session = session,
                                    isCompact = isCompact,
                                    isExpanded = isExpanded,
                                    onIntent = onIntent,
                                    onZoomStep = onZoomStep,
                                    onRequestCompareDocument = onRequestCompareDocument,
                                    onRequestEditAsCopy = onRequestEditAsCopy,
                                    onOpenFunctionWizard = dialogs::openFunctionWizard,
                                    showRibbon = showRibbon,
                                    renderPartImage = renderPartImage,
                                    canvasSlot = canvasSlot,
                                )
                            }
                        }
                    }

                    EditorProgressBar(uiState, modifier = Modifier.align(Alignment.TopCenter))

                    EditorSheetsAndDialogs(
                        uiState = uiState,
                        isCompact = isCompact,
                        dialogs = dialogs,
                        onIntent = onIntent,
                        onSelectSaveAs = onRequestSaveAs,
                        onSelectExport = requestExport,
                        onPickPdfTarget = { onRequestExport(ExportFormat.PDF) },
                        onPickPkcs12Certificate = onRequestPickPkcs12Certificate,
                        onPickKeyChainCertificate = onRequestPickKeyChainCertificate,
                        onMenuAction = dispatchMenuAction,
                    )
                }
            }

            if (uiState.isClosing) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f))
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        tonalElevation = 6.dp,
                        shadowElevation = 8.dp,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = LibreSpacing.lg, vertical = LibreSpacing.md),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = stringResource(R.string.editor_closing_saving),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }
    }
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
                    Text(text = "Tile Viewport Preview")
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
