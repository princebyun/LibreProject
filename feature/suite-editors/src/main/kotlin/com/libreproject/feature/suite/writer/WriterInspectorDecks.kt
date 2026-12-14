package com.libreproject.feature.suite.writer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import com.libreproject.feature.suite.QuickStylePreset
import com.libreproject.feature.suite.R
import com.libreproject.feature.suite.SharedCommentsDeck
import com.libreproject.feature.suite.SharedStylesDeck
import com.libreproject.feature.suite.SharedTrackChangesDeck
import com.libreproject.feature.suite.SuiteInspectorScaffold
import com.libreproject.feature.suite.TrackChangesDeckMode
import com.libreproject.feature.suite.inspectorEngineModeItem
import com.libreproject.feature.suite.inspectorPartsSection
import com.libreproject.feature.suite.inspectorZoomSection

private val WRITER_QUICK_STYLES = listOf(
    QuickStylePreset(R.string.suite_style_body, "Text body"),
    QuickStylePreset(R.string.suite_style_heading_1, "Heading 1"),
    QuickStylePreset(R.string.suite_style_heading_2, "Heading 2"),
    QuickStylePreset(R.string.suite_style_heading_3, "Heading 3"),
    QuickStylePreset(R.string.suite_style_quote, "Quotations"),
)

/**
 * Multi-deck Writer Inspector Suite hosted inside the tablet docked side panel (Expanded)
 * or mobile ModalBottomSheet (Compact/Medium).
 * Covers Navigator, Properties (with live JSDialog sidebar), Styles, threaded Comments,
 * Track Changes, and Compare Documents.
 */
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
    onJsDialogAction: (dialogId: String, widgetId: String, widgetType: String, action: String, data: String?) -> Unit,
    onAddComment: (String) -> Unit,
    onReplyComment: (parentId: String, text: String) -> Unit,
    onResolveComment: (String) -> Unit,
    onDeleteComment: (String) -> Unit,
    onRequestCompareDocument: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SuiteInspectorScaffold(
        activeDeck = activeDeck,
        onSelectDeck = onSelectDeck,
        modifier = modifier,
    ) { deck ->
        when (deck) {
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
            InspectorDeckType.STYLES -> SharedStylesDeck(
                isReadOnly = session.isReadOnly,
                activeSidebarJsDialog = activeSidebarJsDialog,
                onExecuteUno = onExecuteUno,
                onJsDialogAction = onJsDialogAction,
                quickStyles = WRITER_QUICK_STYLES,
                quickStylesHeaderRes = R.string.suite_writer_quick_styles_header,
                styleFamilyName = "ParagraphStyles",
            )
            InspectorDeckType.COMMENTS -> SharedCommentsDeck(
                isReadOnly = session.isReadOnly,
                comments = comments,
                selectedCommentId = selectedCommentId,
                onAddComment = onAddComment,
                onReplyComment = onReplyComment,
                onResolveComment = onResolveComment,
                onDeleteComment = onDeleteComment,
            )
            InspectorDeckType.TRACK_CHANGES -> SharedTrackChangesDeck(
                mode = TrackChangesDeckMode.FULL,
                isReadOnly = session.isReadOnly,
                state = trackChangesState,
                onExecuteUno = onExecuteUno,
                onRequestCompareDocument = onRequestCompareDocument,
            )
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
        inspectorZoomSection(showZoomControls, zoomPercent, onZoomStep)
        inspectorEngineModeItem(session.runtimeMode, showDividerAfter = true)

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

        inspectorPartsSection(session.parts, onSelectPart)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PropertiesDeck(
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
            onJsDialogAction = { _, _, _, _, _ -> },
            onAddComment = {},
            onReplyComment = { _, _ -> },
            onResolveComment = {},
            onDeleteComment = {},
            onRequestCompareDocument = {},
        )
    }
}
