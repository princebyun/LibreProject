package com.libreproject.feature.suite.writer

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
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.R

@Composable
internal fun CommentsDeck(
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
                    ) {
                        Text(stringResource(R.string.suite_comments_add_button))
                    }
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = comment.author.ifBlank { "Author" },
                                style = MaterialTheme.typography.titleSmall,
                            )
                            if (comment.resolved) {
                                Text(
                                    text = stringResource(R.string.suite_comments_resolved_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        if (comment.dateTime.isNotBlank()) {
                            Text(
                                text = comment.dateTime,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = comment.text,
                            style = MaterialTheme.typography.bodyMedium,
                        )

                        replies.forEach { reply ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = LibreSpacing.sm),
                            ) {
                                Column(modifier = Modifier.padding(LibreSpacing.xs)) {
                                    Text(
                                        text = reply.author,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(text = reply.text, style = MaterialTheme.typography.bodySmall)
                                }
                            }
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
                                ) {
                                    Text(stringResource(R.string.suite_comments_reply_send))
                                }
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
internal fun TrackChangesDeck(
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
                Text(
                    text = stringResource(R.string.suite_track_record),
                    style = MaterialTheme.typography.bodyMedium,
                )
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
                Text(
                    text = stringResource(R.string.suite_track_show),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(
                    checked = state.isShowingChanges,
                    onCheckedChange = { onExecuteUno(UnoCommand.SHOW_TRACKED_CHANGES, emptyMap()) },
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }

        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.PREVIOUS_TRACKED_CHANGE, emptyMap()) },
                ) { Text(stringResource(R.string.suite_track_prev)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.NEXT_TRACKED_CHANGE, emptyMap()) },
                ) { Text(stringResource(R.string.suite_track_next)) }
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.ACCEPT_TRACKED_CHANGE, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_track_accept)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.REJECT_TRACKED_CHANGE, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_track_reject)) }
                Button(
                    onClick = { onExecuteUno(UnoCommand.ACCEPT_ALL_TRACKED_CHANGES, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_track_accept_all)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.REJECT_ALL_TRACKED_CHANGES, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_track_reject_all)) }
            }
        }

        item {
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(LibreSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    Text(
                        text = stringResource(R.string.suite_compare_section_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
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
                            imageVector = Icons.Outlined.CompareArrows,
                            contentDescription = null,
                            modifier = Modifier.padding(end = LibreSpacing.xs),
                        )
                        Text(stringResource(R.string.suite_compare_pick_button))
                    }
                }
            }
        }
    }
}
