package com.libreproject.feature.suite.calc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalcDataToolsDeck(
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
internal fun CalcStylesDeck(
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
