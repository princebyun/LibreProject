package com.libreproject.feature.suite.calc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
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
    onJsDialogAction: (String, String, String, String, String?) -> Unit,
) {
    var showSortDialog by remember { mutableStateOf(false) }
    if (showSortDialog && !isReadOnly) {
        CalcSortDialog(calcState.activeAddressLabel, onExecuteUno, onDismiss = { showSortDialog = false })
    }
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
                OutlinedButton(
                    onClick = { showSortDialog = true },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_calc_sort_custom)) }
                FilterChip(
                    selected = calcState.isAutoFilterActive,
                    onClick = { onExecuteUno(UnoCommand.CALC_AUTO_FILTER, emptyMap()) },
                    enabled = !isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_autofilter_toggle)) },
                )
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
