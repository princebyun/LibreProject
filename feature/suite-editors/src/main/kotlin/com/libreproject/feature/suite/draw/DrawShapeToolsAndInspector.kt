package com.libreproject.feature.suite.draw

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.jsdialog.JsDialogSidebarHost
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.FormattingToolbarState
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
 * Impress & Draw vector tools ribbon covering shapes, Bezier curves & point edit mode,
 * connectors, alignment/distribution, grouping, z-order, OLE insertion, Master view, and Slideshow launch.
 */
@Composable
fun DrawShapeToolbarStrip(
    family: DocumentFamily,
    formattingState: FormattingToolbarState,
    impressDrawState: ImpressDrawState,
    isReadOnly: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onToggleBezierMode: () -> Unit,
    onToggleMasterView: () -> Unit,
    onStartSlideshow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var alignMenuOpen by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
        ) {
            if (family == DocumentFamily.IMPRESS) {
                FilledTonalButton(onClick = onStartSlideshow) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.suite_impress_start_slideshow),
                        modifier = Modifier.padding(start = LibreSpacing.xxs),
                    )
                }
            }

            IconButton(
                onClick = { onExecuteUno(UnoCommand.UNDO, emptyMap()) },
                enabled = !isReadOnly && formattingState.canUndo,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(R.string.suite_fmt_undo))
            }
            IconButton(
                onClick = { onExecuteUno(UnoCommand.REDO, emptyMap()) },
                enabled = !isReadOnly && formattingState.canRedo,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = stringResource(R.string.suite_fmt_redo))
            }

            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_RECT, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_rect)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_ELLIPSE, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_ellipse)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_TEXT_BOX, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_text)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_ARROW, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_arrow)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_CONNECTOR, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_connector)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_BEZIER, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_bezier)) },
            )
            FilterChip(
                selected = impressDrawState.isBezierEditMode,
                onClick = onToggleBezierMode,
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_bezier_points)) },
            )

            Box {
                AssistChip(
                    onClick = { alignMenuOpen = true },
                    enabled = !isReadOnly,
                    label = { Text(stringResource(R.string.suite_draw_align_btn)) },
                )
                DropdownMenu(
                    expanded = alignMenuOpen,
                    onDismissRequest = { alignMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_left)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_LEFT, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_center)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_CENTER, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_right)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_RIGHT, emptyMap()) },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_top)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_TOP, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_middle)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_MIDDLE, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_bottom)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_BOTTOM, emptyMap()) },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_distribute)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_DISTRIBUTE, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_group)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_GROUP, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_ungroup)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_UNGROUP, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_front)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_BRING_TO_FRONT, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_back)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_SEND_TO_BACK, emptyMap()) },
                    )
                }
            }

            AssistChip(
                onClick = { onExecuteUno(UnoCommand.INSERT_OBJECT_STAR_MATH, emptyMap()) },
                enabled = !isReadOnly,
                leadingIcon = { Icon(Icons.Outlined.Functions, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text(stringResource(R.string.suite_ole_insert_math)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.INSERT_OBJECT_CHART, emptyMap()) },
                enabled = !isReadOnly,
                leadingIcon = { Icon(Icons.Outlined.BarChart, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text(stringResource(R.string.suite_ole_insert_chart)) },
            )

            if (family == DocumentFamily.IMPRESS) {
                FilterChip(
                    selected = impressDrawState.isMasterView,
                    onClick = onToggleMasterView,
                    leadingIcon = { Icon(Icons.Outlined.Layers, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.suite_impress_master_mode)) },
                )
            }
        }
    }
}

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImpressDrawPropertiesDeck(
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
private fun ImpressDrawStylesDeck(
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
private fun ImpressDrawCommentsDeck(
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
private fun ImpressDrawCompareDeck(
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

private fun InspectorDeckType.impressDeckTitleRes(): Int = when (this) {
    InspectorDeckType.NAVIGATOR -> R.string.suite_deck_navigator
    InspectorDeckType.PROPERTIES -> R.string.suite_deck_properties
    InspectorDeckType.STYLES -> R.string.suite_deck_styles
    InspectorDeckType.COMMENTS -> R.string.suite_deck_comments
    InspectorDeckType.TRACK_CHANGES -> R.string.suite_deck_track_changes
}

@Preview(showBackground = true, widthDp = 720)
@Composable
private fun DrawShapeToolbarStripPreview() {
    LibreTheme {
        DrawShapeToolbarStrip(
            family = DocumentFamily.IMPRESS,
            formattingState = FormattingToolbarState(canUndo = true),
            impressDrawState = ImpressDrawState(isBezierEditMode = true),
            isReadOnly = false,
            onExecuteUno = { _, _ -> },
            onToggleBezierMode = {},
            onToggleMasterView = {},
            onStartSlideshow = {},
        )
    }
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
