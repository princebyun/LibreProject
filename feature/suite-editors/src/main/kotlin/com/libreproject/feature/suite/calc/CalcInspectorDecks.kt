package com.libreproject.feature.suite.calc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CommentCommandSet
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

private val CALC_QUICK_STYLES = listOf(
    QuickStylePreset(R.string.suite_calc_style_default, "Default"),
    QuickStylePreset(R.string.suite_calc_style_heading, "Heading"),
    QuickStylePreset(R.string.suite_calc_style_accent, "Accent"),
    QuickStylePreset(R.string.suite_calc_style_good, "Good"),
    QuickStylePreset(R.string.suite_calc_style_bad, "Bad"),
    QuickStylePreset(R.string.suite_calc_style_neutral, "Neutral"),
)

/**
 * Multi-deck Calc Inspector hosted in the tablet docked side panel (Expanded) or
 * mobile ModalBottomSheet (Compact/Medium), exposing Freeze Panes, row/column tools,
 * Pivot Table, Conditional Formatting, Data Validation, Chart2, Styles, Comments, and Track Changes.
 */
@Composable
fun CalcInspectorDecks(
    activeDeck: InspectorDeckType,
    session: DocumentSession,
    calcState: CalcSpreadsheetState,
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
    onSelectFreezeMode: (CalcFreezeMode) -> Unit,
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
            InspectorDeckType.NAVIGATOR -> CalcNavigatorDeck(
                session = session,
                calcState = calcState,
                zoomPercent = zoomPercent,
                showZoomControls = showZoomControls,
                onZoomStep = onZoomStep,
                onSelectPart = onSelectPart,
                onExecuteUno = onExecuteUno,
                onSelectFreezeMode = onSelectFreezeMode,
            )
            InspectorDeckType.PROPERTIES -> CalcDataToolsDeck(
                isReadOnly = session.isReadOnly,
                calcState = calcState,
                activeSidebarJsDialog = activeSidebarJsDialog,
                onExecuteUno = onExecuteUno,
                onJsDialogAction = onJsDialogAction,
            )
            InspectorDeckType.STYLES -> SharedStylesDeck(
                isReadOnly = session.isReadOnly,
                activeSidebarJsDialog = activeSidebarJsDialog,
                onExecuteUno = onExecuteUno,
                onJsDialogAction = onJsDialogAction,
                quickStyles = CALC_QUICK_STYLES,
                quickStylesHeaderRes = R.string.suite_calc_quick_styles_header,
                styleFamilyName = "CellStyles",
            )
            InspectorDeckType.COMMENTS -> SharedCommentsDeck(
                isReadOnly = session.isReadOnly,
                commands = CommentCommandSet.forFamily(session.family),
                comments = comments,
                selectedCommentId = selectedCommentId,
                onAddComment = onAddComment,
                onReplyComment = onReplyComment,
                onResolveComment = onResolveComment,
                onDeleteComment = onDeleteComment,
            )
            InspectorDeckType.TRACK_CHANGES -> SharedTrackChangesDeck(
                mode = TrackChangesDeckMode.CALC_SUMMARY,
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
private fun CalcNavigatorDeck(
    session: DocumentSession,
    calcState: CalcSpreadsheetState,
    zoomPercent: Int,
    showZoomControls: Boolean,
    onZoomStep: (Int) -> Unit,
    onSelectPart: (Int) -> Unit,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onSelectFreezeMode: (CalcFreezeMode) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
    ) {
        inspectorZoomSection(showZoomControls, zoomPercent, onZoomStep)

        item {
            Text(
                text = stringResource(R.string.suite_calc_freeze_btn),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                AssistChip(
                    onClick = { onSelectFreezeMode(CalcFreezeMode.AT_CURSOR) },
                    label = { Text(stringResource(R.string.suite_calc_freeze_cursor)) },
                )
                AssistChip(
                    onClick = { onSelectFreezeMode(CalcFreezeMode.FIRST_ROW) },
                    label = { Text(stringResource(R.string.suite_calc_freeze_first_row)) },
                )
                AssistChip(
                    onClick = { onSelectFreezeMode(CalcFreezeMode.FIRST_COLUMN) },
                    label = { Text(stringResource(R.string.suite_calc_freeze_first_col)) },
                )
                if (calcState.isFrozenPanes) {
                    AssistChip(
                        onClick = { onSelectFreezeMode(CalcFreezeMode.UNFREEZE) },
                        label = { Text(stringResource(R.string.suite_calc_freeze_clear)) },
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }

        item {
            Text(
                text = stringResource(R.string.suite_calc_section_rows_cols),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                modifier = Modifier.padding(top = LibreSpacing.xs),
            ) {
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_INSERT_ROWS_BEFORE, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_insert_row)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_DELETE_ROWS, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_delete_row)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_INSERT_COLUMNS_BEFORE, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_insert_col)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_DELETE_COLUMNS, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_delete_col)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_OPTIMAL_COLUMN_WIDTH, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_optimal_col_width)) },
                )
                AssistChip(
                    onClick = { onExecuteUno(UnoCommand.CALC_OPTIMAL_ROW_HEIGHT, emptyMap()) },
                    enabled = !session.isReadOnly,
                    label = { Text(stringResource(R.string.suite_calc_optimal_row_height)) },
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
        }

        inspectorEngineModeItem(session.runtimeMode)
        inspectorPartsSection(session.parts, onSelectPart)
    }
}

@Preview(showBackground = true, widthDp = 340, heightDp = 520)
@Composable
private fun CalcInspectorDecksPreview() {
    val sampleSession = DocumentSession(
        sessionId = SessionId("calc-preview"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///budget.ods"),
        workingFilePath = "/tmp/budget.ods",
        displayName = "FY2026_Budget.ods",
        mimeType = "application/vnd.oasis.opendocument.spreadsheet",
        family = DocumentFamily.CALC,
        pageOrPartCount = 2,
        currentPartIndex = 0,
        parts = listOf(DocumentPart(0, "Summary", "h0"), DocumentPart(1, "Details", "h1")),
        documentSizeTwips = TwipRect.A4_PAGE,
        isReadOnly = false,
        isModified = false,
        signatureState = SignatureState.NONE,
    )
    LibreTheme {
        CalcInspectorDecks(
            activeDeck = InspectorDeckType.PROPERTIES,
            session = sampleSession,
            calcState = CalcSpreadsheetState(isAutoFilterActive = true, isFrozenPanes = true),
            zoomPercent = 100,
            showZoomControls = false,
            activeSidebarJsDialog = null,
            comments = emptyList(),
            selectedCommentId = null,
            trackChangesState = TrackChangesState(),
            onSelectDeck = {},
            onZoomStep = {},
            onSelectPart = {},
            onExecuteUno = { _, _ -> },
            onSelectFreezeMode = {},
            onJsDialogAction = { _, _, _, _, _ -> },
            onAddComment = {},
            onReplyComment = { _, _ -> },
            onResolveComment = {},
            onDeleteComment = {},
            onRequestCompareDocument = {},
        )
    }
}
