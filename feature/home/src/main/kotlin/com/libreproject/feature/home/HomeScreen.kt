package com.libreproject.feature.home

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FontDownload
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libreproject.core.data.WebDavSyncEngine
import com.libreproject.core.data.WebDavSyncWorker
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.DocumentFamilyTokens
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.designsystem.displayLabel
import com.libreproject.core.designsystem.iconVector
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.RecentDocument

@Composable
fun HomeRoute(
    widthSizeClass: WindowWidthSizeClass,
    onOpenDocument: (DocumentUri, DocumentFamily?) -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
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

    LaunchedEffect(Unit) {
        viewModel.sideEffects.collect { effect ->
            when (effect) {
                HomeSideEffect.LaunchSystemFilePicker -> {
                    openDocumentLauncher.launch(arrayOf("*/*"))
                }
                is HomeSideEffect.NavigateToDocument -> {
                    onOpenDocument(effect.uri, effect.family)
                }
                is HomeSideEffect.ScheduleWebDavWork -> {
                    val account = effect.account
                    val firstDoc = uiState.recentDocuments.firstOrNull()
                    val remoteUrl = WebDavSyncEngine.buildRemoteUrl(
                        baseUrl = account.serverBaseUrl,
                        rootPath = account.remoteRootPath,
                        relativePath = firstDoc?.displayName ?: "sync_probe.odt",
                    )
                    if (firstDoc != null && firstDoc.uri.raw.startsWith("file://")) {
                        val localPath = runCatching { java.io.File(java.net.URI(firstDoc.uri.raw)).absolutePath }.getOrNull()
                        if (localPath != null) {
                            WebDavSyncWorker.enqueueExpeditedSync(
                                context = context,
                                uniqueWorkName = "webdav_${account.id}",
                                remoteUrl = remoteUrl,
                                localFilePath = localPath,
                                username = account.username,
                            )
                        }
                    }
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.home_cloud_sync_scheduled, account.displayName),
                    )
                }
                is HomeSideEffect.ShowInfoMessage -> {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.home_vault_notice_imported, effect.label),
                    )
                }
                is HomeSideEffect.ShowErrorMessage -> {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.home_error_create_failed, effect.detail),
                    )
                }
            }
        }
    }

    HomeScreen(
        uiState = uiState,
        widthSizeClass = widthSizeClass,
        snackbarHostState = snackbarHostState,
        onIntent = viewModel::onIntent,
        onRequestImportTemplate = { importTemplateLauncher.launch(arrayOf("*/*")) },
        onRequestImportFont = { importFontLauncher.launch(arrayOf("*/*")) },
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
    modifier: Modifier = Modifier,
) {
    val gridColumns = when (widthSizeClass) {
        WindowWidthSizeClass.Compact -> 1
        WindowWidthSizeClass.Medium -> 2
        else -> 3
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            LargeTopAppBar(
                title = {
                    Column {
                        Text(text = stringResource(R.string.home_title))
                        Text(
                            text = stringResource(R.string.home_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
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

            LazyVerticalGrid(
                columns = GridCells.Fixed(gridColumns),
                contentPadding = PaddingValues(LibreSpacing.md),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                modifier = Modifier.fillMaxSize(),
            ) {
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
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                            items(DocumentFamily.entries) { family ->
                                QuickCreateSuiteCard(
                                    family = family,
                                    onClick = { onIntent(HomeIntent.CreateNewDocument(family)) },
                                )
                            }
                        }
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
                            onRemove = { onIntent(HomeIntent.RemoveRecent(doc.uri)) },
                        )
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
        HomeVaultSheet.CLOUD_ACCOUNTS -> WebDavAccountsSheet(
            accounts = uiState.webDavAccounts,
            onAddAccount = { name, url, user, root ->
                onIntent(HomeIntent.AddWebDavAccount(name, url, user, root))
            },
            onRemoveAccount = { onIntent(HomeIntent.RemoveWebDavAccount(it)) },
            onScheduleSync = { onIntent(HomeIntent.TriggerWebDavSync(it)) },
            onDismiss = { onIntent(HomeIntent.OpenVaultSheet(null)) },
        )
        null -> Unit
    }
}

@Composable
private fun QuickCreateSuiteCard(
    family: DocumentFamily,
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
        }
    }
}

@Composable
private fun RecentDocumentCard(
    document: RecentDocument,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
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
                Text(
                    text = "${(document.fileSizeBytes / 1024L).coerceAtLeast(1L)} KB",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.home_action_remove_recent),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
