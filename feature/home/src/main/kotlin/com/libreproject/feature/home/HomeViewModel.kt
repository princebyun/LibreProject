package com.libreproject.feature.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.data.RecentDocumentsStore
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.data.TemplateAndFontVault
import com.libreproject.core.data.UnsavedEditsPendingException
import com.libreproject.core.data.WebDavCredentialStore
import com.libreproject.core.data.WebDavSyncRequest
import com.libreproject.core.data.WebDavSyncScheduler
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.model.CustomFontEntry
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentFormatPreference
import com.libreproject.core.model.DocumentTemplateItem
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.RecentDocument
import com.libreproject.core.model.WebDavAccount
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

enum class HomeVaultSheet {
    TEMPLATES,
    FONTS,
    CLOUD_ACCOUNTS,
}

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
    val activeVaultSheet: HomeVaultSheet? = null,
    val defaultFormatPreference: DocumentFormatPreference = DocumentFormatPreference.OFFICE_OPEN_XML,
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
    data class TogglePin(val uri: DocumentUri, val pinned: Boolean) : HomeIntent
    data class RemoveRecent(val uri: DocumentUri) : HomeIntent
    /** Deletes a document that exists only inside the app ([RecentDocument.isStoredInApp]). */
    data class DeleteAppDocument(val uri: DocumentUri) : HomeIntent
    /** Moves a document that exists only inside the app to [targetUri] on the device. */
    data class MoveAppDocument(val uri: DocumentUri, val targetUri: DocumentUri) : HomeIntent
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
}

sealed interface HomeSideEffect {
    data object LaunchSystemFilePicker : HomeSideEffect
    data class NavigateToDocument(val uri: DocumentUri, val family: DocumentFamily?) : HomeSideEffect
    /** A background upload to [account] was queued. */
    data class WebDavSyncScheduled(val account: WebDavAccount) : HomeSideEffect

    /** Nothing can be synced to [account]: no recent document is a local file the worker can read. */
    data class WebDavNothingToSync(val account: WebDavAccount) : HomeSideEffect
    data object AppDocumentDeleted : HomeSideEffect
    data object AppDocumentMoved : HomeSideEffect
    /** The document inside the app was kept: it is open or still has unsaved edits. */
    data object AppDocumentInUse : HomeSideEffect
    data class AppDocumentRemovalFailed(val detail: String) : HomeSideEffect
    data class ShowInfoMessage(val label: String) : HomeSideEffect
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
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val familyFilterFlow = MutableStateFlow<DocumentFamily?>(null)
    private val creatingFlow = MutableStateFlow(false)
    private val templatesFlow = MutableStateFlow<List<DocumentTemplateItem>>(emptyList())
    private val customFontsFlow = MutableStateFlow<List<CustomFontEntry>>(emptyList())
    private val activeVaultSheetFlow = MutableStateFlow<HomeVaultSheet?>(null)
    private val accountsWithSecretFlow = MutableStateFlow<Set<String>>(emptySet())

    private val _sideEffects = Channel<HomeSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<HomeSideEffect> = _sideEffects.receiveAsFlow()

    init {
        refreshVaults()
        viewModelScope.launch { recentDocumentsStore.restoreAppDocuments() }
    }

    private data class VaultSnapshot(
        val templates: List<DocumentTemplateItem>,
        val customFonts: List<CustomFontEntry>,
        val webDavAccounts: List<WebDavAccount>,
        val accountsWithSecret: Set<String>,
        val activeSheet: HomeVaultSheet?,
        val defaultFormatPreference: DocumentFormatPreference,
    )

    private val vaultSnapshotFlow: Flow<VaultSnapshot> = combine(
        templatesFlow,
        customFontsFlow,
        preferencesStore.preferences,
        accountsWithSecretFlow,
        activeVaultSheetFlow,
    ) { templates, fonts, prefs, withSecret, sheet ->
        VaultSnapshot(
            templates = templates,
            customFonts = fonts,
            webDavAccounts = prefs.webDavAccounts.map { it.toModel() },
            accountsWithSecret = withSecret,
            activeSheet = sheet,
            defaultFormatPreference = prefs.resolvedDefaultFormatPreference(),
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
            activeVaultSheet = vault.activeSheet,
            defaultFormatPreference = vault.defaultFormatPreference,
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
            is HomeIntent.CreateNewDocument -> createNewSampleDocument(
                family = intent.family,
                format = intent.format,
                titleBase = intent.titleBase,
            )
            is HomeIntent.CreateNewDocumentAtUri -> createNewDocumentAtUri(
                family = intent.family,
                targetUri = intent.targetUri,
                format = intent.format,
            )
            is HomeIntent.SetDefaultFormatPreference -> viewModelScope.launch {
                preferencesStore.setDefaultFormatPreference(intent.preference)
            }
            is HomeIntent.TogglePin -> viewModelScope.launch {
                recentDocumentsStore.togglePin(intent.uri, intent.pinned)
            }
            is HomeIntent.RemoveRecent -> viewModelScope.launch {
                recentDocumentsStore.remove(intent.uri)
            }
            is HomeIntent.DeleteAppDocument -> removeAppDocument(HomeSideEffect.AppDocumentDeleted) {
                recentDocumentsStore.deleteAppDocument(intent.uri)
            }
            is HomeIntent.MoveAppDocument -> removeAppDocument(HomeSideEffect.AppDocumentMoved) {
                recentDocumentsStore.moveAppDocumentTo(intent.uri, intent.targetUri)
            }
            is HomeIntent.OpenVaultSheet -> {
                activeVaultSheetFlow.value = intent.sheet
                if (intent.sheet != null) refreshVaults()
            }
            is HomeIntent.CreateFromTemplate -> viewModelScope.launch {
                creatingFlow.value = true
                templateAndFontVault.createDocumentFromTemplate(intent.template)
                    .onSuccess { uri ->
                        _sideEffects.trySend(HomeSideEffect.NavigateToDocument(uri, intent.template.family))
                    }
                    .onFailure { err ->
                        _sideEffects.trySend(HomeSideEffect.ShowErrorMessage(err.message.orEmpty()))
                    }
                creatingFlow.value = false
            }
            is HomeIntent.ImportTemplate -> viewModelScope.launch {
                templateAndFontVault.importTemplate(intent.uri)
                    .onSuccess { imported ->
                        refreshVaults()
                        _sideEffects.trySend(HomeSideEffect.ShowInfoMessage(imported.displayName))
                    }
                    .onFailure { err ->
                        _sideEffects.trySend(HomeSideEffect.ShowErrorMessage(err.message.orEmpty()))
                    }
            }
            is HomeIntent.DeleteTemplate -> launchReportingFailure {
                templateAndFontVault.deleteTemplate(intent.templateId)
                refreshVaults()
            }
            is HomeIntent.ImportCustomFont -> viewModelScope.launch {
                templateAndFontVault.importFont(intent.uri)
                    .onSuccess { imported ->
                        refreshVaults()
                        _sideEffects.trySend(HomeSideEffect.ShowInfoMessage(imported.familyName))
                    }
                    .onFailure { err ->
                        _sideEffects.trySend(HomeSideEffect.ShowErrorMessage(err.message.orEmpty()))
                    }
            }
            is HomeIntent.RemoveCustomFont -> launchReportingFailure {
                templateAndFontVault.removeFont(intent.fontId)
                refreshVaults()
            }
            is HomeIntent.AddWebDavAccount -> viewModelScope.launch {
                val account = WebDavAccount(
                    id = UUID.randomUUID().toString(),
                    displayName = intent.displayName,
                    serverBaseUrl = intent.serverBaseUrl,
                    username = intent.username,
                    remoteRootPath = intent.remoteRootPath.ifBlank { "/Documents" },
                )
                if (intent.secret.isNotEmpty()) {
                    val saved = runCatching { credentialStore.save(account.id, intent.secret) }
                    if (saved.isFailure) {
                        _sideEffects.trySend(
                            HomeSideEffect.ShowErrorMessage(saved.exceptionOrNull()?.message.orEmpty()),
                        )
                        return@launch
                    }
                }
                preferencesStore.upsertWebDavAccount(account)
                refreshCredentials()
            }
            is HomeIntent.SetWebDavSecret -> viewModelScope.launch {
                val op = runCatching {
                    if (intent.secret.isEmpty()) {
                        credentialStore.remove(intent.accountId)
                    } else {
                        credentialStore.save(intent.accountId, intent.secret)
                    }
                }
                if (op.isFailure) {
                    _sideEffects.trySend(
                        HomeSideEffect.ShowErrorMessage(op.exceptionOrNull()?.message.orEmpty()),
                    )
                }
                refreshCredentials()
            }
            is HomeIntent.RemoveWebDavAccount -> viewModelScope.launch {
                preferencesStore.removeWebDavAccount(intent.accountId)
                runCatching { credentialStore.remove(intent.accountId) }
                refreshCredentials()
            }
            is HomeIntent.TriggerWebDavSync -> launchReportingFailure { scheduleWebDavSync(intent.account) }
        }
    }

    private fun removeAppDocument(done: HomeSideEffect, action: suspend () -> Result<Unit>) {
        viewModelScope.launch {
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
        val effect = when (webDavSyncScheduler.syncMostRecentLocalDocument(account)) {
            is WebDavSyncRequest.Scheduled -> HomeSideEffect.WebDavSyncScheduled(account)
            WebDavSyncRequest.NothingToSync -> HomeSideEffect.WebDavNothingToSync(account)
        }
        _sideEffects.trySend(effect)
    }

    private fun refreshCredentials() {
        viewModelScope.launch {
            accountsWithSecretFlow.value = runCatching { credentialStore.accountsWithSecret() }
                .getOrDefault(emptySet())
        }
    }

    private fun refreshVaults() {
        refreshCredentials()
        // Runs from init: a disk error here (full storage while seeding built-in templates) must
        // become a message, not an uncaught exception that crashes every launch.
        launchReportingFailure {
            templatesFlow.value = templateAndFontVault.listTemplates()
            customFontsFlow.value = templateAndFontVault.listCustomFonts()
        }
    }

    /** [viewModelScope] has no exception handler: report a failure of [block] instead of crashing. */
    private fun launchReportingFailure(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _sideEffects.trySend(HomeSideEffect.ShowErrorMessage(failure.message.orEmpty()))
            }
        }
    }

    private fun createNewSampleDocument(
        family: DocumentFamily,
        format: ExportFormat?,
        titleBase: String?,
    ) {
        if (creatingFlow.value) return
        viewModelScope.launch {
            creatingFlow.value = true
            try {
                val pref = uiState.value.defaultFormatPreference
                sampleDocumentCreator.createNewDocument(
                    family = family,
                    titleBase = titleBase,
                    format = format,
                    preference = pref,
                )
                    .onSuccess { uri ->
                        _sideEffects.trySend(HomeSideEffect.NavigateToDocument(uri, family))
                    }
                    .onFailure { error ->
                        _sideEffects.trySend(HomeSideEffect.ShowErrorMessage(error.message.orEmpty()))
                    }
            } finally {
                creatingFlow.value = false
            }
        }
    }

    private fun createNewDocumentAtUri(
        family: DocumentFamily,
        targetUri: DocumentUri,
        format: ExportFormat?,
    ) {
        if (creatingFlow.value) return
        viewModelScope.launch {
            creatingFlow.value = true
            try {
                val pref = uiState.value.defaultFormatPreference
                sampleDocumentCreator.createNewDocumentAtUri(
                    family = family,
                    targetUri = targetUri,
                    format = format,
                    preference = pref,
                )
                    .onSuccess { uri ->
                        _sideEffects.trySend(HomeSideEffect.NavigateToDocument(uri, family))
                    }
                    .onFailure { error ->
                        _sideEffects.trySend(HomeSideEffect.ShowErrorMessage(error.message.orEmpty()))
                    }
            } finally {
                creatingFlow.value = false
            }
        }
    }
}
