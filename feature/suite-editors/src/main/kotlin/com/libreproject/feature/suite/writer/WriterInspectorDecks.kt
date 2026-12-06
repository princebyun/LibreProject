package com.libreproject.feature.suite.writer

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import com.libreproject.feature.suite.R

/**
 * Multi-deck Writer Inspector Suite hosted inside the tablet docked side panel (Expanded)
 * or mobile ModalBottomSheet (Compact/Medium).
 * Covers Navigator, Properties (with live JSDialog sidebar), Styles, threaded Comments,
 * Track Changes, and Compare Documents.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WriterInspectorDecks(
    activeDeck: InspectorDeckType,
    session: DocumentSession,
    zoomPercent: Int,
    showZoomControls: Boolean,
    activeSidebarJsDialog: JsDialogPayload?,
    comments: List<DocumentComment>,
    selectedCommentId: String?,
    trackChangesState: TrackChangesState,
    onSelectDeck: (InspectorDeckType) -> Unit,
    onZoomStep: (Int) -> Unit,
    onSelectPart: (Int) -> Unit,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onJsDialogAction: (dialogId: String, widgetId: String, action: String, data: String?) -> Unit,
    onAddComment: (String) -> Unit,
    onReplyComment: (parentId: String, text: String) -> Unit,
    onResolveComment: (String) -> Unit,
    onDeleteComment: (String) -> Unit,
    onRequestCompareDocument: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val decks = InspectorDeckType.entries
    val selectedIdx = decks.indexOf(activeDeck).coerceAtLeast(0)

    Surface(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth()) {
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedIdx,
                edgePadding = LibreSpacing.xs,
                modifier = Modifier.fillMaxWidth(),
            ) {
                decks.forEach { deck ->
                    Tab(
                        selected = deck == activeDeck,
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

            when (activeDeck) {
                InspectorDeckType.NAVIGATOR -> NavigatorDeck(
                    session = session,
                    zoomPercent = zoomPercent,
                    showZoomControls = showZoomControls,
                    onZoomStep = onZoomStep,
                    onSelectPart = onSelectPart,
                    onExecuteUno = onExecuteUno,
                )
                InspectorDeckType.PROPERTIES -> PropertiesDeck(
                    isReadOnly = session.isReadOnly,
                    activeSidebarJsDialog = activeSidebarJsDialog,
                    onExecuteUno = onExecuteUno,
                    onJsDialogAction = onJsDialogAction,
                )
                InspectorDeckType.STYLES -> StylesDeck(
                    isReadOnly = session.isReadOnly,
                    activeSidebarJsDialog = activeSidebarJsDialog,
                    onExecuteUno = onExecuteUno,
                    onJsDialogAction = onJsDialogAction,
                )
                InspectorDeckType.COMMENTS -> CommentsDeck(
                    isReadOnly = session.isReadOnly,
                    comments = comments,
                    selectedCommentId = selectedCommentId,
                    onAddComment = onAddComment,
                    onReplyComment = onReplyComment,
                    onResolveComment = onResolveComment,
                    onDeleteComment = onDeleteComment,
                )
                InspectorDeckType.TRACK_CHANGES -> TrackChangesDeck(
                    isReadOnly = session.isReadOnly,
                    state = trackChangesState,
                    onExecuteUno = onExecuteUno,
                    onRequestCompareDocument = onRequestCompareDocument,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NavigatorDeck(
    session: DocumentSession,
    zoomPercent: Int,
    showZoomControls: Boolean,
    onZoomStep: (Int) -> Unit,
    onSelectPart: (Int) -> Unit,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
    ) {
        if (showZoomControls) {
            item {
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

        item {
            val engineLabel = when (session.runtimeMode) {
                EngineRuntimeMode.FULL_LIBREOFFICE_KIT -> stringResource(R.string.suite_engine_full)
                EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE -> stringResource(R.string.suite_engine_embedded)
            }
            Text(
                text = engineLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }

        item {
            Text(
                text = stringResource(R.string.suite_writer_tools_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.INSERT_MULTI_INDEX, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_writer_tool_toc)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.INSERT_FOOTNOTE, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_writer_tool_footnote)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.INSERT_ENDNOTE, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_writer_tool_endnote)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.WORD_COUNT_DIALOG, emptyMap()) },
                    label = { Text(stringResource(R.string.suite_writer_tool_word_count)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.MAIL_MERGE_WIZARD, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_writer_tool_mail_merge)) },
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }

        item {
            Text(
                text = stringResource(R.string.suite_parts_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        items(session.parts, key = { it.index }) { part ->
            ListItem(
                headlineContent = { Text(text = part.name) },
                supportingContent = { Text(text = "#${part.index + 1}") },
                modifier = Modifier.clickable { onSelectPart(part.index) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PropertiesDeck(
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
            Text(
                text = stringResource(R.string.suite_writer_tools_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.PARAGRAPH_DIALOG, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_writer_tool_paragraph)) }
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.PAGE_DIALOG, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_writer_tool_page)) }
                FilledTonalButton(
                    onClick = { onExecuteUno(UnoCommand.INSERT_TABLE, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_writer_tool_insert_table)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.TABLE_DIALOG, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_writer_tool_table_props)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.MERGE_CELLS, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_writer_tool_merge_cells)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.SPLIT_CELL, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_writer_tool_split_cell)) }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StylesDeck(
    isReadOnly: Boolean,
    activeSidebarJsDialog: JsDialogPayload?,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onJsDialogAction: (String, String, String, String?) -> Unit,
) {
    val quickStyles = listOf(
        R.string.suite_style_body to "Text body",
        R.string.suite_style_heading_1 to "Heading 1",
        R.string.suite_style_heading_2 to "Heading 2",
        R.string.suite_style_heading_3 to "Heading 3",
        R.string.suite_style_quote to "Quotations",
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
                text = stringResource(R.string.suite_writer_quick_styles_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                quickStyles.forEach { (labelRes, styleName) ->
                    AssistChip(
                        onClick = {
                            onExecuteUno(
                                UnoCommand.STYLE_APPLY,
                                mapOf(
                                    "Style" to UnoArgValue.Str(styleName),
                                    "FamilyName" to UnoArgValue.Str("ParagraphStyles"),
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

private fun InspectorDeckType.titleResId(): Int = when (this) {
    InspectorDeckType.NAVIGATOR -> R.string.suite_deck_navigator
    InspectorDeckType.PROPERTIES -> R.string.suite_deck_properties
    InspectorDeckType.STYLES -> R.string.suite_deck_styles
    InspectorDeckType.COMMENTS -> R.string.suite_deck_comments
    InspectorDeckType.TRACK_CHANGES -> R.string.suite_deck_track_changes
}

@Preview(showBackground = true, widthDp = 340, heightDp = 520)
@Composable
private fun WriterInspectorDecksPreview() {
    val sampleSession = DocumentSession(
        sessionId = SessionId("preview"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///spec.odt"),
        workingFilePath = "/tmp/spec.odt",
        displayName = "Spec.odt",
        mimeType = "application/vnd.oasis.opendocument.text",
        family = DocumentFamily.WRITER,
        pageOrPartCount = 2,
        currentPartIndex = 0,
        parts = listOf(DocumentPart(0, "Page 1", "h0"), DocumentPart(1, "Page 2", "h1")),
        documentSizeTwips = TwipRect.A4_PAGE,
        isReadOnly = false,
        isModified = false,
        signatureState = SignatureState.NONE,
    )
    LibreTheme {
        WriterInspectorDecks(
            activeDeck = InspectorDeckType.TRACK_CHANGES,
            session = sampleSession,
            zoomPercent = 100,
            showZoomControls = false,
            activeSidebarJsDialog = null,
            comments = listOf(
                DocumentComment("c1", "Kim", "2026-12-03", "Review section 2"),
            ),
            selectedCommentId = null,
            trackChangesState = TrackChangesState(isRecording = true, isShowingChanges = true),
            onSelectDeck = {},
            onZoomStep = {},
            onSelectPart = {},
            onExecuteUno = { _, _ -> },
            onJsDialogAction = { _, _, _, _ -> },
            onAddComment = {},
            onReplyComment = { _, _ -> },
            onResolveComment = {},
            onDeleteComment = {},
            onRequestCompareDocument = {},
        )
    }
}
