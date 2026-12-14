package com.libreproject.feature.suite.draw

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.R
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImpressDrawPropertiesDeck(
    family: DocumentFamily,
    isReadOnly: Boolean,
    state: ImpressDrawState,
    activeSidebarJsDialog: JsDialogPayload?,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onApplyTransition: (String, Float) -> Unit,
    onJsDialogAction: (String, String, String, String?) -> Unit,
) {
    val transitions = listOf(
        "none" to R.string.suite_impress_transition_none,
        "fade" to R.string.suite_impress_transition_fade,
        "wipe" to R.string.suite_impress_transition_wipe,
        "push" to R.string.suite_impress_transition_push,
        "cube" to R.string.suite_impress_transition_cube,
    )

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
                var sliderDurationDraft by remember(state.transitionDurationSec) {
                    mutableFloatStateOf(snapTransitionDurationSec(state.transitionDurationSec))
                }
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.suite_impress_section_transition),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                ) {
                    transitions.forEach { (id, labelRes) ->
                        FilterChip(
                            selected = state.activeTransitionId == id,
                            onClick = { onApplyTransition(id, snapTransitionDurationSec(sliderDurationDraft)) },
                            enabled = !isReadOnly,
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.suite_impress_transition_duration, sliderDurationDraft),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                )
                Slider(
                    value = sliderDurationDraft,
                    onValueChange = { sliderDurationDraft = snapTransitionDurationSec(it) },
                    onValueChangeFinished = {
                        val snapped = snapTransitionDurationSec(sliderDurationDraft)
                        sliderDurationDraft = snapped
                        if (shouldCommitTransitionDuration(state.transitionDurationSec, snapped)) {
                            onApplyTransition(state.activeTransitionId, snapped)
                        }
                    },
                    valueRange = TRANSITION_DURATION_MIN_SEC..TRANSITION_DURATION_MAX_SEC,
                    enabled = !isReadOnly,
                )
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.IMPRESS_SLIDE_TRANSITION, emptyMap()) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.suite_impress_open_transition_panel)) }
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

internal const val TRANSITION_DURATION_MIN_SEC = 0.2f
internal const val TRANSITION_DURATION_MAX_SEC = 3.0f

/** Clamps and snaps transition duration slider values to 0.1s increments. */
internal fun snapTransitionDurationSec(rawSec: Float): Float {
    val clamped = rawSec.coerceIn(TRANSITION_DURATION_MIN_SEC, TRANSITION_DURATION_MAX_SEC)
    return ((clamped * 10f).roundToInt() / 10f).coerceIn(TRANSITION_DURATION_MIN_SEC, TRANSITION_DURATION_MAX_SEC)
}

/** Avoids redundant UNO dispatches and dirty flags when slider release lands on the already committed duration. */
internal fun shouldCommitTransitionDuration(committedSec: Float, candidateSec: Float): Boolean =
    abs(snapTransitionDurationSec(committedSec) - snapTransitionDurationSec(candidateSec)) >= 0.05f
