package com.libreproject.feature.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.common.launchReporting
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.KeptDocumentsStore
import com.libreproject.core.data.RecentDocumentsStore
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.data.ShareOutbox
import com.libreproject.core.data.TemplateAndFontVault
import com.libreproject.core.data.UnsavedEditsPendingException
import com.libreproject.core.data.WebDavCredentialStore
import com.libreproject.core.data.WebDavDocuments
import com.libreproject.core.data.WebDavFolderEntry
import com.libreproject.core.data.WebDavHttpException
import com.libreproject.core.data.WebDavSyncRequest
import com.libreproject.core.data.WebDavSyncScheduler
import com.libreproject.core.data.WebDavUploadStatus
import com.libreproject.core.data.webDavUploadFailureOf
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.model.AppSettings
import com.libreproject.core.model.CustomFontEntry
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentFormatPreference
import com.libreproject.core.model.DocumentTemplateItem
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.DocumentVersion
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.KeptCopy
import com.libreproject.core.model.RecentDocument
import com.libreproject.core.model.WebDavAccount
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URL
import java.util.UUID
import javax.inject.Inject

enum class HomeVaultSheet {
    TEMPLATES,
    FONTS,
    CLOUD_ACCOUNTS,
    KEPT_COPIES,
    SETTINGS,
}

/** The versions kept of [document]; `null` [versions] while they are being read. */
@Immutable
data class DocumentHistory(
    val document: RecentDocument,
    val versions: List<DocumentVersion>? = null,
)

@Immutable
data class HomeUiState(
    val searchQuery: String = "",
    val selectedFamilyFilter: DocumentFamily? = null,
    val recentDocuments: List<RecentDocument> = emptyList(),
    val isCreatingDocument: Boolean = false,
    val templates: List<DocumentTemplateItem> = emptyList(),
    val customFonts: List<CustomFontEntry> = emptyList(),
    val webDavAccounts: List<WebDavAccount> = emptyList(),
    /** Ids of the accounts with a stored password / app token. */
    val webDavAccountsWithSecret: Set<String> = emptySet(),
    /** How the last sync with each account (by id) went, while the system remembers it. */
    val webDavUploads: Map<String, WebDavUploadStatus> = emptyMap(),
    /** The server folder shown instead of the account list. */
    val webDavBrowser: WebDavBrowser? = null,
    val activeVaultSheet: HomeVaultSheet? = null,
    /** Copies put aside after conflicts and failures; the user decides what becomes of them. */
    val keptCopies: List<KeptCopy> = emptyList(),
    val openHistory: DocumentHistory? = null,
    val defaultFormatPreference: DocumentFormatPreference = DocumentFormatPreference.OFFICE_OPEN_XML,
    val settings: AppSettings = AppSettings(),
)

sealed interface HomeIntent {
    data class UpdateSearchQuery(val query: String) : HomeIntent
    data class SelectFamilyFilter(val family: DocumentFamily?) : HomeIntent
    data object RequestOpenDeviceFile : HomeIntent
    data class OpenDocument(val uri: DocumentUri, val family: DocumentFamily? = null) : HomeIntent
    data class CreateNewDocument(
        val family: DocumentFamily,
        val format: ExportFormat? = null,
        val titleBase: String? = null,
    ) : HomeIntent
    data class CreateNewDocumentAtUri(
        val family: DocumentFamily,
        val targetUri: DocumentUri,
        val format: ExportFormat? = null,
    ) : HomeIntent
    data class SetDefaultFormatPreference(val preference: DocumentFormatPreference) : HomeIntent
    data class UpdateSettings(val settings: AppSettings) : HomeIntent
    data class TogglePin(val uri: DocumentUri, val pinned: Boolean) : HomeIntent
    data class RemoveRecent(val uri: DocumentUri) : HomeIntent
    /** Deletes a document or kept copy that exists only inside the app. */
    data class DeleteAppDocument(val uri: DocumentUri) : HomeIntent
    /** Moves a document or kept copy that exists only inside the app to [targetUri] on the device. */
    data class MoveAppDocument(val uri: DocumentUri, val targetUri: DocumentUri) : HomeIntent
    /** Looks again for kept copies: an editor window may have left one. */
    data object RefreshKeptCopies : HomeIntent
    data class OpenHistory(val document: RecentDocument) : HomeIntent
    data object CloseHistory : HomeIntent
    data class ShareDocument(val document: RecentDocument) : HomeIntent
    data class RestoreVersion(val document: RecentDocument, val version: DocumentVersion) : HomeIntent
    data class OpenVersionAsCopy(val document: RecentDocument, val version: DocumentVersion) : HomeIntent
    data class OpenVaultSheet(val sheet: HomeVaultSheet?) : HomeIntent
    data class CreateFromTemplate(val template: DocumentTemplateItem) : HomeIntent
    data class ImportTemplate(val uri: DocumentUri) : HomeIntent
    data class DeleteTemplate(val templateId: String) : HomeIntent
    data class ImportCustomFont(val uri: DocumentUri) : HomeIntent
    data class RemoveCustomFont(val fontId: String) : HomeIntent
    data class AddWebDavAccount(
        val displayName: String,
        val serverBaseUrl: String,
        val username: String,
        val remoteRootPath: String,
        /** Password or app token; stored encrypted, never in preferences. Blank = none. */
        val secret: String = "",
    ) : HomeIntent
    data class SetWebDavSecret(val accountId: String, val secret: String) : HomeIntent
    data class RemoveWebDavAccount(val accountId: String) : HomeIntent
    data class TriggerWebDavSync(val account: WebDavAccount) : HomeIntent
    /** Shows the folder [account] starts in. */
    data class BrowseWebDav(val account: WebDavAccount) : HomeIntent
    /** Goes into a folder, or downloads a file and opens it. */
    data class OpenWebDavEntry(val entry: WebDavFolderEntry) : HomeIntent
    data object WebDavFolderUp : HomeIntent
    data object ReloadWebDavFolder : HomeIntent
    data object CloseWebDavBrowser : HomeIntent
}

sealed interface HomeSideEffect {
    data object LaunchSystemFilePicker : HomeSideEffect
    data class NavigateToDocument(val uri: DocumentUri, val family: DocumentFamily?) : HomeSideEffect
    /** A background sync of [documentCount] documents with [account] was queued, [documentName] among them. */
    data class WebDavSyncScheduled(
        val account: WebDavAccount,
        val documentName: String,
        val documentCount: Int = 1,
    ) : HomeSideEffect

    /** Nothing can be synced to [account]: no recent document is a local file the worker can read. */
    data class WebDavNothingToSync(val account: WebDavAccount) : HomeSideEffect
    data object AppDocumentDeleted : HomeSideEffect
    data object AppDocumentMoved : HomeSideEffect
    /** The document inside the app was kept: it is open or still has unsaved edits. */
    data object AppDocumentInUse : HomeSideEffect
    data class AppDocumentRemovalFailed(val detail: String) : HomeSideEffect
    data class ShareFile(val path: String, val needsPassword: Boolean) : HomeSideEffect
    data class VersionRestored(val documentName: String) : HomeSideEffect
    data class ShowInfoMessage(val label: String) : HomeSideEffect
    data class DocumentCreationFailed(val detail: String) : HomeSideEffect
    data class ShowErrorMessage(val detail: String) : HomeSideEffect
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val recentDocumentsStore: RecentDocumentsStore,
    private val sampleDocumentCreator: SampleDocumentCreator,
    private val templateAndFontVault: TemplateAndFontVault,
    private val preferencesStore: UserPreferencesStore,
    private val credentialStore: WebDavCredentialStore,
    private val webDavSyncScheduler: WebDavSyncScheduler,
    private val webDavDocuments: WebDavDocuments,
    private val keptDocumentsStore: KeptDocumentsStore,
    private val shareOutbox: ShareOutbox,
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val familyFilterFlow = MutableStateFlow<DocumentFamily?>(null)
    private val creatingFlow = MutableStateFlow(false)
    private val templatesFlow = MutableStateFlow<List<DocumentTemplateItem>>(emptyList())
    private val customFontsFlow = MutableStateFlow<List<CustomFontEntry>>(emptyList())
    private val activeVaultSheetFlow = MutableStateFlow<HomeVaultSheet?>(null)
    private val accountsWithSecretFlow = MutableStateFlow<Set<String>>(emptySet())
    private val webDavBrowserFlow = MutableStateFlow<WebDavBrowser?>(null)
    private var webDavBrowserJob: Job? = null

    private val keptCopiesFlow = MutableStateFlow<List<KeptCopy>>(emptyList())
    private val historyFlow = MutableStateFlow<DocumentHistory?>(null)

    private val _sideEffects = Channel<HomeSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<HomeSideEffect> = _sideEffects.receiveAsFlow()

    init {
        refreshVaults()
        launchReporting { recentDocumentsStore.restoreAppDocuments() }
        launchReporting { queueSavedWebDavDocuments() }
    }

    private data class VaultSnapshot(
        val templates: List<DocumentTemplateItem>,
        val customFonts: List<CustomFontEntry>,
        val webDavAccounts: List<WebDavAccount>,
        val accountsWithSecret: Set<String>,
        val webDavUploads: Map<String, WebDavUploadStatus>,
        val webDavBrowser: WebDavBrowser?,
        val activeSheet: HomeVaultSheet?,
        val keptCopies: List<KeptCopy>,
        val openHistory: DocumentHistory?,
        val defaultFormatPreference: DocumentFormatPreference,
        val settings: AppSettings,
    )

    private val accountStatusFlow = combine(
        accountsWithSecretFlow,
        // Only an extra on the account cards: never a reason for the whole screen to fail.
        webDavSyncScheduler.observeStatus().catch { emit(emptyMap()) },
        webDavBrowserFlow,
        ::Triple,
    )

    private val sheetFlow = combine(activeVaultSheetFlow, keptCopiesFlow, historyFlow, ::Triple)

    private val vaultSnapshotFlow: Flow<VaultSnapshot> = combine(
        templatesFlow,
        customFontsFlow,
        preferencesStore.preferences,
        accountStatusFlow,
        sheetFlow,
    ) { templates, fonts, prefs, (withSecret, uploads, browser), (sheet, keptCopies, history) ->
        VaultSnapshot(
            templates = templates,
            customFonts = fonts,
            webDavAccounts = prefs.webDavAccounts.map { it.toModel() },
            accountsWithSecret = withSecret,
            webDavUploads = uploads,
            webDavBrowser = browser,
            activeSheet = sheet,
            keptCopies = keptCopies,
            openHistory = history,
            defaultFormatPreference = prefs.resolvedDefaultFormatPreference(),
            settings = prefs.settings(),
        )
    }

    val uiState: StateFlow<HomeUiState> = combine(
        searchQueryFlow,
        familyFilterFlow,
        recentDocumentsStore.observeRecentDocuments(),
        creatingFlow,
        vaultSnapshotFlow,
    ) { query, familyFilter, recents, isCreating, vault ->
        val filtered = recents.filter { doc ->
            val matchesQuery = query.isBlank() || doc.displayName.contains(query, ignoreCase = true)
            val matchesFamily = familyFilter == null || doc.family == familyFilter
            matchesQuery && matchesFamily
        }
        HomeUiState(
            searchQuery = query,
            selectedFamilyFilter = familyFilter,
            recentDocuments = filtered,
            isCreatingDocument = isCreating,
            templates = vault.templates,
            customFonts = vault.customFonts,
            webDavAccounts = vault.webDavAccounts,
            webDavAccountsWithSecret = vault.accountsWithSecret,
            webDavUploads = vault.webDavUploads,
            webDavBrowser = vault.webDavBrowser,
            activeVaultSheet = vault.activeSheet,
            keptCopies = vault.keptCopies,
            openHistory = vault.openHistory,
            defaultFormatPreference = vault.defaultFormatPreference,
            settings = vault.settings,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = HomeUiState(),
    )

    fun onIntent(intent: HomeIntent) {
        when (intent) {
            is HomeIntent.UpdateSearchQuery -> searchQueryFlow.value = intent.query
            is HomeIntent.SelectFamilyFilter -> {
                familyFilterFlow.value = if (familyFilterFlow.value == intent.family) null else intent.family
            }
            HomeIntent.RequestOpenDeviceFile -> {
                _sideEffects.trySend(HomeSideEffect.LaunchSystemFilePicker)
            }
            is HomeIntent.OpenDocument -> {
                _sideEffects.trySend(HomeSideEffect.NavigateToDocument(intent.uri, intent.family))
            }
            is HomeIntent.CreateNewDocument -> launchCreate(intent.family) {
                sampleDocumentCreator.createNewDocument(
                    family = intent.family,
                    titleBase = intent.titleBase,
                    format = intent.format,
                    preference = uiState.value.defaultFormatPreference,
                )
            }
            is HomeIntent.CreateNewDocumentAtUri -> launchCreate(intent.family) {
                sampleDocumentCreator.createNewDocumentAtUri(
                    family = intent.family,
                    targetUri = intent.targetUri,
                    format = intent.format,
                    preference = uiState.value.defaultFormatPreference,
                )
            }
            is HomeIntent.SetDefaultFormatPreference -> launchReporting {
                preferencesStore.setDefaultFormatPreference(intent.preference)
            }
            is HomeIntent.UpdateSettings -> launchReporting { preferencesStore.updateSettings(intent.settings) }
            is HomeIntent.TogglePin -> launchReporting {
                recentDocumentsStore.togglePin(intent.uri, intent.pinned)
            }
            is HomeIntent.RemoveRecent -> launchReporting {
                recentDocumentsStore.remove(intent.uri)
            }
            is HomeIntent.DeleteAppDocument -> removeAppDocument(HomeSideEffect.AppDocumentDeleted) {
                recentDocumentsStore.deleteAppDocument(intent.uri)
            }
            is HomeIntent.MoveAppDocument -> removeAppDocument(HomeSideEffect.AppDocumentMoved) {
                recentDocumentsStore.moveAppDocumentTo(intent.uri, intent.targetUri)
            }
            HomeIntent.RefreshKeptCopies -> refreshKeptCopies()
            is HomeIntent.OpenHistory -> openHistory(intent.document)
            HomeIntent.CloseHistory -> historyFlow.value = null
            is HomeIntent.ShareDocument -> shareDocument(intent.document)
            is HomeIntent.RestoreVersion -> restoreVersion(intent.document, intent.version)
            is HomeIntent.OpenVersionAsCopy -> launchReporting(onFinally = ::refreshKeptCopies) {
                val document = intent.document
                val copy = keptDocumentsStore.copyOfVersion(document.uri, document.displayName, intent.version).getOrThrow()
                historyFlow.value = null
                _sideEffects.trySend(HomeSideEffect.NavigateToDocument(copy, document.family))
            }
            is HomeIntent.OpenVaultSheet -> {
                closeWebDavBrowser()
                activeVaultSheetFlow.value = intent.sheet
                if (intent.sheet != null) refreshVaults()
            }
            is HomeIntent.CreateFromTemplate -> launchCreate(intent.template.family) {
                templateAndFontVault.createDocumentFromTemplate(intent.template)
            }
            is HomeIntent.ImportTemplate -> launchImport {
                templateAndFontVault.importTemplate(intent.uri).map { it.displayName }
            }
            is HomeIntent.DeleteTemplate -> launchReporting {
                templateAndFontVault.deleteTemplate(intent.templateId)
                refreshVaults()
            }
            is HomeIntent.ImportCustomFont -> launchImport {
                templateAndFontVault.importFont(intent.uri).map { it.familyName }
            }
            is HomeIntent.RemoveCustomFont -> launchReporting {
                templateAndFontVault.removeFont(intent.fontId)
                refreshVaults()
            }
            is HomeIntent.AddWebDavAccount -> addWebDavAccount(intent)
            is HomeIntent.SetWebDavSecret -> launchReporting(onFinally = ::refreshCredentials) {
                if (intent.secret.isEmpty()) {
                    credentialStore.remove(intent.accountId)
                } else {
                    credentialStore.save(intent.accountId, intent.secret)
                }
            }
            is HomeIntent.RemoveWebDavAccount -> launchReporting(onFinally = ::refreshCredentials) {
                preferencesStore.removeWebDavAccount(intent.accountId)
                webDavDocuments.forgetAccount(intent.accountId)
                credentialStore.remove(intent.accountId)
            }
            is HomeIntent.TriggerWebDavSync -> launchReporting { scheduleWebDavSync(intent.account) }
            is HomeIntent.BrowseWebDav ->
                loadWebDavFolder(WebDavBrowser(intent.account, listOf(webDavDocuments.rootFolder(intent.account))))
            is HomeIntent.OpenWebDavEntry -> webDavBrowserFlow.value?.let { browser ->
                if (intent.entry.isFolder) {
                    loadWebDavFolder(browser.copy(folders = browser.folders + intent.entry))
                } else {
                    openWebDavFile(browser, intent.entry)
                }
            }
            HomeIntent.WebDavFolderUp -> webDavBrowserFlow.value?.takeIf { it.folders.size > 1 }?.let {
                loadWebDavFolder(it.copy(folders = it.folders.dropLast(1)))
            }
            HomeIntent.ReloadWebDavFolder -> webDavBrowserFlow.value?.let(::loadWebDavFolder)
            HomeIntent.CloseWebDavBrowser -> closeWebDavBrowser()
        }
    }

    private fun addWebDavAccount(intent: HomeIntent.AddWebDavAccount) {
        if (!isWebDavServerUrl(intent.serverBaseUrl)) return
        launchReporting(onFinally = ::refreshCredentials) {
            val account = WebDavAccount(
                id = UUID.randomUUID().toString(),
                displayName = intent.displayName,
                serverBaseUrl = intent.serverBaseUrl,
                username = intent.username,
                remoteRootPath = intent.remoteRootPath.ifBlank { "/Documents" },
            )
            // First the secret: without it the account could not upload anything.
            if (intent.secret.isNotEmpty()) credentialStore.save(account.id, intent.secret)
            preferencesStore.upsertWebDavAccount(account)
        }
    }

    private fun refreshKeptCopies() {
        launchReporting { keptCopiesFlow.value = keptDocumentsStore.listKeptCopies() }
    }

    private fun openHistory(document: RecentDocument) {
        historyFlow.value = DocumentHistory(document)
        launchReporting {
            val versions = keptDocumentsStore.listVersions(document.uri)
            historyFlow.update { if (it?.document?.uri == document.uri) it.copy(versions = versions) else it }
        }
    }

    private fun shareDocument(document: RecentDocument) {
        launchReporting {
            shareOutbox.prepareSavedDocument(document.uri, document.displayName)
                .onSuccess { _sideEffects.trySend(HomeSideEffect.ShareFile(it.file.path, it.needsPassword)) }
                .onFailure { failure ->
                    if (failure !is UnsavedEditsPendingException) throw failure
                    _sideEffects.trySend(HomeSideEffect.AppDocumentInUse)
                }
        }
    }

    private fun restoreVersion(document: RecentDocument, version: DocumentVersion) {
        historyFlow.value = null
        launchReporting {
            when (val failure = keptDocumentsStore.restoreVersion(document.uri, version).exceptionOrNull()) {
                null -> _sideEffects.trySend(HomeSideEffect.VersionRestored(document.displayName))
                is UnsavedEditsPendingException -> _sideEffects.trySend(HomeSideEffect.AppDocumentInUse)
                else -> throw failure
            }
        }
    }

    private fun removeAppDocument(done: HomeSideEffect, action: suspend () -> Result<Unit>) {
        launchReporting(onFinally = ::refreshKeptCopies) {
            val failure = action().exceptionOrNull()
            _sideEffects.trySend(
                when (failure) {
                    null -> done
                    is UnsavedEditsPendingException -> HomeSideEffect.AppDocumentInUse
                    else -> HomeSideEffect.AppDocumentRemovalFailed(failure.message.orEmpty())
                },
            )
        }
    }

    private suspend fun scheduleWebDavSync(account: WebDavAccount) {
        val effect = when (val request = webDavSyncScheduler.syncAccount(account)) {
            is WebDavSyncRequest.Scheduled ->
                HomeSideEffect.WebDavSyncScheduled(account, request.displayName, request.documentCount)
            WebDavSyncRequest.NothingToSync -> HomeSideEffect.WebDavNothingToSync(account)
        }
        _sideEffects.trySend(effect)
    }

    /** Sends documents that came from a server back there once they are saved: every save changes the recents. */
    private suspend fun queueSavedWebDavDocuments() {
        recentDocumentsStore.observeRecentDocuments().catch { }.collect {
            // Only a head start on the next sync: not worth a message.
            suspendRunCatching {
                val accounts = preferencesStore.preferences.first().webDavAccounts.map { it.toModel() }
                if (accounts.isNotEmpty()) webDavSyncScheduler.queueChangedDocuments(accounts)
            }
        }
    }

    /** Reads the last of [browser]'s folders. */
    private fun loadWebDavFolder(browser: WebDavBrowser) {
        val loading = browser.copy(entries = null, opening = null, failure = null)
        showWebDav(loading) {
            webDavDocuments.listFolder(loading.account, loading.folders.last())
                .onSuccess { webDavBrowserFlow.value = loading.copy(entries = it) }
                .onFailure { webDavBrowserFlow.value = loading.copy(failure = webDavFailureOf(it)) }
        }
    }

    private fun openWebDavFile(browser: WebDavBrowser, entry: WebDavFolderEntry) {
        if (browser.opening != null) return
        showWebDav(browser.copy(opening = entry, failure = null)) {
            webDavDocuments.open(browser.account, entry)
                .onSuccess { uri ->
                    webDavBrowserFlow.value = null
                    activeVaultSheetFlow.value = null
                    _sideEffects.trySend(HomeSideEffect.NavigateToDocument(uri, entry.family))
                }
                .onFailure { webDavBrowserFlow.value = browser.copy(opening = null, failure = webDavFailureOf(it)) }
        }
    }

    /** Shows [browser] while [action] works on it; whatever was being read before is given up. */
    private fun showWebDav(browser: WebDavBrowser, action: suspend () -> Unit) {
        webDavBrowserJob?.cancel()
        webDavBrowserFlow.value = browser
        webDavBrowserJob = viewModelScope.launch { action() }
    }

    private fun closeWebDavBrowser() {
        webDavBrowserJob?.cancel()
        webDavBrowserFlow.value = null
    }

    private fun webDavFailureOf(error: Throwable) =
        WebDavFailure(webDavUploadFailureOf(error), (error as? WebDavHttpException)?.statusCode)

    private fun refreshCredentials() {
        launchReporting {
            accountsWithSecretFlow.value = suspendRunCatching { credentialStore.accountsWithSecret() }
                .getOrDefault(emptySet())
        }
    }

    private fun refreshVaults() {
        refreshCredentials()
        // Runs from init: a disk error here (full storage while seeding built-in templates) must
        // become a message, not an uncaught exception that crashes every launch.
        launchReporting {
            templatesFlow.value = templateAndFontVault.listTemplates()
            customFontsFlow.value = templateAndFontVault.listCustomFonts()
        }
    }

    /** Runs [block]; a failure becomes the message [failed] makes of its detail. */
    private fun launchReporting(
        onFinally: () -> Unit = {},
        failed: (String) -> HomeSideEffect = HomeSideEffect::ShowErrorMessage,
        block: suspend () -> Unit,
    ) {
        viewModelScope.launchReporting(
            onFailure = { _sideEffects.trySend(failed(it.message.orEmpty())) },
            onFinally = onFinally,
        ) { block() }
    }

    /** Creates one document and opens it; further taps do nothing until that is done. */
    private fun launchCreate(family: DocumentFamily, create: suspend () -> Result<DocumentUri>) {
        if (creatingFlow.value) return
        creatingFlow.value = true
        launchReporting(onFinally = { creatingFlow.value = false }, failed = HomeSideEffect::DocumentCreationFailed) {
            val uri = create().getOrThrow()
            _sideEffects.trySend(HomeSideEffect.NavigateToDocument(uri, family))
        }
    }

    /** [import] adds a file to one of the vaults and returns the name to announce. */
    private fun launchImport(import: suspend () -> Result<String>) = launchReporting {
        val importedName = import().getOrThrow()
        refreshVaults()
        _sideEffects.trySend(HomeSideEffect.ShowInfoMessage(importedName))
    }
}

/** Whether [raw] can be a server address: Android sends nothing, least of all a password, over plain http. */
internal fun isWebDavServerUrl(raw: String): Boolean {
    val url = runCatching { URL(raw.trim()) }.getOrNull() ?: return false
    return url.protocol.equals("https", ignoreCase = true) && url.host.isNotBlank()
}
