package com.libreproject.feature.suite.draw

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.DrawLayer
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.ViewId
import com.libreproject.feature.suite.InspectorCommentsDeck
import com.libreproject.feature.suite.InspectorCommonActions
import com.libreproject.feature.suite.InspectorCommonState
import com.libreproject.feature.suite.R
import com.libreproject.feature.suite.SuiteInspectorScaffold
import com.libreproject.feature.suite.inspectorEngineModeItem
import com.libreproject.feature.suite.inspectorDecksFor
import com.libreproject.feature.suite.inspectorPartsSection
import com.libreproject.feature.suite.impress.toggleLabelRes
import com.libreproject.feature.suite.inspectorZoomSection

/**
 * Multi-deck Inspector for Impress & Draw hosting Layers/Master view, Slide Transitions,
 * Custom Animations, Transform/Align/Group, OLE insertion, and Comments.
 */
@Composable
fun ImpressDrawInspectorDecks(
    common: InspectorCommonState,
    actions: InspectorCommonActions,
    impressDrawState: ImpressDrawState,
    onToggleMasterView: () -> Unit,
    onAddDrawLayer: (String) -> Unit,
    onSelectDrawLayer: (Int) -> Unit,
    onToggleDrawLayerVisibility: (Int) -> Unit,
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
            InspectorDeckType.NAVIGATOR -> ImpressDrawNavigatorDeck(
                session = session,
                state = impressDrawState,
                zoomPercent = common.zoomPercent,
                showZoomControls = common.showZoomControls,
                onZoomStep = actions.onZoomStep,
                onSelectPart = actions.onSelectPart,
                onToggleMasterView = onToggleMasterView,
                onAddDrawLayer = onAddDrawLayer,
                onSelectDrawLayer = onSelectDrawLayer,
                onToggleDrawLayerVisibility = onToggleDrawLayerVisibility,
            )
            // Neither the styles nor the changes tab is offered here (inspectorDecksFor).
            InspectorDeckType.PROPERTIES,
            InspectorDeckType.STYLES,
            InspectorDeckType.TRACK_CHANGES,
            -> ImpressDrawPropertiesDeck(
                family = session.family,
                isReadOnly = session.isReadOnly,
                activeSidebarJsDialog = common.activeSidebarJsDialog,
                onExecuteUno = actions.onExecuteUno,
                onJsDialogAction = actions.onJsDialogAction,
            )
            InspectorDeckType.COMMENTS -> InspectorCommentsDeck(common, actions)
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
) {
    var draftLayerName by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LibreSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
    ) {
        inspectorZoomSection(showZoomControls, zoomPercent, onZoomStep)

        if (session.family == DocumentFamily.IMPRESS) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(text = stringResource(state.viewMode.toggleLabelRes), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.viewMode != SlideViewMode.NORMAL, onCheckedChange = { onToggleMasterView() })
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
                        Text(text = layerLabel(layer), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        // Visibility modifies LibreOffice's current LayerTabBar tab (SID_MODIFYLAYER);
                        // only enable on the tab currently held by the engine to avoid editing another layer.
                        // Delete Layer is omitted because SID_DELETE_LAYER opens an unbundled confirmation dialog.
                        IconButton(
                            onClick = { onToggleDrawLayerVisibility(layer.index) },
                            enabled = !session.isReadOnly && layer.index == state.engineActiveTabLayerIndex,
                        ) {
                            Icon(
                                imageVector = if (layer.isVisible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                contentDescription = stringResource(R.string.suite_draw_toggle_layer_visibility),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
            item { HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs)) }
        }

        inspectorEngineModeItem(session.runtimeMode)
        inspectorPartsSection(session.parts, onSelectPart)
    }
}

/** The standard layers have fixed names inside the engine, which mean nothing to the user. */
@Composable
private fun layerLabel(layer: DrawLayer): String = when (layer.internalName) {
    "layout" -> stringResource(R.string.suite_draw_layer_layout)
    "controls" -> stringResource(R.string.suite_draw_layer_controls)
    "measurelines" -> stringResource(R.string.suite_draw_layer_dimension_lines)
    else -> layer.name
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
            common = InspectorCommonState(activeDeck = InspectorDeckType.PROPERTIES, session = sampleSession),
            actions = InspectorCommonActions.NONE,
            impressDrawState = ImpressDrawState(),
            onToggleMasterView = {},
            onAddDrawLayer = {},
            onSelectDrawLayer = {},
            onToggleDrawLayerVisibility = {},
        )
    }
}
