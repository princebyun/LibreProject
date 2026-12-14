package com.libreproject.core.jsdialog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.JsWidgetNode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RenderComboOrList(
    dialogId: String,
    node: JsWidgetNode.ComboOrList,
    onWidgetAction: (String, String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    var expanded by remember(node.id) { mutableStateOf(false) }
    val selectedLabel = node.entries.getOrElse(node.selectedIndex) { "" }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (node.enabled && node.entries.isNotEmpty()) expanded = it },
        modifier = modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            enabled = node.enabled,
            label = node.label?.let { { Text(text = it) } },
            placeholder = { Text(text = stringResource(R.string.jsdialog_combo_placeholder)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            singleLine = true,
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = node.enabled)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            node.entries.forEachIndexed { idx, entry ->
                DropdownMenuItem(
                    text = { Text(text = entry) },
                    onClick = {
                        expanded = false
                        onWidgetAction(dialogId, node.id, node.widgetType, "selected", "$idx;$entry")
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RenderTabControl(
    dialogId: String,
    node: JsWidgetNode.TabControl,
    onWidgetAction: (String, String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    if (node.tabs.isEmpty()) return
    val selectedIndex = node.tabs.indexOfFirst { it.id == node.selectedTabId }.coerceAtLeast(0)
    val activePage = node.tabs[selectedIndex]

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        PrimaryScrollableTabRow(
            selectedTabIndex = selectedIndex,
            edgePadding = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            node.tabs.forEach { tab ->
                Tab(
                    selected = tab.id == activePage.id,
                    enabled = node.enabled,
                    onClick = { onWidgetAction(dialogId, node.id, node.widgetType, "selecttab", tab.id) },
                    text = { Text(text = tab.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        JsWidgetTreeNode(dialogId, activePage.content, onWidgetAction)
    }
}

@Composable
internal fun RenderTreeList(
    dialogId: String,
    node: JsWidgetNode.TreeList,
    onWidgetAction: (String, String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    val expandedOverrides = remember(node.id) { mutableStateMapOf<String, Boolean>() }

    OutlinedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(LibreSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (node.headers.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                ) {
                    node.headers.forEach { header ->
                        Text(
                            text = header,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                HorizontalDivider()
            }

            fun flattenRows(rows: List<JsWidgetNode.TreeRow>, depth: Int): List<Pair<JsWidgetNode.TreeRow, Int>> {
                val out = mutableListOf<Pair<JsWidgetNode.TreeRow, Int>>()
                for (row in rows) {
                    out += row to depth
                    val isExpanded = expandedOverrides[row.rowId] ?: row.expanded
                    if (isExpanded && row.children.isNotEmpty()) {
                        out += flattenRows(row.children, depth + 1)
                    }
                }
                return out
            }

            val visibleRows = flattenRows(node.rows, depth = 0)
            visibleRows.forEach { (row, depth) ->
                val isExpanded = expandedOverrides[row.rowId] ?: row.expanded
                val bgColor = if (row.selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    Color.Transparent
                }
                val textColor = if (row.selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(bgColor)
                        .clickable(enabled = node.enabled) {
                            onWidgetAction(dialogId, node.id, node.widgetType, "select", row.rowId)
                        }
                        .padding(
                            start = LibreSpacing.xs + (depth * 16).dp,
                            end = LibreSpacing.xs,
                            top = LibreSpacing.xxs,
                            bottom = LibreSpacing.xxs,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                ) {
                    if (row.children.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                val next = !isExpanded
                                expandedOverrides[row.rowId] = next
                                onWidgetAction(
                                    dialogId,
                                    node.id,
                                    node.widgetType,
                                    if (next) "expand" else "collapse",
                                    row.rowId,
                                )
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = if (isExpanded) {
                                    Icons.Outlined.ExpandMore
                                } else {
                                    Icons.AutoMirrored.Outlined.KeyboardArrowRight
                                },
                                contentDescription = stringResource(R.string.jsdialog_tree_toggle),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Text(
                        text = row.columns.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { onWidgetAction(dialogId, node.id, node.widgetType, "activate", row.rowId) },
                        enabled = node.enabled,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.jsdialog_tree_activate),
                            tint = textColor,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun RenderColorPicker(
    dialogId: String,
    node: JsWidgetNode.ColorPicker,
    onWidgetAction: (String, String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    val activeColor = parseHexToComposeColor(node.selectedColorHex)

    OutlinedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(LibreSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = node.label,
                    style = MaterialTheme.typography.titleSmall,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(activeColor)
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                    )
                    Text(
                        text = node.selectedColorHex,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            node.paletteHexColors.chunked(5).forEach { rowHexes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    rowHexes.forEach { hex ->
                        val swatchColor = parseHexToComposeColor(hex)
                        val isSelected = hex.equals(node.selectedColorHex, ignoreCase = true)
                        val checkTint = if (swatchColor.luminance() > 0.5f) {
                            MaterialTheme.colorScheme.scrim
                        } else {
                            Color.White
                        }
                        Surface(
                            shape = CircleShape,
                            color = swatchColor,
                            border = BorderStroke(
                                width = if (isSelected) 2.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                            ),
                            modifier = Modifier
                                .size(34.dp)
                                .clickable(enabled = node.enabled) {
                                    onWidgetAction(dialogId, node.id, node.widgetType, "selected", hex)
                                },
                        ) {
                            if (isSelected) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = stringResource(R.string.jsdialog_color_selected),
                                        tint = checkTint,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun parseHexToComposeColor(hex: String): Color {
    val clean = hex.trim().removePrefix("#")
    val rgb = clean.toLongOrNull(16) ?: 0x000000L
    return Color((0xFF000000L or (rgb and 0xFFFFFFL)).toInt())
}
