package com.libreproject.feature.suite.writer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.feature.suite.R

enum class LokSearchCommand(val code: Int) {
    FIND(0),
    REPLACE(2),
    REPLACE_ALL(3),
}

/**
 * Constructs upstream LibreOffice `.uno:ExecuteSearch` argument map supporting
 * regular expressions (`AlgorithmType = 1`), case sensitivity, direction, and replace.
 */
fun buildExecuteSearchUnoArgs(
    query: String,
    replaceQuery: String,
    command: LokSearchCommand,
    backward: Boolean,
    matchCase: Boolean,
    useRegex: Boolean,
): Map<String, UnoArgValue> = mapOf(
    "SearchItem.SearchString" to UnoArgValue.Str(query),
    "SearchItem.ReplaceString" to UnoArgValue.Str(replaceQuery),
    "SearchItem.Command" to UnoArgValue.Int32(command.code),
    "SearchItem.Backward" to UnoArgValue.Bool(backward),
    "SearchItem.AlgorithmType" to UnoArgValue.Int32(if (useRegex) 1 else 0),
    "SearchItem.TransliterateFlags" to UnoArgValue.Int32(if (matchCase) 0 else 256),
)

/**
 * Stateless regex-capable Find & Replace bar layered at the top of the document canvas.
 */
@Composable
fun WriterFindReplaceBar(
    state: SearchBarState,
    isReadOnly: Boolean,
    onQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onToggleReplaceExpanded: () -> Unit,
    onToggleMatchCase: () -> Unit,
    onToggleRegex: () -> Unit,
    onFindPrevious: () -> Unit,
    onFindNext: () -> Unit,
    onReplaceCurrent: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Opening the bar is the start of typing: without this the keys kept going into the document.
    val queryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { queryFocus.requestFocus() }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
            ) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = onQueryChange,
                    placeholder = { Text(text = stringResource(R.string.suite_search_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onFindNext() }),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(queryFocus),
                )
                IconButton(
                    onClick = onFindPrevious,
                    enabled = state.query.isNotEmpty(),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.suite_search_prev),
                    )
                }
                IconButton(
                    onClick = onFindNext,
                    enabled = state.query.isNotEmpty(),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.suite_search_next),
                    )
                }
                if (!isReadOnly) {
                    IconButton(onClick = onToggleReplaceExpanded) {
                        Icon(
                            imageVector = Icons.Outlined.FindReplace,
                            contentDescription = stringResource(R.string.suite_search_toggle_replace),
                            tint = if (state.isReplaceExpanded) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.suite_search_close),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                FilterChip(
                    selected = state.useRegex,
                    onClick = onToggleRegex,
                    label = { Text(text = stringResource(R.string.suite_search_regex)) },
                )
                FilterChip(
                    selected = state.matchCase,
                    onClick = onToggleMatchCase,
                    label = { Text(text = stringResource(R.string.suite_search_case)) },
                )
                if (state.query.isNotEmpty()) {
                    val statusText = when {
                        state.notFound -> stringResource(R.string.suite_search_not_found)
                        state.matchCount > 0 -> stringResource(R.string.suite_search_match_count, state.matchCount)
                        else -> ""
                    }
                    if (statusText.isNotEmpty()) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.notFound) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }

            if (state.isReplaceExpanded && !isReadOnly) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    OutlinedTextField(
                        value = state.replaceQuery,
                        onValueChange = onReplaceQueryChange,
                        placeholder = { Text(text = stringResource(R.string.suite_replace_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = onReplaceCurrent,
                        enabled = state.query.isNotEmpty(),
                    ) {
                        Text(text = stringResource(R.string.suite_search_replace_one))
                    }
                    FilledTonalButton(
                        onClick = onReplaceAll,
                        enabled = state.query.isNotEmpty(),
                    ) {
                        Text(text = stringResource(R.string.suite_search_replace_all))
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 420)
@Composable
private fun WriterFindReplaceBarPreview() {
    LibreTheme {
        WriterFindReplaceBar(
            state = SearchBarState(
                query = "Libre.*",
                replaceQuery = "OpenOffice",
                isReplaceExpanded = true,
                useRegex = true,
                matchCase = true,
                matchCount = 4,
            ),
            isReadOnly = false,
            onQueryChange = {},
            onReplaceQueryChange = {},
            onToggleReplaceExpanded = {},
            onToggleMatchCase = {},
            onToggleRegex = {},
            onFindPrevious = {},
            onFindNext = {},
            onReplaceCurrent = {},
            onReplaceAll = {},
            onClose = {},
        )
    }
}
