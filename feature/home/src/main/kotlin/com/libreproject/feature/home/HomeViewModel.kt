package com.libreproject.feature.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.data.RecentDocumentsStore
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.RecentDocument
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
import javax.inject.Inject

@Immutable
data class HomeUiState(
    val searchQuery: String = "",
    val selectedFamilyFilter: DocumentFamily? = null,
    val recentDocuments: List<RecentDocument> = emptyList(),
    val isCreatingDocument: Boolean = false,
)

sealed interface HomeIntent {
    data class UpdateSearchQuery(val query: String) : HomeIntent
    data class SelectFamilyFilter(val family: DocumentFamily?) : HomeIntent
    data object RequestOpenDeviceFile : HomeIntent
    data class OpenDocument(val uri: DocumentUri, val family: DocumentFamily? = null) : HomeIntent
    data class CreateNewDocument(val family: DocumentFamily) : HomeIntent
    data class TogglePin(val uri: DocumentUri, val pinned: Boolean) : HomeIntent
    data class RemoveRecent(val uri: DocumentUri) : HomeIntent
}

sealed interface HomeSideEffect {
    data object LaunchSystemFilePicker : HomeSideEffect
    data class NavigateToDocument(val uri: DocumentUri, val family: DocumentFamily?) : HomeSideEffect
    data class ShowErrorMessage(val detail: String) : HomeSideEffect
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val recentDocumentsStore: RecentDocumentsStore,
    private val sampleDocumentCreator: SampleDocumentCreator,
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val familyFilterFlow = MutableStateFlow<DocumentFamily?>(null)
    private val creatingFlow = MutableStateFlow(false)

    private val _sideEffects = Channel<HomeSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<HomeSideEffect> = _sideEffects.receiveAsFlow()

    val uiState: StateFlow<HomeUiState> = combine(
        searchQueryFlow,
        familyFilterFlow,
        recentDocumentsStore.observeRecentDocuments(),
        creatingFlow,
    ) { query, familyFilter, recents, isCreating ->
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
