package com.libreproject.feature.home

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FontDownload
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.data.showShareSheet
import com.libreproject.core.designsystem.CollectSideEffects
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.DocumentFamilyTokens
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.designsystem.displayLabel
import com.libreproject.core.designsystem.iconVector
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentFormatPreference
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.KeptCopy
import com.libreproject.core.model.RecentDocument
import kotlinx.coroutines.launch

private const val MIME_ODB = "application/vnd.oasis.opendocument.database"

/** Widest the home content grows on tablets / desktop windows before it is centred. */
private val HOME_CONTENT_MAX_WIDTH = 1200.dp

/** Bottom padding that keeps the last grid row above the extended FAB. */
private val HOME_FAB_CLEARANCE = 88.dp

/** Serializable so the pending request survives Activity recreation while the SAF picker is open. */
private data class CreateSafDocumentRequest(
    val family: DocumentFamily,
    val format: ExportFormat?,
    val mimeType: String,
    val suggestedFileName: String,
) : java.io.Serializable

private class CreateNewSafDocumentContract : ActivityResultContract<CreateSafDocumentRequest, Uri?>() {
    override fun createIntent(context: Context, input: CreateSafDocumentRequest): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.mimeType
            putExtra(Intent.EXTRA_TITLE, input.suggestedFileName)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

@Composable
fun HomeRoute(
    widthSizeClass: WindowWidthSizeClass,
    onOpenDocument: (DocumentUri, DocumentFamily?) -> Unit,
    isDocumentOpen: (DocumentUri) -> Boolean = { false },
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    val noticeScope = rememberCoroutineScope()

    /** Runs [action] unless a window is editing [uri]: it would save over, or lose, what [action] changes. */
    fun unlessOpen(uri: DocumentUri, action: () -> Unit) {
        if (isDocumentOpen(uri)) {
            noticeScope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.home_document_in_use))
            }
        } else {
            action()
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val readWriteFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, readWriteFlags)
            }.onFailure {
                // Read-only SAF providers reject WRITE grants; fall back to persisting READ-only access.
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            viewModel.onIntent(HomeIntent.OpenDocument(DocumentUri(uri.toString())))
        }
    }

    val importTemplateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.onIntent(HomeIntent.ImportTemplate(DocumentUri(uri.toString())))
        }
    }

    val importFontLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.onIntent(HomeIntent.ImportCustomFont(DocumentUri(uri.toString())))
        }
    }

    var pendingSafCreate by rememberSaveable { mutableStateOf<CreateSafDocumentRequest?>(null) }
    val createSafDocumentLauncher = rememberLauncherForActivityResult(
        contract = CreateNewSafDocumentContract(),
    ) { uri ->
        val req = pendingSafCreate
        pendingSafCreate = null
        if (uri != null && req != null) {
            val targetUri = DocumentUri(uri.toString())
            unlessOpen(targetUri) {
                val readWriteFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching { context.contentResolver.takePersistableUriPermission(uri, readWriteFlags) }
                viewModel.onIntent(
                    HomeIntent.CreateNewDocumentAtUri(
                        family = req.family,
                        targetUri = targetUri,
                        format = req.format,
                    ),
                )
            }
        }
    }

    var pendingAppDocumentMove by rememberSaveable { mutableStateOf<String?>(null) }
    val moveAppDocumentLauncher = rememberLauncherForActivityResult(
        contract = CreateNewSafDocumentContract(),
    ) { target ->
        val source = pendingAppDocumentMove?.let(::DocumentUri)
        pendingAppDocumentMove = null
        if (target != null && source != null) {
            val targetUri = DocumentUri(target.toString())
            unlessOpen(source) {
                unlessOpen(targetUri) { viewModel.onIntent(HomeIntent.MoveAppDocument(source, targetUri)) }
            }
        }
    }

    CollectSideEffects(viewModel.sideEffects, snackbarHostState) { effect ->
        when (effect) {
            HomeSideEffect.LaunchSystemFilePicker -> {
                openDocumentLauncher.launch(arrayOf("*/*"))
            }
            is HomeSideEffect.NavigateToDocument -> {
                onOpenDocument(effect.uri, effect.family)
            }
            is HomeSideEffect.WebDavSyncScheduled -> {
                show(
                    if (effect.documentCount > 1) {
                        context.getString(R.string.home_cloud_sync_scheduled_many, effect.account.displayName, effect.documentCount)
                    } else {
                        context.getString(R.string.home_cloud_sync_scheduled, effect.account.displayName, effect.documentName)
                    },
                )
            }
            is HomeSideEffect.WebDavNothingToSync -> {
                show(context.getString(R.string.home_cloud_sync_nothing))
            }
            HomeSideEffect.AppDocumentDeleted -> {
                show(context.getString(R.string.home_app_document_deleted))
            }
            HomeSideEffect.AppDocumentMoved -> {
                show(context.getString(R.string.home_app_document_moved))
            }
            HomeSideEffect.AppDocumentInUse -> {
                show(context.getString(R.string.home_document_in_use))
            }
            is HomeSideEffect.AppDocumentRemovalFailed -> {
                show(context.getString(R.string.home_app_document_removal_failed, effect.detail))
            }
            is HomeSideEffect.ShareFile -> context.showShareSheet(effect.path, effect.needsPassword)
            is HomeSideEffect.VersionRestored -> {
                show(context.getString(R.string.home_version_restored, effect.documentName))
            }
            is HomeSideEffect.ShowInfoMessage -> {
                show(context.getString(R.string.home_vault_notice_imported, effect.label))
            }
            is HomeSideEffect.DocumentCreationFailed -> {
                show(context.getString(R.string.home_error_create_failed, effect.detail))
            }
            is HomeSideEffect.ShowErrorMessage -> {
                show(context.getString(R.string.home_error_generic, effect.detail))
            }
        }
    }

    // An editor window that was closed meanwhile may have left a copy.
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onIntent(HomeIntent.RefreshKeptCopies) }

    /** Lets the user pick where the file at [uri], which only the app can reach, goes. */
    fun pickTargetFor(uri: DocumentUri, displayName: String, mimeType: String, family: DocumentFamily) {
        unlessOpen(uri) {
            pendingAppDocumentMove = uri.raw
            moveAppDocumentLauncher.launch(
                CreateSafDocumentRequest(family = family, format = null, mimeType = mimeType, suggestedFileName = displayName),
            )
        }
    }

    HomeScreen(
        uiState = uiState,
        widthSizeClass = widthSizeClass,
        snackbarHostState = snackbarHostState,
        onIntent = { intent ->
            // An open window would save its own content over the restored version.
            if (intent is HomeIntent.RestoreVersion) {
                unlessOpen(intent.document.uri) { viewModel.onIntent(intent) }
            } else {
                viewModel.onIntent(intent)
            }
        },
        onRequestImportTemplate = { importTemplateLauncher.launch(arrayOf("*/*")) },
        onRequestImportFont = { importFontLauncher.launch(arrayOf("*/*")) },
        onRequestCreateAtSaf = { family, format, titleBase ->
            val resolvedFormat = format ?: ExportFormat.defaultCreateFormatFor(family, uiState.defaultFormatPreference)
            val ext = if (family == DocumentFamily.BASE) "odb" else resolvedFormat.extension
            val mime = if (family == DocumentFamily.BASE) MIME_ODB else resolvedFormat.mimeType
            val cleanBase = titleBase.trim().substringBeforeLast('.', titleBase.trim()).ifBlank { "document" }
            val request = CreateSafDocumentRequest(
                family = family,
                format = format,
                mimeType = mime,
                suggestedFileName = "$cleanBase.$ext",
            )
            pendingSafCreate = request
            createSafDocumentLauncher.launch(request)
        },
        onRequestMoveAppDocument = { document ->
            pickTargetFor(document.uri, document.displayName, document.mimeType, document.family)
        },
        onRequestDeleteAppDocument = { uri ->
            unlessOpen(uri) { viewModel.onIntent(HomeIntent.DeleteAppDocument(uri)) }
        },
        onRequestMoveKeptCopy = { copy ->
            pickTargetFor(
                uri = copy.uri,
                displayName = copy.originalName,
                mimeType = OfficeFormats.mimeTypeForExtension(copy.originalName.substringAfterLast('.', "")),
                family = copy.family ?: DocumentFamily.BASE,
            )
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    uiState: HomeUiState,
    widthSizeClass: WindowWidthSizeClass,
    snackbarHostState: SnackbarHostState,
    onIntent: (HomeIntent) -> Unit,
    onRequestImportTemplate: () -> Unit = {},
    onRequestImportFont: () -> Unit = {},
    onRequestCreateAtSaf: (DocumentFamily, ExportFormat?, String) -> Unit = { _, _, _ -> },
    onRequestMoveAppDocument: (RecentDocument) -> Unit = {},
    onRequestDeleteAppDocument: (DocumentUri) -> Unit = {},
    onRequestMoveKeptCopy: (KeptCopy) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var pendingCreateFamily by remember { mutableStateOf<DocumentFamily?>(null) }
    var pendingRemoval by remember { mutableStateOf<RecentDocument?>(null) }
    val gridColumns = when (widthSizeClass) {
        WindowWidthSizeClass.Compact -> 1
        WindowWidthSizeClass.Medium -> 2
        else -> 3
    }

    // The large title collapses into a regular bar as the grid scrolls. The bar's title slot holds a
    // single line, so the subtitle lives at the top of the content instead of being clipped there.
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            LargeTopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Text(
                        text = stringResource(R.string.home_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(onClick = { onIntent(HomeIntent.OpenVaultSheet(HomeVaultSheet.TEMPLATES)) }) {
                        Icon(
                            imageVector = Icons.Outlined.Description,
                            contentDescription = stringResource(R.string.home_action_templates),
                        )
                    }
                    IconButton(onClick = { onIntent(HomeIntent.OpenVaultSheet(HomeVaultSheet.FONTS)) }) {
                        Icon(
                            imageVector = Icons.Outlined.FontDownload,
                            contentDescription = stringResource(R.string.home_action_fonts),
                        )
                    }
                    IconButton(onClick = { onIntent(HomeIntent.OpenVaultSheet(HomeVaultSheet.CLOUD_ACCOUNTS)) }) {
                        Icon(
                            imageVector = Icons.Outlined.Cloud,
                            contentDescription = stringResource(R.string.home_action_cloud),
                        )
                    }
                    IconButton(onClick = { onIntent(HomeIntent.OpenVaultSheet(HomeVaultSheet.SETTINGS)) }) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.home_settings_title),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { onIntent(HomeIntent.RequestOpenDeviceFile) },
                icon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                text = { Text(text = stringResource(R.string.home_action_open_file)) },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (uiState.isCreatingDocument) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                // Tablets: cap the content width and centre it, keeping the whole width scrollable.
                val sidePadding = maxOf(LibreSpacing.md, (maxWidth - HOME_CONTENT_MAX_WIDTH) / 2)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridColumns),
                    contentPadding = PaddingValues(
                        start = sidePadding,
                        top = LibreSpacing.md,
                        end = sidePadding,
                        // Clear the extended FAB (56dp + 16dp margin) so the last card is never covered.
                        bottom = HOME_FAB_CLEARANCE,
                    ),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = stringResource(R.string.home_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    item(span = { GridItemSpan(maxLineSpan) }) {
                        OutlinedTextField(
                            value = uiState.searchQuery,
                            onValueChange = { onIntent(HomeIntent.UpdateSearchQuery(it)) },
                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                            placeholder = { Text(text = stringResource(R.string.home_search_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                            Text(
                                text = stringResource(R.string.home_section_create),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                item {
                                    Text(
                                        text = stringResource(R.string.home_format_pref_label),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                item {
                                    FilterChip(
                                        selected = uiState.defaultFormatPreference == DocumentFormatPreference.OFFICE_OPEN_XML,
                                        onClick = {
                                            onIntent(
                                                HomeIntent.SetDefaultFormatPreference(
                                                    DocumentFormatPreference.OFFICE_OPEN_XML,
                                                ),
                                            )
                                        },
                                        label = { Text(text = stringResource(R.string.home_format_pref_ooxml)) },
                                    )
                                }
                                item {
                                    FilterChip(
                                        selected = uiState.defaultFormatPreference == DocumentFormatPreference.OPEN_DOCUMENT,
                                        onClick = {
                                            onIntent(
                                                HomeIntent.SetDefaultFormatPreference(
                                                    DocumentFormatPreference.OPEN_DOCUMENT,
                                                ),
                                            )
                                        },
                                        label = { Text(text = stringResource(R.string.home_format_pref_odf)) },
                                    )
                                }
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                                items(DocumentFamily.entries) { family ->
                                    val defaultExt = if (family == DocumentFamily.BASE) {
                                        "odb"
                                    } else {
                                        ExportFormat.defaultCreateFormatFor(
                                            family = family,
                                            preference = uiState.defaultFormatPreference,
                                        ).extension
                                    }
                                    QuickCreateSuiteCard(
                                        family = family,
                                        defaultExtension = defaultExt,
                                        onClick = { pendingCreateFamily = family },
                                    )
                                }
                            }
                        }
                    }

                    if (uiState.keptCopies.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            KeptCopiesNotice(
                                count = uiState.keptCopies.size,
                                onClick = { onIntent(HomeIntent.OpenVaultSheet(HomeVaultSheet.KEPT_COPIES)) },
                            )
                        }
                    }

                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                            Text(
                                text = stringResource(R.string.home_section_recent),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                                items(DocumentFamily.entries) { family ->
                                    FilterChip(
                                        selected = uiState.selectedFamilyFilter == family,
                                        onClick = { onIntent(HomeIntent.SelectFamilyFilter(family)) },
                                        label = { Text(text = family.displayLabel()) },
                                    )
                                }
                            }
                        }
                    }

                    if (uiState.recentDocuments.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            EmptyRecentPlaceholder()
                        }
                    } else {
                        items(uiState.recentDocuments, key = { it.uri.raw }) { doc ->
                            RecentDocumentCard(
                                document = doc,
                                onClick = { onIntent(HomeIntent.OpenDocument(doc.uri, doc.family)) },
                                onTogglePin = { onIntent(HomeIntent.TogglePin(doc.uri, !doc.isPinned)) },
                                onShowHistory = { onIntent(HomeIntent.OpenHistory(doc)) },
                                onShare = { onIntent(HomeIntent.ShareDocument(doc)) },
                                onRemove = {
                                    if (doc.isStoredInApp) {
                                        pendingRemoval = doc
                                    } else {
                                        onIntent(HomeIntent.RemoveRecent(doc.uri))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    when (uiState.activeVaultSheet) {
        HomeVaultSheet.TEMPLATES -> TemplatesGallerySheet(
            templates = uiState.templates,
            onCreateFromTemplate = { onIntent(HomeIntent.CreateFromTemplate(it)) },
            onRequestImportTemplate = onRequestImportTemplate,
            onDeleteTemplate = { onIntent(HomeIntent.DeleteTemplate(it)) },
            onDismiss = { onIntent(HomeIntent.OpenVaultSheet(null)) },
        )
        HomeVaultSheet.FONTS -> CustomFontVaultSheet(
            fonts = uiState.customFonts,
            onRequestImportFont = onRequestImportFont,
            onRemoveFont = { onIntent(HomeIntent.RemoveCustomFont(it)) },
            onDismiss = { onIntent(HomeIntent.OpenVaultSheet(null)) },
        )
        HomeVaultSheet.CLOUD_ACCOUNTS -> uiState.webDavBrowser?.let { browser ->
            WebDavFolderSheet(
                browser = browser,
                onOpen = { onIntent(HomeIntent.OpenWebDavEntry(it)) },
                onUp = { onIntent(HomeIntent.WebDavFolderUp) },
                onRetry = { onIntent(HomeIntent.ReloadWebDavFolder) },
                onDismiss = { onIntent(HomeIntent.CloseWebDavBrowser) },
            )
        } ?: WebDavAccountsSheet(
            accounts = uiState.webDavAccounts,
            accountsWithSecret = uiState.webDavAccountsWithSecret,
            uploads = uiState.webDavUploads,
            onAddAccount = { name, url, user, root, secret ->
                onIntent(HomeIntent.AddWebDavAccount(name, url, user, root, secret))
            },
            onSetSecret = { id, secret -> onIntent(HomeIntent.SetWebDavSecret(id, secret)) },
            onRemoveAccount = { onIntent(HomeIntent.RemoveWebDavAccount(it)) },
            onScheduleSync = { onIntent(HomeIntent.TriggerWebDavSync(it)) },
            onBrowse = { onIntent(HomeIntent.BrowseWebDav(it)) },
            onDismiss = { onIntent(HomeIntent.OpenVaultSheet(null)) },
        )
        HomeVaultSheet.KEPT_COPIES -> KeptCopiesSheet(
            copies = uiState.keptCopies,
            onOpen = { copy ->
                onIntent(HomeIntent.OpenVaultSheet(null))
                onIntent(HomeIntent.OpenDocument(copy.uri, copy.family))
            },
            onMoveToDevice = onRequestMoveKeptCopy,
            onDelete = { onRequestDeleteAppDocument(it.uri) },
            onDismiss = { onIntent(HomeIntent.OpenVaultSheet(null)) },
        )
        HomeVaultSheet.SETTINGS -> SettingsSheet(
            settings = uiState.settings,
            onChange = { onIntent(HomeIntent.UpdateSettings(it)) },
            onDismiss = { onIntent(HomeIntent.OpenVaultSheet(null)) },
        )
        null -> Unit
    }

    uiState.openHistory?.let { history ->
        DocumentHistorySheet(
            history = history,
            onOpenAsCopy = { onIntent(HomeIntent.OpenVersionAsCopy(history.document, it)) },
            onRestore = { onIntent(HomeIntent.RestoreVersion(history.document, it)) },
            onDismiss = { onIntent(HomeIntent.CloseHistory) },
        )
    }

    pendingCreateFamily?.let { family ->
        NewDocumentDialog(
            family = family,
            defaultPreference = uiState.defaultFormatPreference,
            onCreateLocal = { format, titleBase ->
                pendingCreateFamily = null
                onIntent(HomeIntent.CreateNewDocument(family = family, format = format, titleBase = titleBase))
            },
            onCreateAtSaf = { format, titleBase ->
                pendingCreateFamily = null
                onRequestCreateAtSaf(family, format, titleBase)
            },
            onDismiss = { pendingCreateFamily = null },
        )
    }

    pendingRemoval?.let { document ->
        RemoveAppDocumentDialog(
            displayName = document.displayName,
            onMoveToDevice = {
                pendingRemoval = null
                onRequestMoveAppDocument(document)
            },
            onDelete = {
                pendingRemoval = null
                onRequestDeleteAppDocument(document.uri)
            },
            onDismiss = { pendingRemoval = null },
        )
    }
}

/** A document created in the app exists nowhere else: keep it on the device or delete it knowingly. */
@Composable
private fun RemoveAppDocumentDialog(
    displayName: String,
    onMoveToDevice: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.home_remove_app_document_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                Text(
                    text = stringResource(R.string.home_remove_app_document_message, displayName),
                    modifier = Modifier.padding(bottom = LibreSpacing.xs),
                )
                Button(onClick = onMoveToDevice, modifier = Modifier.fillMaxWidth()) {
                    Text(text = stringResource(R.string.home_remove_app_document_move))
                }
                OutlinedButton(
                    onClick = onDelete,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(R.string.home_remove_app_document_delete))
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.home_new_doc_cancel))
            }
        },
    )
}

@Composable
private fun NewDocumentDialog(
    family: DocumentFamily,
    defaultPreference: DocumentFormatPreference,
    onCreateLocal: (ExportFormat?, String) -> Unit,
    onCreateAtSaf: (ExportFormat?, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val creatableFormats = remember(family) { ExportFormat.creatableFormatsFor(family) }
    val initialFormat = remember(family, defaultPreference) {
        if (family == DocumentFamily.BASE) null else ExportFormat.defaultCreateFormatFor(family, defaultPreference)
    }
    var selectedFormat by remember(family, defaultPreference) { mutableStateOf(initialFormat) }
    val defaultTitle = stringResource(
        when (family) {
            DocumentFamily.WRITER -> R.string.home_new_doc_default_writer
            DocumentFamily.CALC -> R.string.home_new_doc_default_calc
            DocumentFamily.IMPRESS -> R.string.home_new_doc_default_impress
            DocumentFamily.DRAW -> R.string.home_new_doc_default_draw
            DocumentFamily.MATH -> R.string.home_new_doc_default_math
            DocumentFamily.BASE -> R.string.home_new_doc_default_base
        },
    )
    var titleInput by remember(family) { mutableStateOf(defaultTitle) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.home_new_doc_dialog_title, family.displayLabel())) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
            ) {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text(text = stringResource(R.string.home_new_doc_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.home_new_doc_format_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (creatableFormats.isEmpty()) {
                    Text(
                        text = stringResource(R.string.home_format_desc_odb),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs)) {
                        creatableFormats.forEach { format ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedFormat = format },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                            ) {
                                RadioButton(
                                    selected = selectedFormat == format,
                                    onClick = { selectedFormat = format },
                                )
                                Text(
                                    text = stringResource(formatDescriptionRes(format)),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = LibreSpacing.xs),
                ) {
                    Button(
                        onClick = { onCreateLocal(selectedFormat, titleInput) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(R.string.home_new_doc_create_local))
                    }
                    OutlinedButton(
                        onClick = { onCreateAtSaf(selectedFormat, titleInput) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(R.string.home_new_doc_create_saf))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.home_new_doc_cancel))
            }
        },
    )
}

private fun formatDescriptionRes(format: ExportFormat): Int = when (format) {
    ExportFormat.DOCX -> R.string.home_format_desc_docx
    ExportFormat.ODT -> R.string.home_format_desc_odt
    ExportFormat.XLSX -> R.string.home_format_desc_xlsx
    ExportFormat.ODS -> R.string.home_format_desc_ods
    ExportFormat.PPTX -> R.string.home_format_desc_pptx
    ExportFormat.ODP -> R.string.home_format_desc_odp
    ExportFormat.ODG -> R.string.home_format_desc_odg
    else -> R.string.home_format_desc_odf
}

@Composable
private fun QuickCreateSuiteCard(
    family: DocumentFamily,
    defaultExtension: String,
    onClick: () -> Unit,
) {
    val accent = DocumentFamilyTokens.accentColor(family)
    ElevatedCard(
        onClick = onClick,
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
        ) {
            Icon(
                imageVector = family.iconVector(),
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = family.displayLabel(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = ".${defaultExtension.lowercase()}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecentDocumentCard(
    document: RecentDocument,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onShowHistory: () -> Unit,
    onShare: () -> Unit,
    onRemove: () -> Unit,
) {
    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(LibreSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DocumentFamilyBadge(family = document.family)
                    if (document.hasPendingRecovery) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = stringResource(R.string.home_badge_recovery),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = document.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // 0 when the provider did not tell.
                if (document.fileSizeBytes > 0L) {
                    Text(
                        text = fileSize(document.fileSizeBytes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onTogglePin) {
                Icon(
                    imageVector = Icons.Outlined.PushPin,
                    contentDescription = stringResource(
                        if (document.isPinned) R.string.home_action_unpin else R.string.home_action_pin,
                    ),
                    tint = if (document.isPinned) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            OverflowMenu(contentDescription = stringResource(R.string.home_action_more, document.displayName)) {
                Item(R.string.home_action_share, onShare)
                Item(R.string.home_action_history, onShowHistory)
                Item(R.string.home_action_remove_recent, onRemove)
            }
        }
    }
}

@Composable
private fun EmptyRecentPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = LibreSpacing.xl),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            Text(
                text = stringResource(R.string.home_empty_recent_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.home_empty_recent_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun HomeScreenCompactPreview() {
    LibreTheme {
        HomeScreen(
            uiState = HomeUiState(
                recentDocuments = listOf(
                    RecentDocument(
                        uri = DocumentUri("file:///sample.odt"),
                        displayName = "2026_Project_Plan.odt",
                        mimeType = "application/vnd.oasis.opendocument.text",
                        family = DocumentFamily.WRITER,
                        lastOpenedEpochMillis = 0L,
                        fileSizeBytes = 24_576L,
                        isPinned = true,
                    ),
                    RecentDocument(
                        uri = DocumentUri("file:///budget.ods"),
                        displayName = "Q4_Budget_Forecast.ods",
                        mimeType = "application/vnd.oasis.opendocument.spreadsheet",
                        family = DocumentFamily.CALC,
                        lastOpenedEpochMillis = 0L,
                        fileSizeBytes = 81_920L,
                        hasPendingRecovery = true,
                    ),
                ),
            ),
            widthSizeClass = WindowWidthSizeClass.Compact,
            snackbarHostState = remember { SnackbarHostState() },
            onIntent = {},
        )
    }
}
