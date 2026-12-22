package com.libreproject.feature.suite

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.CommentCommandSet
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.StyleFamily
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.TrackedChange
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand

@Immutable
internal data class QuickStylePreset(
    @StringRes val labelRes: Int,
    val styleName: String,
)

/** The inspector tabs a [family] document offers: only those with something in them. */
internal fun inspectorDecksFor(family: DocumentFamily): List<InspectorDeckType> =
    InspectorDeckType.entries.filter { deck ->
        when (deck) {
            InspectorDeckType.TRACK_CHANGES -> family.supportsTrackedChanges
            InspectorDeckType.STYLES -> family.hasStylesPanel
            else -> true
        }
    }

@StringRes
internal fun InspectorDeckType.titleResId(): Int = when (this) {
    InspectorDeckType.NAVIGATOR -> R.string.suite_deck_navigator
    InspectorDeckType.PROPERTIES -> R.string.suite_deck_properties
    InspectorDeckType.STYLES -> R.string.suite_deck_styles
    InspectorDeckType.COMMENTS -> R.string.suite_deck_comments
    InspectorDeckType.TRACK_CHANGES -> R.string.suite_deck_track_changes
}

/**
 * Shared inspector tab shell used across Writer, Calc, Impress, and Draw.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SuiteInspectorScaffold(
    activeDeck: InspectorDeckType,
    onSelectDeck: (InspectorDeckType) -> Unit,
    modifier: Modifier = Modifier,
    availableDecks: List<InspectorDeckType>,
    content: @Composable (InspectorDeckType) -> Unit,
) {
    val effectiveDeck = if (activeDeck in availableDecks) activeDeck else availableDecks.first()
    val selectedIdx = availableDecks.indexOf(effectiveDeck).coerceAtLeast(0)

    Surface(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth()) {
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedIdx,
                edgePadding = LibreSpacing.xs,
                modifier = Modifier.fillMaxWidth(),
            ) {
                availableDecks.forEach { deck ->
                    Tab(
                        selected = deck == effectiveDeck,
                        onClick = { onSelectDeck(deck) },
                        text = {
                            Text(
                                text = stringResource(deck.titleResId()),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
            content(effectiveDeck)
        }
    }
}

/** Shared zoom `-` / `%` / `+` header section for Navigator decks in compact sheets. */
internal fun LazyListScope.inspectorZoomSection(
    showZoomControls: Boolean,
    zoomPercent: Int,
    onZoomStep: (Int) -> Unit,
) {
    if (!showZoomControls) return
    item(key = "inspector_zoom_controls") {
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

/** Shared engine runtime mode banner item for Navigator decks. */
internal fun LazyListScope.inspectorEngineModeItem(
    runtimeMode: EngineRuntimeMode,
    showDividerAfter: Boolean = false,
) {
    item(key = "inspector_engine_mode") {
        val engineLabel = when (runtimeMode) {
            EngineRuntimeMode.FULL_LIBREOFFICE_KIT -> stringResource(R.string.suite_engine_full)
            EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE -> stringResource(R.string.suite_engine_embedded)
        }
        Text(
            text = engineLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showDividerAfter) {
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }
    }
}

/** Shared document parts (pages / sheets / slides) section for Navigator decks. */
internal fun LazyListScope.inspectorPartsSection(
    parts: List<DocumentPart>,
    onSelectPart: (Int) -> Unit,
) {
    item(key = "inspector_parts_header") {
        Text(
            text = stringResource(R.string.suite_parts_header),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = LibreSpacing.xs),
        )
    }
    items(parts, key = { "${it.index}_${it.hash}" }) { part ->
        ListItem(
            headlineContent = { Text(text = part.name) },
            supportingContent = { Text(text = "#${part.index + 1}") },
            modifier = Modifier.clickable { onSelectPart(part.index) },
        )
    }
}

/** Shared Styles deck hosting the native Designer dialog, optional quick-style presets, and sidebar JSDialog. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SharedStylesDeck(
    isReadOnly: Boolean,
    activeSidebarJsDialog: JsDialogPayload?,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onJsDialogAction: (String, String, String, String, String?) -> Unit,
    quickStyles: List<QuickStylePreset> = emptyList(),
    @StringRes quickStylesHeaderRes: Int? = null,
    quickStyleFamily: StyleFamily = StyleFamily.PARAGRAPH,
    styleNames: Map<StyleFamily, List<String>> = emptyMap(),
) {
    var pickedFamily by rememberSaveable { mutableStateOf(quickStyleFamily) }
    var filter by rememberSaveable { mutableStateOf("") }
    val family = pickedFamily.takeIf { it in styleNames } ?: styleNames.keys.firstOrNull()
    val shownStyles = remember(styleNames, family, filter) {
        styleNames[family].orEmpty().filter { it.contains(filter.trim(), ignoreCase = true) }
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        if (quickStyles.isNotEmpty() && quickStylesHeaderRes != null) {
            item {
                Text(
                    text = stringResource(quickStylesHeaderRes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                    modifier = Modifier.padding(top = LibreSpacing.xs),
                ) {
                    quickStyles.forEach { preset ->
                        AssistChip(
                            onClick = {
                                onExecuteUno(UnoCommand.STYLE_APPLY, quickStyleFamily.applyArgs(preset.styleName))
                            },
                            enabled = !isReadOnly,
                            label = { Text(stringResource(preset.labelRes)) },
                        )
                    }
                }
            }
        }
        if (family != null) {
            item {
                Text(
                    text = stringResource(R.string.suite_styles_all_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (styleNames.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                        styleNames.keys.forEach { option ->
                            FilterChip(
                                selected = option == family,
                                onClick = { pickedFamily = option },
                                label = { Text(stringResource(option.labelRes)) },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    label = { Text(stringResource(R.string.suite_styles_filter)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            items(shownStyles, key = { "${family.name}:$it" }) { name ->
                TextButton(
                    onClick = { onExecuteUno(UnoCommand.STYLE_APPLY, family.applyArgs(name)) },
                    enabled = !isReadOnly,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(text = name, modifier = Modifier.fillMaxWidth()) }
            }
            if (shownStyles.isEmpty()) {
                item { Text(stringResource(R.string.suite_styles_none_found), style = MaterialTheme.typography.bodyMedium) }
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

private val StyleFamily.labelRes: Int
    get() = when (this) {
        StyleFamily.PARAGRAPH -> R.string.suite_styles_family_paragraph
        StyleFamily.CHARACTER -> R.string.suite_styles_family_character
        StyleFamily.LIST -> R.string.suite_styles_family_list
        StyleFamily.CELL -> R.string.suite_styles_family_cell
    }

/** Shared threaded Comments deck used across Writer, Calc, Impress, and Draw. */
@Composable
internal fun SharedCommentsDeck(
    isReadOnly: Boolean,
    /** What this application can do with a comment; actions it lacks get no button. */
    commands: CommentCommandSet,
    comments: List<DocumentComment>,
    selectedCommentId: String?,
    onAddComment: (String) -> Unit,
    onReplyComment: (String, String) -> Unit,
    onResolveComment: (String) -> Unit,
    onDeleteComment: (String) -> Unit,
) {
    var draftComment by remember { mutableStateOf("") }
    val rootComments = remember(comments) { comments.filter { it.parentId == null } }
    val repliesByParent = remember(comments) {
        comments.filter { it.parentId != null }.groupBy { it.parentId }
    }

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
                                text = comment.author.ifBlank { stringResource(R.string.suite_comments_unknown_author) },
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

                        if (!isReadOnly && commands.reply != null) {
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
                        }
                        if (!isReadOnly && (commands.resolve != null || commands.delete != null)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                if (commands.resolve != null && !comment.resolved) {
                                    TextButton(onClick = { onResolveComment(comment.id) }) {
                                        Text(stringResource(R.string.suite_comments_resolve))
                                    }
                                }
                                if (commands.delete != null) {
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
}

/** Writer Track Changes & Compare Documents deck. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SharedTrackChangesDeck(
    isReadOnly: Boolean,
    state: TrackChangesState,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onSettleChange: (id: Long, accept: Boolean) -> Unit,
    onGoToChange: (id: Long) -> Unit,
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

        state.changes?.let { changes ->
            item {
                Text(
                    text = if (changes.isEmpty()) {
                        stringResource(R.string.suite_track_list_empty)
                    } else {
                        stringResource(R.string.suite_track_list_header, changes.size)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(changes, key = { it.id }) { change ->
                TrackedChangeCard(change, isReadOnly, onSettleChange, onGoToChange)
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
                            imageVector = Icons.AutoMirrored.Outlined.CompareArrows,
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

@Composable
private fun TrackedChangeCard(
    change: TrackedChange,
    isReadOnly: Boolean,
    onSettle: (id: Long, accept: Boolean) -> Unit,
    onGoTo: (id: Long) -> Unit,
) {
    OutlinedCard(onClick = { onGoTo(change.id) }, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(LibreSpacing.sm)) {
            Text(text = stringResource(change.kind.labelRes), style = MaterialTheme.typography.titleSmall)
            if (change.excerpt.isNotEmpty()) {
                Text(text = change.excerpt, style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                text = listOf(change.author, change.dateTime).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!isReadOnly) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onSettle(change.id, false) }) { Text(stringResource(R.string.suite_track_reject)) }
                    TextButton(onClick = { onSettle(change.id, true) }) { Text(stringResource(R.string.suite_track_accept)) }
                }
            }
        }
    }
}

private val TrackedChange.Kind.labelRes: Int
    get() = when (this) {
        TrackedChange.Kind.INSERTED -> R.string.suite_track_kind_inserted
        TrackedChange.Kind.DELETED -> R.string.suite_track_kind_deleted
        TrackedChange.Kind.FORMATTED -> R.string.suite_track_kind_formatted
        TrackedChange.Kind.PARAGRAPH -> R.string.suite_track_kind_paragraph
        TrackedChange.Kind.TABLE -> R.string.suite_track_kind_table
        TrackedChange.Kind.OTHER -> R.string.suite_track_kind_other
    }
