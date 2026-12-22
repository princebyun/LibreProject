package com.libreproject.feature.suite.calc

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FormatColorFill
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.TableRows
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.ColorPalettes
import com.libreproject.feature.suite.FontFamilyAndSizeSelectors
import com.libreproject.feature.suite.FormattingColorButton
import com.libreproject.feature.suite.R
import com.libreproject.feature.suite.AlignmentToggles
import com.libreproject.feature.suite.CharacterStyleToggles
import com.libreproject.feature.suite.ChartEditingBar
import com.libreproject.feature.suite.CommandChip
import com.libreproject.feature.suite.FontColorButton
import com.libreproject.feature.suite.ToolbarMenu
import com.libreproject.feature.suite.ToolbarRibbon
import com.libreproject.feature.suite.UndoRedoButtons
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
        ChartEditingBar(exitLabelRes = R.string.suite_calc_chart_exit, onExit = onExitChartEditing, modifier = modifier)
        return
    }

    val editable = !isReadOnly
    var showSortDialog by remember { mutableStateOf(false) }
    if (showSortDialog && editable) {
        CalcSortDialog(calcState.activeAddressLabel, onExecuteUno, onDismiss = { showSortDialog = false })
    }

    ToolbarRibbon(modifier = modifier) {
        UndoRedoButtons(formattingState, editable, onExecuteUno)

        ToolbarSectionDivider()

        FontFamilyAndSizeSelectors(
            fontName = formattingState.fontName,
            fontSizePt = formattingState.fontSizePt,
            editable = editable,
            customFontFamilies = customFontFamilies,
            onExecuteUno = onExecuteUno,
        )

        ToolbarSectionDivider()

        CharacterStyleToggles(formattingState, enabled = editable, onExecuteUno = onExecuteUno)
        FontColorButton(formattingState.fontColorRgb, enabled = editable, onExecuteUno = onExecuteUno)
        FormattingColorButton(
            command = UnoCommand.CALC_BACKGROUND_COLOR,
            icon = Icons.Outlined.FormatColorFill,
            contentDescription = stringResource(R.string.suite_calc_cell_background),
            noColorLabel = stringResource(R.string.suite_fmt_color_none),
            swatches = ColorPalettes.BACKGROUND,
            currentRgb = formattingState.cellBackgroundRgb,
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )

        ToolbarSectionDivider()

        AlignmentToggles(formattingState.alignment, enabled = editable, onExecuteUno = onExecuteUno)

        ToolbarSectionDivider()

        CommandChip(
            command = UnoCommand.CALC_NUMBER_FORMAT_CURRENCY,
            label = "₩",
            enabled = editable,
            onExecuteUno = onExecuteUno,
            description = stringResource(R.string.suite_calc_num_currency_desc),
        )
        CommandChip(
            command = UnoCommand.CALC_NUMBER_FORMAT_PERCENT,
            label = "%",
            enabled = editable,
            onExecuteUno = onExecuteUno,
            description = stringResource(R.string.suite_calc_num_percent_desc),
        )
        CommandChip(
            command = UnoCommand.CALC_NUMBER_FORMAT_DATE,
            label = stringResource(R.string.suite_calc_num_date_short),
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )
        CommandChip(
            command = UnoCommand.CALC_NUMBER_FORMAT_INC_DECIMALS,
            label = ".0+",
            enabled = editable,
            onExecuteUno = onExecuteUno,
            description = stringResource(R.string.suite_calc_num_more_decimals_desc),
        )
        CommandChip(
            command = UnoCommand.CALC_NUMBER_FORMAT_DEC_DECIMALS,
            label = ".0-",
            enabled = editable,
            onExecuteUno = onExecuteUno,
            description = stringResource(R.string.suite_calc_num_fewer_decimals_desc),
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

        ToolbarMenu(
            anchor = { open ->
                AssistChip(
                    onClick = open,
                    enabled = editable,
                    leadingIcon = { Icon(Icons.Outlined.TableRows, contentDescription = null) },
                    label = { Text(stringResource(R.string.suite_calc_rows_cols_btn)) },
                )
            },
            items = {
                Item(R.string.suite_calc_insert_row) { onExecuteUno(UnoCommand.CALC_INSERT_ROWS_BEFORE, emptyMap()) }
                Item(R.string.suite_calc_delete_row) { onExecuteUno(UnoCommand.CALC_DELETE_ROWS, emptyMap()) }
                HorizontalDivider()
                Item(R.string.suite_calc_insert_col) { onExecuteUno(UnoCommand.CALC_INSERT_COLUMNS_BEFORE, emptyMap()) }
                Item(R.string.suite_calc_delete_col) { onExecuteUno(UnoCommand.CALC_DELETE_COLUMNS, emptyMap()) }
            },
        )
        ToolbarMenu(
            anchor = { open ->
                FilterChip(
                    selected = calcState.isAutoFilterActive,
                    onClick = open,
                    enabled = editable,
                    leadingIcon = { Icon(Icons.Outlined.FilterList, contentDescription = null) },
                    label = { Text(stringResource(R.string.suite_calc_sort_filter_btn)) },
                )
            },
            items = {
                Item(R.string.suite_calc_sort_asc) { onExecuteUno(UnoCommand.CALC_SORT_ASCENDING, emptyMap()) }
                Item(R.string.suite_calc_sort_desc) { onExecuteUno(UnoCommand.CALC_SORT_DESCENDING, emptyMap()) }
                Item(R.string.suite_calc_sort_custom) { showSortDialog = true }
                HorizontalDivider()
                Item(R.string.suite_calc_autofilter_toggle) { onExecuteUno(UnoCommand.CALC_AUTO_FILTER, emptyMap()) }
            },
        )
        ToolbarMenu(
            anchor = { open ->
                FilterChip(
                    selected = calcState.isFrozenPanes,
                    onClick = open,
                    leadingIcon = { Icon(Icons.Outlined.ViewColumn, contentDescription = null) },
                    label = { Text(stringResource(R.string.suite_calc_freeze_btn)) },
                )
            },
            items = {
                Item(R.string.suite_calc_freeze_cursor) { onSelectFreezeMode(CalcFreezeMode.AT_CURSOR) }
                Item(R.string.suite_calc_freeze_first_row) { onSelectFreezeMode(CalcFreezeMode.FIRST_ROW) }
                Item(R.string.suite_calc_freeze_first_col) { onSelectFreezeMode(CalcFreezeMode.FIRST_COLUMN) }
                HorizontalDivider()
                Item(R.string.suite_calc_freeze_clear, enabled = calcState.isFrozenPanes) { onSelectFreezeMode(CalcFreezeMode.UNFREEZE) }
            },
        )

        CommandChip(
            command = UnoCommand.INSERT_OBJECT_CHART,
            label = stringResource(R.string.suite_calc_chart_insert),
            enabled = editable,
            onExecuteUno = onExecuteUno,
            leadingIcon = { Icon(Icons.Outlined.BarChart, contentDescription = null) },
        )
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
