package com.libreproject.feature.basestudio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.libreproject.core.data.OdbArchiveInspector
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.LibreErrorState
import com.libreproject.core.designsystem.LibreLoadingState
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbArchiveSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
sealed interface BaseStudioUiState {
    data object Loading : BaseStudioUiState
    data class Loaded(val summary: OdbArchiveSummary) : BaseStudioUiState
    data class Error(val message: String) : BaseStudioUiState
}

@HiltViewModel
class BaseStudioViewModel @Inject constructor(
    private val odbInspector: OdbArchiveInspector,
) : ViewModel() {

    private val _uiState = MutableStateFlow<BaseStudioUiState>(BaseStudioUiState.Loading)
    val uiState: StateFlow<BaseStudioUiState> = _uiState.asStateFlow()

    fun load(uri: DocumentUri) {
        viewModelScope.launch {
            _uiState.value = BaseStudioUiState.Loading
            odbInspector.inspect(uri)
                .onSuccess { summary -> _uiState.value = BaseStudioUiState.Loaded(summary) }
                .onFailure { err -> _uiState.value = BaseStudioUiState.Error(err.message ?: "Failed to inspect ODB") }
        }
    }
}

@Composable
fun BaseStudioRoute(
    documentUri: DocumentUri,
    onClose: () -> Unit,
    viewModel: BaseStudioViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(documentUri) {
        viewModel.load(documentUri)
    }

    BaseStudioScreen(
        uiState = uiState,
        onRetry = { viewModel.load(documentUri) },
        onClose = onClose,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BaseStudioScreen(
    uiState: BaseStudioUiState,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.base_action_back),
                        )
                    }
                },
                title = {
                    val title = (uiState as? BaseStudioUiState.Loaded)?.summary?.displayName ?: "LibreOffice Base"
                    Text(text = title)
                },
            )
        },
    ) { innerPadding ->
        when (uiState) {
            BaseStudioUiState.Loading -> LibreLoadingState(
                message = stringResource(R.string.base_loading),
                modifier = Modifier.padding(innerPadding),
            )
            is BaseStudioUiState.Error -> LibreErrorState(
                title = stringResource(R.string.base_error_title),
                detail = uiState.message,
                onRetry = onRetry,
                modifier = Modifier.padding(innerPadding),
            )
            is BaseStudioUiState.Loaded -> {
                val summary = uiState.summary
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(LibreSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                ) {
                    item { DocumentFamilyBadge(family = DocumentFamily.BASE) }
                    item {
                        OdbSectionCard(
                            title = stringResource(R.string.base_section_engine),
                            entries = listOf(summary.databaseEngine),
                        )
                    }
                    item {
                        OdbSectionCard(
                            title = stringResource(R.string.base_section_tables),
                            entries = summary.tableEntries,
                        )
                    }
                    item {
                        OdbSectionCard(
                            title = stringResource(R.string.base_section_queries),
                            entries = summary.queryEntries,
                        )
                    }
                    item {
                        OdbSectionCard(
                            title = stringResource(R.string.base_section_forms),
                            entries = summary.formEntries,
                        )
                    }
                    item {
                        OdbSectionCard(
                            title = stringResource(R.string.base_section_reports),
                            entries = summary.reportEntries,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OdbSectionCard(
    title: String,
    entries: List<String>,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(LibreSpacing.md),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.base_empty_items),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entries.forEach { entry ->
                    Text(text = "• $entry", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BaseStudioPreview() {
    LibreTheme {
        BaseStudioScreen(
            uiState = BaseStudioUiState.Loaded(
                OdbArchiveSummary(
                    displayName = "Inventory.odb",
                    databaseEngine = "Embedded Firebird",
                    tableEntries = listOf("database/firebird.fdb"),
                    queryEntries = listOf("ActiveInventory"),
                    formEntries = listOf("Obj11"),
                    reportEntries = emptyList(),
                ),
            ),
            onRetry = {},
            onClose = {},
        )
    }
}
