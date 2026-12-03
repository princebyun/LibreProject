package com.libreproject.feature.editorshell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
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
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libreproject.core.canvas.DocumentTiledSurface
import com.libreproject.core.canvas.ViewportController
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
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import com.libreproject.feature.suite.SuiteContextualBottomBar

@Composable
fun EditorRoute(
    documentUri: DocumentUri,
    widthSizeClass: WindowWidthSizeClass,
    onCloseDocument: () -> Unit,
    viewModel: EditorViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val viewportController = rememberViewportController()
    val context = LocalContext.current

    LaunchedEffect(documentUri) {
        viewModel.onIntent(EditorIntent.OpenDocument(documentUri))
    }

    LaunchedEffect(Unit) {
        viewModel.sideEffects.collect { effect ->
            when (effect) {
                is EditorSideEffect.ShowRecoveryBanner -> {
                    snackbarHostState.showSnackbar(context.getString(R.string.editor_recovery_notice))
                }
                is EditorSideEffect.ShowError -> {
                    snackbarHostState.showSnackbar(effect.message)
                }
                EditorSideEffect.FinishDocumentActivity -> onCloseDocument()
            }
        }
    }

    BackHandler {
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
    }

    EditorScreen(
        uiState = uiState,
        widthSizeClass = widthSizeClass,
        snackbarHostState = snackbarHostState,
        onIntent = viewModel::onIntent,
        onZoomStep = { deltaMilli ->
            val current = viewportController.currentSnapshot().zoomMilli
            val updated = viewportController.setZoomMilli(current + deltaMilli)
            viewModel.onIntent(EditorIntent.UpdateZoomMilli(updated.zoomMilli))
        },
        canvasSlot = { session ->
            DocumentTiledSurface(
                session = session,
                lokEngineGateway = viewModel.lokEngineGateway,
                viewportController = viewportController,
                onZoomChanged = { zoomMilli ->
                    viewModel.onIntent(EditorIntent.UpdateZoomMilli(zoomMilli))
                },
                onDocumentTap = { tx, ty ->
                    viewModel.onIntent(EditorIntent.SendDocumentTap(tx, ty))
                },
                modifier = Modifier.fillMaxSize(),
            )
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
    onZoomStep: (Int) -> Unit,
    canvasSlot: @Composable (DocumentSession) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isExpanded = widthSizeClass == WindowWidthSizeClass.Expanded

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
                            )
                        }
                    }
                },
                actions = {
                    if (uiState.session != null) {
                        IconButton(onClick = { onZoomStep(-200) }) {
                            Icon(Icons.Outlined.ZoomOut, contentDescription = stringResource(R.string.editor_action_zoom_out))
                        }
                        Text(
                            text = stringResource(R.string.editor_zoom_percent, uiState.zoomPercent),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        IconButton(onClick = { onZoomStep(200) }) {
                            Icon(Icons.Outlined.ZoomIn, contentDescription = stringResource(R.string.editor_action_zoom_in))
                        }
                        IconButton(
                            onClick = { onIntent(EditorIntent.ToggleInspectorDeck(InspectorDeckType.NAVIGATOR)) },
                        ) {
                            Icon(Icons.Outlined.Tune, contentDescription = stringResource(R.string.editor_action_inspector))
                        }
                    }
                },
            )
        },
        bottomBar = {
            uiState.session?.let { session ->
                SuiteContextualBottomBar(
                    family = session.family,
                    editingContext = uiState.activeContext,
                    parts = session.parts,
                    currentPartIndex = session.currentPartIndex,
                    onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                )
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
                        detail = phase.reason,
                        onRetry = { onIntent(EditorIntent.RetryOpen) },
                    )
                }
                is EditorUiState.LoadingPhase.PasswordPrompt -> {
                    PasswordPromptDialog(
                        onSubmit = { pw -> onIntent(EditorIntent.SubmitPassword(pw)) },
                        onCancel = { onIntent(EditorIntent.RequestNavigateBack) },
                    )
                }
                EditorUiState.LoadingPhase.Ready -> {
                    val session = uiState.session
                    if (session != null) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                canvasSlot(session)
                            }
                            if (isExpanded && uiState.activeInspectorSheet != null) {
                                VerticalDivider()
                                InspectorPanelContent(
                                    session = session,
                                    onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                                    modifier = Modifier
                                        .width(320.dp)
                                        .fillMaxHeight(),
                                )
                            }
                        }

                        if (!isExpanded && uiState.activeInspectorSheet != null) {
                            ModalBottomSheet(
                                onDismissRequest = { onIntent(EditorIntent.ToggleInspectorDeck(null)) },
                            ) {
                                InspectorPanelContent(
                                    session = session,
                                    onSelectPart = { idx ->
                                        onIntent(EditorIntent.SelectPart(idx))
                                        onIntent(EditorIntent.ToggleInspectorDeck(null))
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = LibreSpacing.lg),
                                )
                            }
                        }
                    }
                }
            }

            uiState.activeModalJsDialog?.let { payload ->
                JsDialogModalHost(
                    payload = payload,
                    onWidgetAction = { dialogId, widgetId, action, data ->
                        onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data))
                    },
                    onDismiss = { dialogId -> onIntent(EditorIntent.DismissJsDialog(dialogId)) },
                )
            }
        }
    }
}

@Composable
private fun InspectorPanelContent(
    session: DocumentSession,
    onSelectPart: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(LibreSpacing.md),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            item {
                Text(
                    text = stringResource(R.string.editor_inspector_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            item {
                val engineLabel = when (session.runtimeMode) {
                    EngineRuntimeMode.FULL_LIBREOFFICE_KIT -> stringResource(R.string.editor_inspector_engine_full)
                    EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE -> stringResource(R.string.editor_inspector_engine_embedded)
                }
                Text(
                    text = engineLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
            }
            item {
                Text(
                    text = stringResource(R.string.editor_inspector_parts_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(session.parts, key = { it.index }) { part ->
                ListItem(
                    headlineContent = { Text(text = part.name) },
                    supportingContent = { Text(text = "#${part.index + 1}") },
                    modifier = Modifier.clickable { onSelectPart(part.index) },
                )
            }
        }
    }
}

@Composable
private fun PasswordPromptDialog(
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(text = stringResource(R.string.editor_password_title)) },
        text = {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                placeholder = { Text(text = stringResource(R.string.editor_password_hint)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
            )
        },
        confirmButton = {
            Button(onClick = { onSubmit(password) }) {
                Text(text = stringResource(R.string.editor_password_confirm))
            }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun EditorScreenPreview() {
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
        isModified = false,
        signatureState = SignatureState.NONE,
    )
    LibreTheme {
        EditorScreen(
            uiState = EditorUiState(
                loadingPhase = EditorUiState.LoadingPhase.Ready,
                session = sampleSession,
            ),
            widthSizeClass = WindowWidthSizeClass.Compact,
            snackbarHostState = remember { SnackbarHostState() },
            onIntent = {},
            onZoomStep = {},
            canvasSlot = {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "HardwareBuffer Tile Viewport Preview")
                }
            },
        )
    }
}
