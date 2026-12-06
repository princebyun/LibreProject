package com.libreproject.feature.suite.draw

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.R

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
                            onClick = { onApplyTransition(id, state.transitionDurationSec) },
                            enabled = !isReadOnly,
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.suite_impress_transition_duration, state.transitionDurationSec),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                )
                Slider(
                    value = state.transitionDurationSec,
                    onValueChange = { onApplyTransition(state.activeTransitionId, it) },
                    valueRange = 0.2f..3.0f,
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

@Composable
internal fun ImpressDrawStylesDeck(
    isReadOnly: Boolean,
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
            Button(
                onClick = { onExecuteUno(UnoCommand.DESIGNER_DIALOG, emptyMap()) },
                enabled = !isReadOnly,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.suite_writer_tool_styles_manager)) }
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
internal fun ImpressDrawCommentsDeck(
    isReadOnly: Boolean,
    comments: List<DocumentComment>,
    selectedCommentId: String?,
    onAddComment: (String) -> Unit,
    onReplyComment: (String, String) -> Unit,
    onResolveComment: (String) -> Unit,
    onDeleteComment: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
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
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text(stringResource(R.string.suite_comments_add_hint)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            val clean = draft.trim()
                            if (clean.isNotEmpty()) {
                                onAddComment(clean)
                                draft = ""
                            }
                        },
                        enabled = draft.isNotBlank(),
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
                val replies = repliesByParent[comment.id].orEmpty()
                var replyText by remember(comment.id) { mutableStateOf("") }
                OutlinedCard(
                    border = BorderStroke(
                        width = if (comment.id == selectedCommentId) 2.dp else 1.dp,
                        color = if (comment.id == selectedCommentId) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(LibreSpacing.sm),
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
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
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

@Composable
internal fun ImpressDrawCompareDeck(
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
            state.lastComparedDocumentName?.let { name ->
                Text(
                    text = stringResource(R.string.suite_compare_active_label, name),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
            OutlinedButton(
                onClick = { onExecuteUno(UnoCommand.TRACK_CHANGES, emptyMap()) },
                enabled = !isReadOnly,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = LibreSpacing.xs),
            ) { Text(stringResource(R.string.suite_track_record)) }
        }
    }
}
