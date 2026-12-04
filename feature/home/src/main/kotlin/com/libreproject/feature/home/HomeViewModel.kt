package com.libreproject.feature.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.data.RecentDocumentsStore
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.data.TemplateAndFontVault
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.model.CustomFontEntry
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentTemplateItem
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.RecentDocument
import com.libreproject.core.model.WebDavAccount
import dagger.hilt.android.lifecycle.HiltViewModel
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
    val activeVaultSheet: HomeVaultSheet? = null,
)

sealed interface HomeIntent {
    data class UpdateSearchQuery(val query: String) : HomeIntent
    data class SelectFamilyFilter(val family: DocumentFamily?) : HomeIntent
    data object RequestOpenDeviceFile : HomeIntent
    data class OpenDocument(val uri: DocumentUri, val family: DocumentFamily? = null) : HomeIntent
    data class CreateNewDocument(val family: DocumentFamily) : HomeIntent
    data class TogglePin(val uri: DocumentUri, val pinned: Boolean) : HomeIntent
    data class RemoveRecent(val uri: DocumentUri) : HomeIntent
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
    ) : HomeIntent
    data class RemoveWebDavAccount(val accountId: String) : HomeIntent
    data class TriggerWebDavSync(val account: WebDavAccount) : HomeIntent
}

sealed interface HomeSideEffect {
    data object LaunchSystemFilePicker : HomeSideEffect
    data class NavigateToDocument(val uri: DocumentUri, val family: DocumentFamily?) : HomeSideEffect
    data class ScheduleWebDavWork(val account: WebDavAccount) : HomeSideEffect
    data class ShowInfoMessage(val label: String) : HomeSideEffect
    data class ShowErrorMessage(val detail: String) : HomeSideEffect
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val recentDocumentsStore: RecentDocumentsStore,
    private val sampleDocumentCreator: SampleDocumentCreator,
    private val templateAndFontVault: TemplateAndFontVault,
    private val preferencesStore: UserPreferencesStore,
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val familyFilterFlow = MutableStateFlow<DocumentFamily?>(null)
    private val creatingFlow = MutableStateFlow(false)
    private val templatesFlow = MutableStateFlow<List<DocumentTemplateItem>>(emptyList())
    private val customFontsFlow = MutableStateFlow<List<CustomFontEntry>>(emptyList())
    private val activeVaultSheetFlow = MutableStateFlow<HomeVaultSheet?>(null)

    private val _sideEffects = Channel<HomeSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<HomeSideEffect> = _sideEffects.receiveAsFlow()

    init {
        refreshVaults()
    }

    private data class VaultSnapshot(
        val templates: List<DocumentTemplateItem>,
        val customFonts: List<CustomFontEntry>,
        val webDavAccounts: List<WebDavAccount>,
        val activeSheet: HomeVaultSheet?,
    )

    private val vaultSnapshotFlow: Flow<VaultSnapshot> = combine(
        templatesFlow,
        customFontsFlow,
        preferencesStore.preferences,
        activeVaultSheetFlow,
    ) { templates, fonts, prefs, sheet ->
        VaultSnapshot(
            templates = templates,
            customFonts = fonts,
            webDavAccounts = prefs.webDavAccounts.map { it.toModel() },
            activeSheet = sheet,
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
            activeVaultSheet = vault.activeSheet,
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
            is HomeIntent.CreateNewDocument -> createNewSampleDocument(intent.family)
            is HomeIntent.TogglePin -> viewModelScope.launch {
                recentDocumentsStore.togglePin(intent.uri, intent.pinned)
            }
            is HomeIntent.RemoveRecent -> viewModelScope.launch {
                recentDocumentsStore.remove(intent.uri)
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
            is HomeIntent.DeleteTemplate -> viewModelScope.launch {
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
            is HomeIntent.RemoveCustomFont -> viewModelScope.launch {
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
                preferencesStore.upsertWebDavAccount(account)
            }
            is HomeIntent.RemoveWebDavAccount -> viewModelScope.launch {
                preferencesStore.removeWebDavAccount(intent.accountId)
            }
            is HomeIntent.TriggerWebDavSync -> {
                _sideEffects.trySend(HomeSideEffect.ScheduleWebDavWork(intent.account))
            }
        }
    }

    private fun refreshVaults() {
        viewModelScope.launch {
            templatesFlow.value = templateAndFontVault.listTemplates()
            customFontsFlow.value = templateAndFontVault.listCustomFonts()
        }
    }

    private fun createNewSampleDocument(family: DocumentFamily) {
        if (creatingFlow.value) return
        viewModelScope.launch {
            creatingFlow.value = true
            sampleDocumentCreator.createNewDocument(family)
                .onSuccess { uri ->
                    _sideEffects.trySend(HomeSideEffect.NavigateToDocument(uri, family))
                }
                .onFailure { error ->
                    _sideEffects.trySend(HomeSideEffect.ShowErrorMessage(error.message.orEmpty()))
                }
            creatingFlow.value = false
        }
    }
}
