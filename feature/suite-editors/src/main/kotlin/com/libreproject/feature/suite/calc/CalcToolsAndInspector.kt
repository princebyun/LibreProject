package com.libreproject.feature.suite.calc

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.PivotTableChart
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material.icons.outlined.WrapText
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import com.libreproject.feature.suite.R

/**
 * Adaptive Calc action ribbon supporting cell formatting, number formats, Sort & AutoFilter
 * popup, Freeze Panes popup, Pivot Table launcher, and automatic in-place `chart2` contextual controls.
 */
@Composable
fun CalcToolbarStrip(
    formattingState: FormattingToolbarState,
    calcState: CalcSpreadsheetState,
    isReadOnly: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onSelectFreezeMode: (CalcFreezeMode) -> Unit,
    onExitChartEditing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (calcState.activeChartEditing) {
        Chart2InPlaceBar(
            isReadOnly = isReadOnly,
            onExecuteUno = onExecuteUno,
            onExitChartEditing = onExitChartEditing,
            modifier = modifier,
        )
        return
    }

    var sortFilterMenuOpen by remember { mutableStateOf(false) }
    var freezeMenuOpen by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
        ) {
            IconButton(
                onClick = { onExecuteUno(UnoCommand.UNDO, emptyMap()) },
                enabled = !isReadOnly && formattingState.canUndo,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(R.string.suite_fmt_undo))
            }
            IconButton(
                onClick = { onExecuteUno(UnoCommand.REDO, emptyMap()) },
                enabled = !isReadOnly && formattingState.canRedo,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = stringResource(R.string.suite_fmt_redo))
            }

            IconButton(
                onClick = { onExecuteUno(UnoCommand.BOLD, emptyMap()) },
                enabled = !isReadOnly,
            ) {
                Icon(
                    imageVector = Icons.Outlined.FormatBold,
                    contentDescription = stringResource(R.string.suite_fmt_bold),
                    tint = if (formattingState.isBold) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = { onExecuteUno(UnoCommand.ITALIC, emptyMap()) },
                enabled = !isReadOnly,
            ) {
                Icon(
                    imageVector = Icons.Outlined.FormatItalic,
                    contentDescription = stringResource(R.string.suite_fmt_italic),
                    tint = if (formattingState.isItalic) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_CURRENCY, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text("₩") },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_PERCENT, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text("%") },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_INC_DECIMALS, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(".0+") },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_DEC_DECIMALS, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(".0-") },
            )

            IconButton(
                onClick = { onExecuteUno(UnoCommand.CALC_WRAP_TEXT, emptyMap()) },
                enabled = !isReadOnly,
            ) {
                Icon(Icons.Outlined.WrapText, contentDescription = stringResource(R.string.suite_calc_wrap_text))
            }
            IconButton(
                onClick = { onExecuteUno(UnoCommand.CALC_TOGGLE_MERGE_CELLS, emptyMap()) },
                enabled = !isReadOnly,
            ) {
                Icon(Icons.Outlined.GridOn, contentDescription = stringResource(R.string.suite_calc_merge_cells))
            }

            Box {
                FilterChip(
                    selected = calcState.isAutoFilterActive,
                    onClick = { sortFilterMenuOpen = true },
                    enabled = !isReadOnly,
                    leadingIcon = { Icon(Icons.Outlined.FilterList, contentDescription = null) },
                    label = { Text(stringResource(R.string.suite_calc_sort_filter_btn)) },
                )
                DropdownMenu(
                    expanded = sortFilterMenuOpen,
                    onDismissRequest = { sortFilterMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_sort_asc)) },
                        onClick = {
                            sortFilterMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_SORT_ASCENDING, emptyMap())
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_sort_desc)) },
                        onClick = {
                            sortFilterMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_SORT_DESCENDING, emptyMap())
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_sort_custom)) },
                        onClick = {
                            sortFilterMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_DATA_SORT, emptyMap())
                        },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_autofilter_toggle)) },
                        onClick = {
                            sortFilterMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_AUTO_FILTER, emptyMap())
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_standard_filter)) },
                        onClick = {
                            sortFilterMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_STANDARD_FILTER, emptyMap())
                        },
                    )
                }
            }

            Box {
                FilterChip(
                    selected = calcState.isFrozenPanes,
                    onClick = { freezeMenuOpen = true },
                    leadingIcon = { Icon(Icons.Outlined.ViewColumn, contentDescription = null) },
                    label = { Text(stringResource(R.string.suite_calc_freeze_btn)) },
                )
                DropdownMenu(
                    expanded = freezeMenuOpen,
                    onDismissRequest = { freezeMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_freeze_cursor)) },
                        onClick = {
                            freezeMenuOpen = false
                            onSelectFreezeMode(CalcFreezeMode.AT_CURSOR)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_freeze_first_row)) },
                        onClick = {
                            freezeMenuOpen = false
                            onSelectFreezeMode(CalcFreezeMode.FIRST_ROW)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_freeze_first_col)) },
                        onClick = {
                            freezeMenuOpen = false
                            onSelectFreezeMode(CalcFreezeMode.FIRST_COLUMN)
                        },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_freeze_clear)) },
                        enabled = calcState.isFrozenPanes,
                        onClick = {
                            freezeMenuOpen = false
                            onSelectFreezeMode(CalcFreezeMode.UNFREEZE)
                        },
                    )
                }
            }

            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_PIVOT_TABLE_RUN, emptyMap()) },
                enabled = !isReadOnly,
                leadingIcon = { Icon(Icons.Outlined.PivotTableChart, contentDescription = null) },
                label = { Text(stringResource(R.string.suite_calc_pivot_btn)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.INSERT_OBJECT_CHART, emptyMap()) },
                enabled = !isReadOnly,
                leadingIcon = { Icon(Icons.Outlined.BarChart, contentDescription = null) },
                label = { Text(stringResource(R.string.suite_calc_chart_insert)) },
            )
        }
    }
}

@Composable
private fun Chart2InPlaceBar(
    isReadOnly: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onExitChartEditing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            Icon(
                imageVector = Icons.Outlined.BarChart,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Text(
                text = stringResource(R.string.suite_calc_chart_mode_badge),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            FilledTonalButton(
                onClick = { onExecuteUno(UnoCommand.CHART_DIAGRAM_TYPE, emptyMap()) },
                enabled = !isReadOnly,
            ) { Text(stringResource(R.string.suite_calc_chart_type)) }
            FilledTonalButton(
                onClick = { onExecuteUno(UnoCommand.CHART_DATA_RANGES, emptyMap()) },
                enabled = !isReadOnly,
            ) { Text(stringResource(R.string.suite_calc_chart_data_ranges)) }
            OutlinedButton(
                onClick = { onExecuteUno(UnoCommand.CHART_FORMAT_AREA, emptyMap()) },
                enabled = !isReadOnly,
            ) { Text(stringResource(R.string.suite_calc_chart_format)) }
            TextButton(onClick = onExitChartEditing) {
                Text(stringResource(R.string.suite_calc_chart_exit))
            }
        }
    }
}

/**
 * Multi-deck Calc Inspector hosted in the tablet docked side panel (Expanded) or
 * mobile ModalBottomSheet (Compact/Medium), exposing Freeze Panes, row/column tools,
 * Pivot Table, Conditional Formatting, Data Validation, Chart2, Styles, Comments, and Track Changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalcInspectorDecks(
    activeDeck: InspectorDeckType,
    session: DocumentSession,
    calcState: CalcSpreadsheetState,
    zoomPercent: Int,
    showZoomControls: Boolean,
    activeSidebarJsDialog: JsDialogPayload?,
    comments: List<DocumentComment>,
    selectedCommentId: String?,
    trackChangesState: TrackChangesState,
    onSelectDeck: (InspectorDeckType) -> Unit,
    onZoomStep: (Int) -> Unit,
    onSelectPart: (Int) -> Unit,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onSelectFreezeMode: (CalcFreezeMode) -> Unit,
    onJsDialogAction: (dialogId: String, widgetId: String, action: String, data: String?) -> Unit,
    onAddComment: (String) -> Unit,
    onReplyComment: (parentId: String, text: String) -> Unit,
    onResolveComment: (String) -> Unit,
    onDeleteComment: (String) -> Unit,
    onRequestCompareDocument: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val decks = InspectorDeckType.entries
    val selectedIdx = decks.indexOf(activeDeck).coerceAtLeast(0)

    Surface(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth()) {
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedIdx,
                edgePadding = LibreSpacing.xs,
                modifier = Modifier.fillMaxWidth(),
            ) {
                decks.forEach { deck ->
                    Tab(
                        selected = deck == activeDeck,
                        onClick = { onSelectDeck(deck) },
                        text = {
                            Text(
                                text = stringResource(deck.calcDeckTitleRes()),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            when (activeDeck) {
                InspectorDeckType.NAVIGATOR -> CalcNavigatorDeck(
                    session = session,
                    calcState = calcState,
                    zoomPercent = zoomPercent,
                    showZoomControls = showZoomControls,
                    onZoomStep = onZoomStep,
                    onSelectPart = onSelectPart,
                    onExecuteUno = onExecuteUno,
                    onSelectFreezeMode = onSelectFreezeMode,
                )
                InspectorDeckType.PROPERTIES -> CalcDataToolsDeck(
                    isReadOnly = session.isReadOnly,
                    calcState = calcState,
                    activeSidebarJsDialog = activeSidebarJsDialog,
                    onExecuteUno = onExecuteUno,
                    onJsDialogAction = onJsDialogAction,
                )
                InspectorDeckType.STYLES -> CalcStylesDeck(
                    isReadOnly = session.isReadOnly,
                    activeSidebarJsDialog = activeSidebarJsDialog,
                    onExecuteUno = onExecuteUno,
                    onJsDialogAction = onJsDialogAction,
                )
                InspectorDeckType.COMMENTS -> CalcCommentsDeck(
                    isReadOnly = session.isReadOnly,
                    comments = comments,
                    selectedCommentId = selectedCommentId,
                    onAddComment = onAddComment,
                    onReplyComment = onReplyComment,
                    onResolveComment = onResolveComment,
                    onDeleteComment = onDeleteComment,
                )
                InspectorDeckType.TRACK_CHANGES -> CalcTrackChangesDeck(
                    isReadOnly = session.isReadOnly,
                    state = trackChangesState,
                    onExecuteUno = onExecuteUno,
                    onRequestCompareDocument = onRequestCompareDocument,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalcNavigatorDeck(
    session: DocumentSession,
    calcState: CalcSpreadsheetState,
    zoomPercent: Int,
    showZoomControls: Boolean,
    onZoomStep: (Int) -> Unit,
    onSelectPart: (Int) -> Unit,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onSelectFreezeMode: (CalcFreezeMode) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
    ) {
        if (showZoomControls) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    IconButton(onClick = { onZoomStep(-200) }) {
                        Icon(Icons.Outlined.ZoomOut, contentDescription = stringResource(R.string.suite_zoom_out))
                    }
                    Text(
                        text = stringResource(R.string.suite_zoom_percent, zoomPercent),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    IconButton(onClick = { onZoomStep(200) }) {
                        Icon(Icons.Outlined.ZoomIn, contentDescription = stringResource(R.string.suite_zoom_in))
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xxs))
            }
        }

        item {
            Text(
                text = stringResource(R.string.suite_calc_freeze_btn),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                AssistChip(
                    onClick = { onSelectFreezeMode(CalcFreezeMode.AT_CURSOR) },
                    label = { Text(stringResource(R.string.suite_calc_freeze_cursor)) },
                )
                AssistChip(
                    onClick = { onSelectFreezeMode(CalcFreezeMode.FIRST_ROW) },
                    label = { Text(stringResource(R.string.suite_calc_freeze_first_row)) },
                )
                AssistChip(
                    onClick = { onSelectFreezeMode(CalcFreezeMode.FIRST_COLUMN) },
                    label = { Text(stringResource(R.string.suite_calc_freeze_first_col)) },
                )
                if (calcState.isFrozenPanes) {
                    AssistChip(
                        onClick = { onSelectFreezeMode(CalcFreezeMode.UNFREEZE) },
                        label = { Text(stringResource(R.string.suite_calc_freeze_clear)) },
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }

        item {
            Text(
                text = stringResource(R.string.suite_calc_section_rows_cols),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_INSERT_ROWS_BEFORE, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_insert_row)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_DELETE_ROWS, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_delete_row)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_INSERT_COLUMNS_BEFORE, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_insert_col)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_DELETE_COLUMNS, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_delete_col)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_OPTIMAL_COLUMN_WIDTH, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_optimal_col_width)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_OPTIMAL_ROW_HEIGHT, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_optimal_row_height)) },
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }

        item {
            val engineLabel = when (session.runtimeMode) {
                EngineRuntimeMode.FULL_LIBREOFFICE_KIT -> stringResource(R.string.suite_engine_full)
                EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE -> stringResource(R.string.suite_engine_embedded)
            }
            Text(
                text = engineLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.suite_parts_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = LibreSpacing.xs),
            )
        }
        items(session.parts, key = { "${it.index}_${it.hash}" }) { part ->
            ListItem(
                headlineContent = { Text(text = part.name) },
                supportingContent = { Text(text = "#${part.index + 1}") },
                modifier = Modifier.clickable { onSelectPart(part.index) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalcDataToolsDeck(
    isReadOnly: Boolean,
    calcState: CalcSpreadsheetState,
    activeSidebarJsDialog: JsDialogPayload?,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onJsDialogAction: (String, String, String, String?) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        item {
            Text(
                text = stringResource(R.string.suite_calc_section_data_tools),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_SORT_ASCENDING, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_sort_asc)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_SORT_DESCENDING, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_sort_desc)) }
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_DATA_SORT, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_sort_custom)) }
                FilterChip(
                    selected = calcState.isAutoFilterActive,
                    onClick = { onExecuteUno(UnoCommand.CALC_AUTO_FILTER, emptyMap()) },
                    enabled = !isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_autofilter_toggle)) },
                )
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_PIVOT_TABLE_RUN, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_pivot_create)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_PIVOT_TABLE_RECALC, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_pivot_recalc)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_PIVOT_TABLE_DELETE, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_pivot_delete)) }
            }
        }

        item {
            HorizontalDivider()
            Text(
                text = stringResource(R.string.suite_calc_section_cond_validation),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = LibreSpacing.xs),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_CONDITIONAL_FORMAT_DIALOG, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_cond_condition)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_COLOR_SCALE_DIALOG, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_cond_color_scale)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_DATA_BAR_DIALOG, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_cond_data_bar)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_CONDITIONAL_FORMAT_MANAGER, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_cond_manager)) }
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.CALC_VALIDATION_DIALOG, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_data_validation)) }
            }
        }

        item {
            HorizontalDivider()
            Text(
                text = stringResource(R.string.suite_calc_section_chart2),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = LibreSpacing.xs),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                Button(
                    onClick = { onExecuteUno(UnoCommand.INSERT_OBJECT_CHART, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_chart_insert)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CHART_DIAGRAM_TYPE, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_chart_type)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.CHART_DATA_RANGES, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_chart_data_ranges)) }
            }
        }

        if (activeSidebarJsDialog != null) {
            item {
                HorizontalDivider()
                JsDialogSidebarHost(
                    payload = activeSidebarJsDialog,
                    onWidgetAction = onJsDialogAction,
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalcStylesDeck(
    isReadOnly: Boolean,
    activeSidebarJsDialog: JsDialogPayload?,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onJsDialogAction: (String, String, String, String?) -> Unit,
) {
    val cellStyles = listOf(
        R.string.suite_calc_style_default to "Default",
        R.string.suite_calc_style_heading to "Heading",
        R.string.suite_calc_style_accent to "Accent",
        R.string.suite_calc_style_good to "Good",
        R.string.suite_calc_style_bad to "Bad",
        R.string.suite_calc_style_neutral to "Neutral",
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        item {
            Button(
                onClick = { onExecuteUno(UnoCommand.DESIGNER_DIALOG, emptyMap()) },
                enabled = !isReadOnly,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.suite_writer_tool_styles_manager))
            }
        }
        item {
            Text(
                text = stringResource(R.string.suite_calc_quick_styles_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                cellStyles.forEach { (labelRes, styleName) ->
                    AssistChip(
                        onClick = {
                            onExecuteUno(
                                UnoCommand.STYLE_APPLY,
                                mapOf(
                                    "Style" to UnoArgValue.Str(styleName),
                                    "FamilyName" to UnoArgValue.Str("CellStyles"),
                                ),
                            )
                        },
                        enabled = !isReadOnly,
                        label = { Text(stringResource(labelRes)) },
                    )
                }
            }
        }
        if (activeSidebarJsDialog != null) {
            item {
                HorizontalDivider()
                JsDialogSidebarHost(
                    payload = activeSidebarJsDialog,
                    onWidgetAction = onJsDialogAction,
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                )
            }
        }
    }
}

@Composable
private fun CalcCommentsDeck(
    isReadOnly: Boolean,
    comments: List<DocumentComment>,
    selectedCommentId: String?,
    onAddComment: (String) -> Unit,
    onReplyComment: (String, String) -> Unit,
    onResolveComment: (String) -> Unit,
    onDeleteComment: (String) -> Unit,
) {
    var draftComment by remember { mutableStateOf("") }
    val rootComments = comments.filter { it.parentId == null }
    val repliesByParent = comments.filter { it.parentId != null }.groupBy { it.parentId }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        if (!isReadOnly) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    OutlinedTextField(
                        value = draftComment,
                        onValueChange = { draftComment = it },
                        placeholder = { Text(stringResource(R.string.suite_comments_add_hint)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            val text = draftComment.trim()
                            if (text.isNotEmpty()) {
                                onAddComment(text)
                                draftComment = ""
                            }
                        },
                        enabled = draftComment.isNotBlank(),
                    ) { Text(stringResource(R.string.suite_comments_add_button)) }
                }
            }
        }

        if (rootComments.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.suite_comments_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(rootComments, key = { it.id }) { comment ->
                val isSelected = comment.id == selectedCommentId
                val replies = repliesByParent[comment.id].orEmpty()
                var replyText by remember(comment.id) { mutableStateOf("") }

                OutlinedCard(
                    border = if (isSelected) {
                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(LibreSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    ) {
                        Text(text = comment.author.ifBlank { "Author" }, style = MaterialTheme.typography.titleSmall)
                        Text(text = comment.text, style = MaterialTheme.typography.bodyMedium)
                        replies.forEach { reply ->
                            Text(
                                text = "${reply.author}: ${reply.text}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!isReadOnly) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                            ) {
                                OutlinedTextField(
                                    value = replyText,
                                    onValueChange = { replyText = it },
                                    placeholder = { Text(stringResource(R.string.suite_comments_reply_hint)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        val clean = replyText.trim()
                                        if (clean.isNotEmpty()) {
                                            onReplyComment(comment.id, clean)
                                            replyText = ""
                                        }
                                    },
                                    enabled = replyText.isNotBlank(),
                                ) { Text(stringResource(R.string.suite_comments_reply_send)) }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = { onResolveComment(comment.id) }) {
                                    Text(stringResource(R.string.suite_comments_resolve))
                                }
                                TextButton(onClick = { onDeleteComment(comment.id) }) {
                                    Text(stringResource(R.string.suite_comments_delete))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalcTrackChangesDeck(
    isReadOnly: Boolean,
    state: TrackChangesState,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onRequestCompareDocument: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = stringResource(R.string.suite_track_record), style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = state.isRecording,
                    onCheckedChange = { onExecuteUno(UnoCommand.TRACK_CHANGES, emptyMap()) },
                    enabled = !isReadOnly,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = stringResource(R.string.suite_track_show), style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = state.isShowingChanges,
                    onCheckedChange = { onExecuteUno(UnoCommand.SHOW_TRACKED_CHANGES, emptyMap()) },
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.ACCEPT_ALL_TRACKED_CHANGES, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_track_accept_all)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.REJECT_ALL_TRACKED_CHANGES, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_track_reject_all)) }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
            FilledTonalButton(
                onClick = onRequestCompareDocument,
                enabled = !isReadOnly,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.CompareArrows,
                    contentDescription = null,
                    modifier = Modifier.padding(end = LibreSpacing.xs),
                )
                Text(stringResource(R.string.suite_compare_pick_button))
            }
        }
    }
}

private fun InspectorDeckType.calcDeckTitleRes(): Int = when (this) {
    InspectorDeckType.NAVIGATOR -> R.string.suite_deck_navigator
    InspectorDeckType.PROPERTIES -> R.string.suite_deck_properties
    InspectorDeckType.STYLES -> R.string.suite_deck_styles
    InspectorDeckType.COMMENTS -> R.string.suite_deck_comments
    InspectorDeckType.TRACK_CHANGES -> R.string.suite_deck_track_changes
}

@Preview(showBackground = true, widthDp = 720)
@Composable
private fun CalcToolbarStripPreview() {
    LibreTheme {
        CalcToolbarStrip(
            formattingState = FormattingToolbarState(isBold = true, canUndo = true),
            calcState = CalcSpreadsheetState(isFrozenPanes = true, isAutoFilterActive = true),
            isReadOnly = false,
            onExecuteUno = { _, _ -> },
            onSelectFreezeMode = {},
            onExitChartEditing = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 340, heightDp = 520)
@Composable
private fun CalcInspectorDecksPreview() {
    val sampleSession = DocumentSession(
        sessionId = SessionId("calc-preview"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///budget.ods"),
        workingFilePath = "/tmp/budget.ods",
        displayName = "FY2026_Budget.ods",
        mimeType = "application/vnd.oasis.opendocument.spreadsheet",
        family = DocumentFamily.CALC,
        pageOrPartCount = 2,
        currentPartIndex = 0,
        parts = listOf(DocumentPart(0, "Summary", "h0"), DocumentPart(1, "Details", "h1")),
        documentSizeTwips = TwipRect.A4_PAGE,
        isReadOnly = false,
        isModified = false,
        signatureState = SignatureState.NONE,
    )
    LibreTheme {
        CalcInspectorDecks(
            activeDeck = InspectorDeckType.PROPERTIES,
            session = sampleSession,
            calcState = CalcSpreadsheetState(isAutoFilterActive = true, isFrozenPanes = true),
            zoomPercent = 100,
            showZoomControls = false,
            activeSidebarJsDialog = null,
            comments = emptyList(),
            selectedCommentId = null,
            trackChangesState = TrackChangesState(),
            onSelectDeck = {},
            onZoomStep = {},
            onSelectPart = {},
            onExecuteUno = { _, _ -> },
            onSelectFreezeMode = {},
            onJsDialogAction = { _, _, _, _ -> },
            onAddComment = {},
            onReplyComment = { _, _ -> },
            onResolveComment = {},
            onDeleteComment = {},
            onRequestCompareDocument = {},
        )
    }
}
