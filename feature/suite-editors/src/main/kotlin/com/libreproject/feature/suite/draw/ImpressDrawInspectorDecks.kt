package com.libreproject.feature.suite.draw

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.ImpressDrawState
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
 * Multi-deck Inspector for Impress & Draw hosting Layers/Master view, Slide Transitions,
 * Custom Animations, Transform/Align/Group, OLE insertion, Styles, Comments, and Track Changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImpressDrawInspectorDecks(
    activeDeck: InspectorDeckType,
    session: DocumentSession,
    impressDrawState: ImpressDrawState,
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
    onToggleMasterView: () -> Unit,
    onApplyTransition: (transitionId: String, durationSec: Float) -> Unit,
    onAddDrawLayer: (String) -> Unit,
    onSelectDrawLayer: (Int) -> Unit,
    onToggleDrawLayerVisibility: (Int) -> Unit,
    onDeleteDrawLayer: (Int) -> Unit,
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
                                text = stringResource(deck.impressDeckTitleRes()),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            when (activeDeck) {
                InspectorDeckType.NAVIGATOR -> ImpressDrawNavigatorDeck(
                    session = session,
                    state = impressDrawState,
                    zoomPercent = zoomPercent,
                    showZoomControls = showZoomControls,
                    onZoomStep = onZoomStep,
                    onSelectPart = onSelectPart,
                    onToggleMasterView = onToggleMasterView,
                    onAddDrawLayer = onAddDrawLayer,
                    onSelectDrawLayer = onSelectDrawLayer,
                    onToggleDrawLayerVisibility = onToggleDrawLayerVisibility,
                    onDeleteDrawLayer = onDeleteDrawLayer,
                )
                InspectorDeckType.PROPERTIES -> ImpressDrawPropertiesDeck(
                    family = session.family,
                    isReadOnly = session.isReadOnly,
                    state = impressDrawState,
                    activeSidebarJsDialog = activeSidebarJsDialog,
                    onExecuteUno = onExecuteUno,
                    onApplyTransition = onApplyTransition,
                    onJsDialogAction = onJsDialogAction,
                )
                InspectorDeckType.STYLES -> ImpressDrawStylesDeck(
                    isReadOnly = session.isReadOnly,
                    activeSidebarJsDialog = activeSidebarJsDialog,
                    onExecuteUno = onExecuteUno,
                    onJsDialogAction = onJsDialogAction,
                )
                InspectorDeckType.COMMENTS -> ImpressDrawCommentsDeck(
                    isReadOnly = session.isReadOnly,
                    comments = comments,
                    selectedCommentId = selectedCommentId,
                    onAddComment = onAddComment,
                    onReplyComment = onReplyComment,
                    onResolveComment = onResolveComment,
                    onDeleteComment = onDeleteComment,
                )
                InspectorDeckType.TRACK_CHANGES -> ImpressDrawCompareDeck(
                    isReadOnly = session.isReadOnly,
                    state = trackChangesState,
                    onExecuteUno = onExecuteUno,
                    onRequestCompareDocument = onRequestCompareDocument,
                )
            }
        }
    }
}

@Composable
private fun ImpressDrawNavigatorDeck(
    session: DocumentSession,
    state: ImpressDrawState,
    zoomPercent: Int,
    showZoomControls: Boolean,
    onZoomStep: (Int) -> Unit,
    onSelectPart: (Int) -> Unit,
    onToggleMasterView: () -> Unit,
    onAddDrawLayer: (String) -> Unit,
    onSelectDrawLayer: (Int) -> Unit,
    onToggleDrawLayerVisibility: (Int) -> Unit,
    onDeleteDrawLayer: (Int) -> Unit,
) {
    var draftLayerName by remember { mutableStateOf("") }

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
                    Text(text = stringResource(R.string.suite_zoom_percent, zoomPercent), style = MaterialTheme.typography.labelMedium)
                    IconButton(onClick = { onZoomStep(200) }) {
                        Icon(Icons.Outlined.ZoomIn, contentDescription = stringResource(R.string.suite_zoom_in))
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xxs))
            }
        }

        if (session.family == DocumentFamily.IMPRESS) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(text = stringResource(R.string.suite_impress_master_mode), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.isMasterView, onCheckedChange = { onToggleMasterView() })
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
            }
        } else {
            item {
                Text(
                    text = stringResource(R.string.suite_draw_layers_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (!session.isReadOnly) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = LibreSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    ) {
                        OutlinedTextField(
                            value = draftLayerName,
                            onValueChange = { draftLayerName = it },
                            placeholder = { Text(stringResource(R.string.suite_draw_layer_name_hint)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                val clean = draftLayerName.trim()
                                if (clean.isNotEmpty()) {
                                    onAddDrawLayer(clean)
                                    draftLayerName = ""
                                }
                            },
                            enabled = draftLayerName.isNotBlank(),
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.suite_draw_add_layer))
                        }
                    }
                }
            }
            items(state.layers, key = { it.index }) { layer ->
                val isActive = layer.index == state.activeLayerIndex
                OutlinedCard(
                    border = BorderStroke(
                        width = if (isActive) 2.dp else 1.dp,
                        color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectDrawLayer(layer.index) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xxs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(text = layer.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        // Full-size (48dp) targets: two 28dp buttons side by side were easy to mis-tap.
                        IconButton(onClick = { onToggleDrawLayerVisibility(layer.index) }) {
                            Icon(
                                imageVector = if (layer.isVisible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                contentDescription = stringResource(R.string.suite_draw_toggle_layer_visibility),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        if (!session.isReadOnly && state.layers.size > 1) {
                            IconButton(onClick = { onDeleteDrawLayer(layer.index) }) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = stringResource(R.string.suite_draw_delete_layer),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
            item { HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs)) }
        }

        item {
            val engineLabel = when (session.runtimeMode) {
                EngineRuntimeMode.FULL_LIBREOFFICE_KIT -> stringResource(R.string.suite_engine_full)
                EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE -> stringResource(R.string.suite_engine_embedded)
            }
            Text(text = engineLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = stringResource(R.string.suite_parts_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = LibreSpacing.xs),
            )
        }
        items(session.parts, key = { "${it.index}_${it.hash}" }) { part ->
            ListItem(
                headlineContent = { Text(text = part.name) },
                supportingContent = { Text(text = "#${part.index + 1}") },
                modifier = Modifier.clickable { onSelectPart(part.index) },
            )
        }
    }
}

private fun InspectorDeckType.impressDeckTitleRes(): Int = when (this) {
    InspectorDeckType.NAVIGATOR -> R.string.suite_deck_navigator
    InspectorDeckType.PROPERTIES -> R.string.suite_deck_properties
    InspectorDeckType.STYLES -> R.string.suite_deck_styles
    InspectorDeckType.COMMENTS -> R.string.suite_deck_comments
    InspectorDeckType.TRACK_CHANGES -> R.string.suite_deck_track_changes
}

@Preview(showBackground = true, widthDp = 340, heightDp = 520)
@Composable
private fun ImpressDrawInspectorPreview() {
    val sampleSession = DocumentSession(
        sessionId = SessionId("imp-preview"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///deck.odp"),
        workingFilePath = "/tmp/deck.odp",
        displayName = "Keynote.odp",
        mimeType = "application/vnd.oasis.opendocument.presentation",
        family = DocumentFamily.IMPRESS,
        pageOrPartCount = 2,
        currentPartIndex = 0,
        parts = listOf(DocumentPart(0, "Title", "s0"), DocumentPart(1, "Demo", "s1")),
        documentSizeTwips = TwipRect.A4_PAGE,
        isReadOnly = false,
        isModified = false,
        signatureState = SignatureState.NONE,
    )
    LibreTheme {
        ImpressDrawInspectorDecks(
            activeDeck = InspectorDeckType.PROPERTIES,
            session = sampleSession,
            impressDrawState = ImpressDrawState(activeTransitionId = "fade", transitionDurationSec = 0.8f),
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
            onToggleMasterView = {},
            onApplyTransition = { _, _ -> },
            onAddDrawLayer = {},
            onSelectDrawLayer = {},
            onToggleDrawLayerVisibility = {},
            onDeleteDrawLayer = {},
            onJsDialogAction = { _, _, _, _ -> },
            onAddComment = {},
            onReplyComment = { _, _ -> },
            onResolveComment = {},
            onDeleteComment = {},
            onRequestCompareDocument = {},
        )
    }
}
