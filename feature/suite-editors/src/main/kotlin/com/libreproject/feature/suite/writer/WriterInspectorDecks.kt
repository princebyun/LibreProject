package com.libreproject.feature.suite.writer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentHeading
import com.libreproject.core.model.DocumentOutlineState
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.StyleFamily
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.TrackedChange
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import com.libreproject.feature.suite.InsertTableDialog
import com.libreproject.feature.suite.QuickStylePreset
import com.libreproject.feature.suite.InspectorCommentsDeck
import com.libreproject.feature.suite.InspectorCommonActions
import com.libreproject.feature.suite.InspectorCommonState
import com.libreproject.feature.suite.R
import com.libreproject.feature.suite.SharedStylesDeck
import com.libreproject.feature.suite.SharedTrackChangesDeck
import com.libreproject.feature.suite.SuiteInspectorScaffold
import com.libreproject.feature.suite.inspectorDecksFor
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
    common: InspectorCommonState,
    actions: InspectorCommonActions,
    trackChangesState: TrackChangesState,
    onSettleChange: (id: Long, accept: Boolean) -> Unit,
    onGoToChange: (id: Long) -> Unit,
    outline: DocumentOutlineState,
    onGoToHeading: (DocumentHeading) -> Unit,
    onRefreshOutline: () -> Unit,
    onRequestCompareDocument: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = common.session
    SuiteInspectorScaffold(
        activeDeck = common.activeDeck,
        onSelectDeck = actions.onSelectDeck,
        availableDecks = inspectorDecksFor(session.family),
        modifier = modifier,
    ) { deck ->
        when (deck) {
            InspectorDeckType.NAVIGATOR -> NavigatorDeck(
                session = session,
                zoomPercent = common.zoomPercent,
                showZoomControls = common.showZoomControls,
                onZoomStep = actions.onZoomStep,
                onSelectPart = actions.onSelectPart,
                onExecuteUno = actions.onExecuteUno,
                outline = outline,
                onGoToHeading = onGoToHeading,
                onRefreshOutline = onRefreshOutline,
            )
            InspectorDeckType.PROPERTIES -> PropertiesDeck(
                isReadOnly = session.isReadOnly,
                activeSidebarJsDialog = common.activeSidebarJsDialog,
                onExecuteUno = actions.onExecuteUno,
                onJsDialogAction = actions.onJsDialogAction,
            )
            InspectorDeckType.STYLES -> SharedStylesDeck(
                isReadOnly = session.isReadOnly,
                activeSidebarJsDialog = common.activeSidebarJsDialog,
                onExecuteUno = actions.onExecuteUno,
                onJsDialogAction = actions.onJsDialogAction,
                quickStyles = WRITER_QUICK_STYLES,
                quickStylesHeaderRes = R.string.suite_writer_quick_styles_header,
                quickStyleFamily = StyleFamily.PARAGRAPH,
                styleNames = common.styleNames,
            )
            InspectorDeckType.COMMENTS -> InspectorCommentsDeck(common, actions)
            InspectorDeckType.TRACK_CHANGES -> SharedTrackChangesDeck(
                isReadOnly = session.isReadOnly,
                state = trackChangesState,
                onExecuteUno = actions.onExecuteUno,
                onSettleChange = onSettleChange,
                onGoToChange = onGoToChange,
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
    outline: DocumentOutlineState,
    onGoToHeading: (DocumentHeading) -> Unit,
    onRefreshOutline: () -> Unit,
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
                    onClick = { onExecuteUno(UnoCommand.INSERT_FOOTNOTE, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_writer_tool_footnote)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.INSERT_ENDNOTE, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_writer_tool_endnote)) },
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }

        // Only the full engine can write the copy the headings are read from.
        if (session.family == DocumentFamily.WRITER && session.runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            outlineSection(outline, onGoToHeading, onRefreshOutline)
        }

        inspectorPartsSection(session.parts, onSelectPart)
    }
}

private fun LazyListScope.outlineSection(
    outline: DocumentOutlineState,
    onGoToHeading: (DocumentHeading) -> Unit,
    onRefresh: () -> Unit,
) {
    val isLoading = outline.status == DocumentOutlineState.Status.LOADING
    item(key = "outline_header") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.suite_outline_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onRefresh, enabled = !isLoading) {
                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.suite_outline_refresh))
            }
        }
    }
    val notice = when {
        outline.status == DocumentOutlineState.Status.FAILED -> R.string.suite_outline_failed
        outline.headings.isNotEmpty() -> null
        isLoading -> R.string.suite_outline_loading
        else -> R.string.suite_outline_empty
    }
    if (notice != null) {
        item(key = "outline_notice") {
            Text(
                text = stringResource(notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    items(outline.headings) { heading -> OutlineRow(heading, onClick = { onGoToHeading(heading) }) }
    item(key = "outline_end") { HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs)) }
}

@Composable
private fun OutlineRow(heading: DocumentHeading, onClick: () -> Unit) {
    val levelLabel = stringResource(R.string.suite_outline_level, heading.level)
    Text(
        text = heading.title,
        style = if (heading.level == 1) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .wrapContentHeight(Alignment.CenterVertically)
            .padding(start = LibreSpacing.md * (heading.level - 1).coerceAtMost(MAX_OUTLINE_INDENT))
            .semantics { stateDescription = levelLabel },
    )
}

/** Deeper headings stay readable in the narrow panel. */
private const val MAX_OUTLINE_INDENT = 5

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PropertiesDeck(
    isReadOnly: Boolean,
    activeSidebarJsDialog: JsDialogPayload?,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onJsDialogAction: (String, String, String, String, String?) -> Unit,
) {
    var showInsertTable by rememberSaveable { mutableStateOf(false) }
    if (showInsertTable) {
        InsertTableDialog(onExecuteUno = onExecuteUno, onDismiss = { showInsertTable = false })
    }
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
                    onClick = { showInsertTable = true },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_writer_tool_insert_table)) }
                OutlinedButton(
                    onClick = { onExecuteUno(UnoCommand.MERGE_CELLS, emptyMap()) },
                    enabled = !isReadOnly,
                ) { Text(stringResource(R.string.suite_writer_tool_merge_cells)) }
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
            common = InspectorCommonState(
                activeDeck = InspectorDeckType.TRACK_CHANGES,
                session = sampleSession,
                comments = listOf(
                    DocumentComment("c1", "Kim", "2026-12-03", "Review section 2"),
                ),
            ),
            actions = InspectorCommonActions.NONE,
            trackChangesState = TrackChangesState(
                isRecording = true,
                changes = listOf(
                    TrackedChange(1, TrackedChange.Kind.INSERTED, "Kim", "2026-12-03 10:20", "새 문장"),
                    TrackedChange(2, TrackedChange.Kind.FORMATTED, "Lee", "2026-12-03 10:25", ""),
                ),
            ),
            onSettleChange = { _, _ -> },
            onGoToChange = {},
            outline = DocumentOutlineState(),
            onGoToHeading = {},
            onRefreshOutline = {},
            onRequestCompareDocument = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 340)
@Composable
private fun OutlineSectionPreview() {
    LibreTheme {
        LazyColumn(modifier = Modifier.padding(LibreSpacing.md)) {
            outlineSection(
                outline = DocumentOutlineState(
                    headings = listOf(
                        DocumentHeading(level = 1, title = "사업 개요", text = "사업 개요"),
                        DocumentHeading(level = 2, title = "추진 배경", text = "추진 배경"),
                        DocumentHeading(level = 3, title = "관련 법령", text = "관련 법령"),
                    ),
                    status = DocumentOutlineState.Status.READY,
                ),
                onGoToHeading = {},
                onRefresh = {},
            )
        }
    }
}
