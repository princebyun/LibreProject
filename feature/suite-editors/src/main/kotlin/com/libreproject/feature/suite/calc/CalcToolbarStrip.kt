package com.libreproject.feature.suite.calc

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatStrikethrough
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.PivotTableChart
import androidx.compose.material.icons.outlined.TableRows
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.FontFamilyAndSizeSelectors
import com.libreproject.feature.suite.FormattingToggleButton
import com.libreproject.feature.suite.R
import com.libreproject.feature.suite.ToolbarSectionDivider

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
    customFontFamilies: List<String> = emptyList(),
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

    val editable = !isReadOnly
    var rowsColsMenuOpen by remember { mutableStateOf(false) }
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
                enabled = editable && formattingState.canUndo,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(R.string.suite_fmt_undo))
            }
            IconButton(
                onClick = { onExecuteUno(UnoCommand.REDO, emptyMap()) },
                enabled = editable && formattingState.canRedo,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = stringResource(R.string.suite_fmt_redo))
            }

            ToolbarSectionDivider()

            FontFamilyAndSizeSelectors(
                fontName = formattingState.fontName,
                fontSizePt = formattingState.fontSizePt,
                editable = editable,
                customFontFamilies = customFontFamilies,
                onExecuteUno = onExecuteUno,
            )

            ToolbarSectionDivider()

            FormattingToggleButton(
                checked = formattingState.isBold,
                enabled = editable,
                icon = Icons.Outlined.FormatBold,
                contentDescription = stringResource(R.string.suite_fmt_bold),
                onToggle = { onExecuteUno(UnoCommand.BOLD, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.isItalic,
                enabled = editable,
                icon = Icons.Outlined.FormatItalic,
                contentDescription = stringResource(R.string.suite_fmt_italic),
                onToggle = { onExecuteUno(UnoCommand.ITALIC, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.isUnderline,
                enabled = editable,
                icon = Icons.Outlined.FormatUnderlined,
                contentDescription = stringResource(R.string.suite_fmt_underline),
                onToggle = { onExecuteUno(UnoCommand.UNDERLINE, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.isStrikeout,
                enabled = editable,
                icon = Icons.Outlined.FormatStrikethrough,
                contentDescription = stringResource(R.string.suite_fmt_strikeout),
                onToggle = { onExecuteUno(UnoCommand.STRIKEOUT, emptyMap()) },
            )

            ToolbarSectionDivider()

            FormattingToggleButton(
                checked = formattingState.alignment == TextAlignment.LEFT,
                enabled = editable,
                icon = Icons.AutoMirrored.Outlined.FormatAlignLeft,
                contentDescription = stringResource(R.string.suite_fmt_align_left),
                onToggle = { onExecuteUno(UnoCommand.LEFT_PARA, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.alignment == TextAlignment.CENTER,
                enabled = editable,
                icon = Icons.Outlined.FormatAlignCenter,
                contentDescription = stringResource(R.string.suite_fmt_align_center),
                onToggle = { onExecuteUno(UnoCommand.CENTER_PARA, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.alignment == TextAlignment.RIGHT,
                enabled = editable,
                icon = Icons.AutoMirrored.Outlined.FormatAlignRight,
                contentDescription = stringResource(R.string.suite_fmt_align_right),
                onToggle = { onExecuteUno(UnoCommand.RIGHT_PARA, emptyMap()) },
            )

            ToolbarSectionDivider()

            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_CURRENCY, emptyMap()) },
                enabled = editable,
                label = { Text("₩") },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_PERCENT, emptyMap()) },
                enabled = editable,
                label = { Text("%") },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_DATE, emptyMap()) },
                enabled = editable,
                label = { Text(stringResource(R.string.suite_calc_num_date_short)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_INC_DECIMALS, emptyMap()) },
                enabled = editable,
                label = { Text(".0+") },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.CALC_NUMBER_FORMAT_DEC_DECIMALS, emptyMap()) },
                enabled = editable,
                label = { Text(".0-") },
            )

            IconButton(
                onClick = { onExecuteUno(UnoCommand.CALC_WRAP_TEXT, emptyMap()) },
                enabled = editable,
            ) {
                Icon(Icons.AutoMirrored.Outlined.WrapText, contentDescription = stringResource(R.string.suite_calc_wrap_text))
            }
            IconButton(
                onClick = { onExecuteUno(UnoCommand.CALC_TOGGLE_MERGE_CELLS, emptyMap()) },
                enabled = editable,
            ) {
                Icon(Icons.Outlined.GridOn, contentDescription = stringResource(R.string.suite_calc_merge_cells))
            }

            Box {
                AssistChip(
                    onClick = { rowsColsMenuOpen = true },
                    enabled = editable,
                    leadingIcon = { Icon(Icons.Outlined.TableRows, contentDescription = null) },
                    label = { Text(stringResource(R.string.suite_calc_rows_cols_btn)) },
                )
                DropdownMenu(
                    expanded = rowsColsMenuOpen,
                    onDismissRequest = { rowsColsMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_insert_row)) },
                        onClick = {
                            rowsColsMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_INSERT_ROWS_BEFORE, emptyMap())
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_delete_row)) },
                        onClick = {
                            rowsColsMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_DELETE_ROWS, emptyMap())
                        },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_insert_col)) },
                        onClick = {
                            rowsColsMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_INSERT_COLUMNS_BEFORE, emptyMap())
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_calc_delete_col)) },
                        onClick = {
                            rowsColsMenuOpen = false
                            onExecuteUno(UnoCommand.CALC_DELETE_COLUMNS, emptyMap())
                        },
                    )
                }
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
