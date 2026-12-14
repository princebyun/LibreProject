package com.libreproject.feature.suite

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.StarMathState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.math.StarMathEditorPanel

/**
 * Unified in-place compound OLE contextual toolset rendered inside Writer, Calc, Impress,
 * or Draw whenever double-clicking an embedded Math formula, Chart2 diagram, or Table switches
 * [EditingContext] — letting users edit compound objects without leaving the parent document.
 */
@Composable
fun InPlaceOleContextualBar(
    editingContext: EditingContext,
    starMathState: StarMathState,
    isReadOnly: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onMathMarkupChange: (String) -> Unit,
    onInsertMathSymbol: (String) -> Unit,
    onApplyMathMarkup: (String) -> Unit,
    onExitOleEditing: () -> Unit,
    onMathCursorChange: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    when (editingContext) {
        EditingContext.EMBEDDED_MATH -> {
            StarMathEditorPanel(
                state = starMathState,
                isReadOnly = isReadOnly,
                compactInline = true,
                onMarkupChange = onMathMarkupChange,
                onInsertSymbol = onInsertMathSymbol,
                onApplyMarkup = onApplyMathMarkup,
                onExecuteUno = onExecuteUno,
                onExitInlineOle = onExitOleEditing,
                onCursorChange = onMathCursorChange,
                modifier = modifier,
            )
        }
        EditingContext.EMBEDDED_CHART -> {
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
                    TextButton(onClick = onExitOleEditing) {
                        Text(stringResource(R.string.suite_ole_exit_edit))
                    }
                }
            }
        }
        EditingContext.WRITER_TABLE -> {
            Surface(
                modifier = modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.secondaryContainer,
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
                        imageVector = Icons.Outlined.TableChart,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = stringResource(R.string.suite_ole_table_badge),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    FilledTonalButton(
                        onClick = { onExecuteUno(UnoCommand.WRITER_INSERT_ROWS_AFTER, emptyMap()) },
                        enabled = !isReadOnly,
                    ) { Text(stringResource(R.string.suite_ole_table_add_row)) }
                    FilledTonalButton(
                        onClick = { onExecuteUno(UnoCommand.WRITER_INSERT_COLUMNS_AFTER, emptyMap()) },
                        enabled = !isReadOnly,
                    ) { Text(stringResource(R.string.suite_ole_table_add_col)) }
                    OutlinedButton(
                        onClick = { onExecuteUno(UnoCommand.MERGE_CELLS, emptyMap()) },
                        enabled = !isReadOnly,
                    ) { Text(stringResource(R.string.suite_writer_tool_merge_cells)) }
                    OutlinedButton(
                        onClick = { onExecuteUno(UnoCommand.SPLIT_CELL, emptyMap()) },
                        enabled = !isReadOnly,
                    ) { Text(stringResource(R.string.suite_writer_tool_split_cell)) }
                    OutlinedButton(
                        onClick = { onExecuteUno(UnoCommand.TABLE_DIALOG, emptyMap()) },
                        enabled = !isReadOnly,
                    ) { Text(stringResource(R.string.suite_writer_tool_table_props)) }
                    TextButton(
                        onClick = { onExecuteUno(UnoCommand.WRITER_DELETE_TABLE, emptyMap()) },
                        enabled = !isReadOnly,
                    ) { Text(stringResource(R.string.suite_ole_table_delete)) }
                }
            }
        }
        else -> Unit
    }
}

@Preview(showBackground = true, widthDp = 640)
@Composable
private fun InPlaceOleTablePreview() {
    LibreTheme {
        InPlaceOleContextualBar(
            editingContext = EditingContext.WRITER_TABLE,
            starMathState = StarMathState(),
            isReadOnly = false,
            onExecuteUno = { _, _ -> },
            onMathMarkupChange = {},
            onInsertMathSymbol = {},
            onApplyMathMarkup = {},
            onExitOleEditing = {},
        )
    }
}
