package com.libreproject.feature.editorshell

import android.app.Activity
import android.content.ContextWrapper
import android.security.KeyChain
import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libreproject.core.canvas.rememberCanvasInputBridge
import com.libreproject.core.canvas.rememberViewportController
import com.libreproject.core.data.showShareSheet
import com.libreproject.core.designsystem.CollectSideEffects
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EditorRoute(
    documentUri: DocumentUri,
    widthSizeClass: WindowWidthSizeClass,
    onCloseDocument: () -> Unit,
    heightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium,
    onActiveDocumentChanged: (DocumentUri, String) -> Unit = { _, _ -> },
    isOpenInAnotherWindow: (DocumentUri) -> Boolean = { false },
    onSecureScreenRequiredChanged: (Boolean) -> Unit = {},
    /** The document was just made: it opens for editing, whatever the setting. */
    startsEditing: Boolean = false,
    onRestartApp: () -> Unit = {},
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

    // The canvas orders its own events after the typed text already.
    val sendCanvasIntent: (EditorIntent) -> Unit = remember(viewModel) { { intent -> viewModel.onIntent(intent) } }

    // Keyboard focus goes back to the document whenever a sheet, dialog, search bar or formula edit
    // that had taken it closes, so a hardware keyboard keeps typing into the document.
    val chromeOverlayOpen = uiState.activeInspectorSheet != null ||
        uiState.activeModalJsDialog != null ||
        uiState.searchBarState != null ||
        uiState.readingView != null ||
        uiState.calcState.isFormulaEditing
    LaunchedEffect(chromeOverlayOpen) {
        if (!chromeOverlayOpen) canvasInput.restoreCanvasFocus()
    }

    val noticeScope = rememberCoroutineScope()
    var pendingPkcs12Uri by remember { mutableStateOf<DocumentUri?>(null) }
    val pickers = rememberEditorDocumentPickers(
        isOpenInAnotherWindow = isOpenInAnotherWindow,
        onTargetInUse = {
            noticeScope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.editor_error_target_in_use))
            }
        },
        onIntent = viewModel::onIntent,
        onPkcs12Picked = { uri -> pendingPkcs12Uri = uri },
    )

    LaunchedEffect(uiState.securityState.isPasswordEncrypted, uiState.impressDrawState.slideshow.isActive) {
        // Keep FLAG_SECURE active on encrypted documents except when presenting to an external display (#46).
        val secure = uiState.securityState.isPasswordEncrypted && !uiState.impressDrawState.slideshow.isActive
        onSecureScreenRequiredChanged(secure)
    }

    LaunchedEffect(documentUri) {
        viewModel.onIntent(EditorIntent.OpenDocument(documentUri, startsEditing))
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
            EditorSideEffect.ShowRecoveryQuarantineFailed -> {
                show(context.getString(R.string.editor_recovery_quarantine_failed))
            }
            EditorSideEffect.ShowSavedToast -> {
                show(context.getString(R.string.editor_saved_notice))
            }
            is EditorSideEffect.ShowRenamedToast -> {
                show(context.getString(R.string.editor_renamed_notice, effect.displayName))
            }
            EditorSideEffect.ShowEncryptedToast -> {
                show(context.getString(R.string.editor_encrypted_notice))
            }
            EditorSideEffect.ShowEncryptedWithExistingCopiesNotice -> {
                show(context.getString(R.string.editor_encrypted_existing_copies_notice))
            }
            EditorSideEffect.ShowPasswordRemovedToast -> {
                show(context.getString(R.string.editor_password_removed_notice))
            }
            EditorSideEffect.ShowSignedToast -> {
                show(context.getString(R.string.editor_signed_notice))
            }
            EditorSideEffect.ShowSignatureLossNotice -> {
                show(context.getString(R.string.editor_signature_loss_notice))
            }
            EditorSideEffect.ShowCsvLossySaveNotice -> {
                show(context.getString(R.string.editor_csv_lossy_save_notice))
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
            is EditorSideEffect.ShowMissingFonts -> {
                show(context.getString(R.string.editor_missing_fonts_notice, effect.families.joinToString(", ")))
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
        onRestartApp = onRestartApp,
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
        onRequestPickPkcs12Certificate = pickers.pickPkcs12Certificate,
        onRequestPickKeyChainCertificate = {
            val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<Activity>()
                .firstOrNull()
            if (activity != null) {
                KeyChain.choosePrivateKeyAlias(
                    activity,
                    { alias ->
                        if (alias != null) {
                            noticeScope.launch {
                                val creds = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val key = KeyChain.getPrivateKey(context, alias)
                                        val chain = KeyChain.getCertificateChain(context, alias)?.toList()
                                        if (key != null && !chain.isNullOrEmpty()) key to chain else null
                                    }.getOrNull()
                                }
                                if (creds != null) {
                                    viewModel.onIntent(EditorIntent.SignDocumentWithKeyChain(creds.first, creds.second))
                                } else {
                                    snackbarHostState.showSnackbar(context.getString(R.string.editor_error_sign))
                                }
                            }
                        }
                    },
                    arrayOf("RSA", "EC"),
                    null,
                    null,
                    -1,
                    null,
                )
            }
        },
        pendingPkcs12CertificateUri = pendingPkcs12Uri,
        onConsumePendingPkcs12Uri = { pendingPkcs12Uri = null },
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
            EditorCanvasHost(
                uiState = uiState,
                session = session,
                lokEngineGateway = viewModel.lokEngineGateway,
                viewportController = viewportController,
                canvasInput = canvasInput,
                caretRevealer = caretRevealer,
                onCanvasIntent = sendCanvasIntent,
                onChromeIntent = sendChromeIntent,
                onOpenSaveAs = { saveAsTrigger += 1 },
                onOpenHyperlink = { hyperlinkTrigger += 1 },
                onOpenShortcutHelp = { shortcutHelpTrigger += 1 },
            )
        },
    )
}
