package com.libreproject.feature.suite.draw

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImpressDrawPropertiesDeck(
    family: DocumentFamily,
    isReadOnly: Boolean,
    activeSidebarJsDialog: JsDialogPayload?,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onJsDialogAction: (String, String, String, String, String?) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        item {
            FilledTonalButton(
                onClick = { onExecuteUno(UnoCommand.DRAW_TRANSFORM_DIALOG, emptyMap()) },
                enabled = !isReadOnly,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.suite_draw_transform)) }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                OutlinedButton(onClick = { onExecuteUno(UnoCommand.DRAW_GROUP, emptyMap()) }, enabled = !isReadOnly) {
                    Text(stringResource(R.string.suite_draw_group))
                }
                OutlinedButton(onClick = { onExecuteUno(UnoCommand.DRAW_UNGROUP, emptyMap()) }, enabled = !isReadOnly) {
                    Text(stringResource(R.string.suite_draw_ungroup))
                }
                OutlinedButton(onClick = { onExecuteUno(UnoCommand.DRAW_BRING_TO_FRONT, emptyMap()) }, enabled = !isReadOnly) {
                    Text(stringResource(R.string.suite_draw_front))
                }
                OutlinedButton(onClick = { onExecuteUno(UnoCommand.DRAW_SEND_TO_BACK, emptyMap()) }, enabled = !isReadOnly) {
                    Text(stringResource(R.string.suite_draw_back))
                }
                OutlinedButton(onClick = { onExecuteUno(UnoCommand.DRAW_DISTRIBUTE, emptyMap()) }, enabled = !isReadOnly) {
                    Text(stringResource(R.string.suite_draw_distribute))
                }
            }
        }

        if (family == DocumentFamily.IMPRESS) {
            item {
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.suite_impress_section_transition),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                )
                Text(
                    text = stringResource(R.string.suite_impress_transition_panel_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = LibreSpacing.xxs),
                )
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.IMPRESS_SLIDE_TRANSITION, emptyMap()) },
                    enabled = !isReadOnly,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = LibreSpacing.xs),
                ) {
                    Icon(Icons.Outlined.Slideshow, contentDescription = null, modifier = Modifier.padding(end = LibreSpacing.xs))
                    Text(stringResource(R.string.suite_impress_open_transition_panel))
                }
            }

            item {
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.suite_impress_section_animation),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                )
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.IMPRESS_CUSTOM_ANIMATION, emptyMap()) },
                    enabled = !isReadOnly,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = LibreSpacing.xs),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.padding(end = LibreSpacing.xs))
                    Text(stringResource(R.string.suite_impress_open_animation_panel))
                }
            }
        }

        item {
            HorizontalDivider()
            Text(
                text = stringResource(R.string.suite_ole_section_header),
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
                    onClick = { onExecuteUno(UnoCommand.INSERT_OBJECT_STAR_MATH, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_ole_insert_math)) }
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.INSERT_OBJECT_CHART, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_ole_insert_chart)) }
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
