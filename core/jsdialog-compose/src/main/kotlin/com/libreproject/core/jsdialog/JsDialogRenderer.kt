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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.JsWidgetNode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Adaptive Material 3 modal host for `LOK_CALLBACK_JSDIALOG` dialogs.
 * Presents as a spacious [ModalBottomSheet] on Compact phones and as an elevated
 * desktop-ergonomic modal [Dialog] on Medium/Expanded tablets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JsDialogModalHost(
    payload: JsDialogPayload,
    onWidgetAction: (dialogId: String, widgetId: String, action: String, data: String?) -> Unit,
    onDismiss: (dialogId: String) -> Unit,
    isCompact: Boolean = false,
) {
    val resolvedTitle = payload.title ?: stringResource(R.string.jsdialog_default_title)

    if (isCompact) {
        ModalBottomSheet(
            onDismissRequest = { onDismiss(payload.dialogId) },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LibreSpacing.md)
                    .padding(bottom = LibreSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = resolvedTitle,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onDismiss(payload.dialogId) }) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.jsdialog_action_close),
                        )
                    }
                }
                HorizontalDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                ) {
                    payload.rootWidget?.let { root ->
                        JsWidgetTreeNode(
                            dialogId = payload.dialogId,
                            node = root,
                            onWidgetAction = onWidgetAction,
                        )
                    }
                }
            }
        }
    } else {
        Dialog(
            onDismissRequest = { onDismiss(payload.dialogId) },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 6.dp,
                modifier = Modifier
                    .padding(LibreSpacing.md)
                    .widthIn(min = 340.dp, max = 560.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(LibreSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = resolvedTitle,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onDismiss(payload.dialogId) }) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.jsdialog_action_close),
                            )
                        }
                    }
                    HorizontalDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 520.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                    ) {
                        payload.rootWidget?.let { root ->
                            JsWidgetTreeNode(
                                dialogId = payload.dialogId,
                                node = root,
                                onWidgetAction = onWidgetAction,
                            )
                        }
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = { onDismiss(payload.dialogId) }) {
                            Text(text = stringResource(R.string.jsdialog_action_close))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Embedded Material 3 host for `JsDialogKind.SIDEBAR_DECK` rendered directly inside
 * the tablet docked inspector panel or mobile bottom sheet.
 */
@Composable
fun JsDialogSidebarHost(
    payload: JsDialogPayload,
    onWidgetAction: (dialogId: String, widgetId: String, action: String, data: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        payload.title?.takeIf { it.isNotBlank() }?.let { title ->
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        payload.rootWidget?.let { root ->
            JsWidgetTreeNode(
                dialogId = payload.dialogId,
                node = root,
                onWidgetAction = onWidgetAction,
            )
        }
    }
}

@Composable
fun JsWidgetTreeNode(
    dialogId: String,
    node: JsWidgetNode,
    onWidgetAction: (dialogId: String, widgetId: String, action: String, data: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!node.visible) return

    when (node) {
        is JsWidgetNode.Container -> RenderContainer(dialogId, node, onWidgetAction, modifier)
        is JsWidgetNode.FixedText -> RenderFixedText(node, modifier)
        is JsWidgetNode.ActionButton -> RenderActionButton(dialogId, node, onWidgetAction, modifier)
        is JsWidgetNode.EditInput -> RenderEditInput(dialogId, node, onWidgetAction, modifier)
        is JsWidgetNode.CheckOrSwitch -> RenderCheckOrSwitch(dialogId, node, onWidgetAction, modifier)
        is JsWidgetNode.SpinField -> RenderSpinField(dialogId, node, onWidgetAction, modifier)
        is JsWidgetNode.ComboOrList -> RenderComboOrList(dialogId, node, onWidgetAction, modifier)
        is JsWidgetNode.TabControl -> RenderTabControl(dialogId, node, onWidgetAction, modifier)
        is JsWidgetNode.TreeList -> RenderTreeList(dialogId, node, onWidgetAction, modifier)
        is JsWidgetNode.ColorPicker -> RenderColorPicker(dialogId, node, onWidgetAction, modifier)
    }
}

@Composable
private fun RenderContainer(
    dialogId: String,
    node: JsWidgetNode.Container,
    onWidgetAction: (String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    var expanded by remember(node.id, node.expanded) { mutableStateOf(node.expanded) }

    val body: @Composable () -> Unit = {
        when (node.orientation) {
            JsWidgetNode.Orientation.HORIZONTAL -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    node.children.forEach { child ->
                        Box(modifier = Modifier.weight(1f, fill = false)) {
                            JsWidgetTreeNode(dialogId, child, onWidgetAction)
                        }
                    }
                }
            }
            JsWidgetNode.Orientation.GRID -> {
                val cols = node.columns.coerceIn(1, 4)
                val visibleChildren = node.children.filter { it.visible }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    visibleChildren.chunked(cols).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            rowItems.forEach { child ->
                                Box(modifier = Modifier.weight(1f)) {
                                    JsWidgetTreeNode(dialogId, child, onWidgetAction)
                                }
                            }
                        }
                    }
                }
            }
            JsWidgetNode.Orientation.VERTICAL -> {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    node.children.forEach { child ->
                        JsWidgetTreeNode(dialogId, child, onWidgetAction)
                    }
                }
            }
        }
    }

    if (node.title != null || node.collapsible) {
        OutlinedCard(modifier = modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(LibreSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (node.collapsible && node.enabled) {
                                Modifier.clickable {
                                    expanded = !expanded
                                    onWidgetAction(dialogId, node.id, "toggle", expanded.toString())
                                }
                            } else {
                                Modifier
                            },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = node.title.orEmpty(),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (node.collapsible) {
                        Icon(
                            imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = stringResource(R.string.jsdialog_section_toggle),
                        )
                    }
                }
                if (!node.collapsible || expanded) {
                    body()
                }
            }
        }
    } else {
        Box(modifier = modifier.fillMaxWidth()) {
            body()
        }
    }
}

@Composable
private fun RenderFixedText(
    node: JsWidgetNode.FixedText,
    modifier: Modifier,
) {
    Text(
        text = node.text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (node.enabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = modifier,
    )
}

@Composable
private fun RenderActionButton(
    dialogId: String,
    node: JsWidgetNode.ActionButton,
    onWidgetAction: (String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    val onClick = { onWidgetAction(dialogId, node.id, "click", node.unoCommand) }
    when (node.role) {
        JsWidgetNode.ButtonRole.PRIMARY_OK -> {
            Button(onClick = onClick, enabled = node.enabled, modifier = modifier) {
                Text(text = node.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        JsWidgetNode.ButtonRole.CANCEL -> {
            OutlinedButton(onClick = onClick, enabled = node.enabled, modifier = modifier) {
                Text(text = node.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        JsWidgetNode.ButtonRole.STANDARD -> {
            FilledTonalButton(onClick = onClick, enabled = node.enabled, modifier = modifier) {
                Text(text = node.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RenderEditInput(
    dialogId: String,
    node: JsWidgetNode.EditInput,
    onWidgetAction: (String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    // Keyed by the widget only: the engine echoes every "change" back as a new node.text, often one
    // keystroke late, and re-creating the field from it would drop newer typing, break an open IME
    // composition and move the cursor to the start.
    var fieldValue by remember(node.id) {
        mutableStateOf(TextFieldValue(node.text, selection = TextRange(node.text.length)))
    }
    var isFocused by remember(node.id) { mutableStateOf(false) }
    LaunchedEffect(node.text, isFocused) {
        if (shouldAdoptRemoteEditText(fieldValue.text, node.text, isFocused)) {
            fieldValue = TextFieldValue(node.text, selection = TextRange(node.text.length))
        }
    }
    OutlinedTextField(
        value = fieldValue,
        onValueChange = { next ->
            val textChanged = next.text != fieldValue.text
            fieldValue = next
            // Cursor moves and composition updates without a text change are not edits.
            if (textChanged) onWidgetAction(dialogId, node.id, "change", next.text)
        },
        enabled = node.enabled,
        placeholder = node.placeholder?.let { { Text(text = it) } },
        singleLine = !node.multiline,
        minLines = if (node.multiline) 3 else 1,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused },
    )
}

/**
 * Whether an edit field should take over the engine's [remoteText]. While the user is in the field
 * their own text wins (the engine already receives every change); once they leave it, the engine's
 * value — possibly normalised or changed by the dialog's own logic — is shown.
 */
internal fun shouldAdoptRemoteEditText(localText: String, remoteText: String, isFocused: Boolean): Boolean =
    !isFocused && remoteText != localText

@Composable
private fun RenderCheckOrSwitch(
    dialogId: String,
    node: JsWidgetNode.CheckOrSwitch,
    onWidgetAction: (String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    val toggle = {
        val next = !node.checked
        onWidgetAction(dialogId, node.id, "change", next.toString())
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = node.enabled, onClick = toggle)
            .padding(vertical = LibreSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
    ) {
        when (node.style) {
            JsWidgetNode.CheckStyle.CHECKBOX -> {
                Checkbox(
                    checked = node.checked,
                    onCheckedChange = { checked ->
                        onWidgetAction(dialogId, node.id, "change", checked.toString())
                    },
                    enabled = node.enabled,
                )
                Text(
                    text = node.label,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            JsWidgetNode.CheckStyle.RADIO -> {
                RadioButton(
                    selected = node.checked,
                    onClick = { onWidgetAction(dialogId, node.id, "change", "true") },
                    enabled = node.enabled,
                )
                Text(
                    text = node.label,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            JsWidgetNode.CheckStyle.SWITCH -> {
                Text(
                    text = node.label,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = node.checked,
                    onCheckedChange = { checked ->
                        onWidgetAction(dialogId, node.id, "change", checked.toString())
                    },
                    enabled = node.enabled,
                )
            }
        }
    }
}

@Composable
private fun RenderSpinField(
    dialogId: String,
    node: JsWidgetNode.SpinField,
    onWidgetAction: (String, String, String, String?) -> Unit,
    modifier: Modifier,
) {
    var textValue by remember(node.id, node.value) { mutableStateOf(formatSpinNumber(node.value)) }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
    ) {
        FilledTonalIconButton(
            onClick = {
                val next = (node.value - node.step).coerceIn(node.min, node.max)
                textValue = formatSpinNumber(next)
                onWidgetAction(dialogId, node.id, "minus", textValue)
            },
            enabled = node.enabled && node.value > node.min,
        ) {
            Icon(
                imageVector = Icons.Outlined.Remove,
                contentDescription = stringResource(R.string.jsdialog_spin_decrease),
            )
        }
        OutlinedTextField(
            value = textValue,
            onValueChange = { raw ->
                textValue = raw
                raw.toDoubleOrNull()?.let { parsed ->
                    val clamped = parsed.coerceIn(node.min, node.max)
                    onWidgetAction(dialogId, node.id, "change", formatSpinNumber(clamped))
                }
            },
            enabled = node.enabled,
            singleLine = true,
            suffix = node.unit?.takeIf { it.isNotBlank() }?.let { unit -> { Text(text = unit) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f),
        )
        FilledTonalIconButton(
            onClick = {
                val next = (node.value + node.step).coerceIn(node.min, node.max)
                textValue = formatSpinNumber(next)
                onWidgetAction(dialogId, node.id, "plus", textValue)
            },
            enabled = node.enabled && node.value < node.max,
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = stringResource(R.string.jsdialog_spin_increase),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RenderComboOrList(
    dialogId: String,
    node: JsWidgetNode.ComboOrList,
    onWidgetAction: (String, String, String, String?) -> Unit,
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
                        onWidgetAction(dialogId, node.id, "selected", "$idx;$entry")
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RenderTabControl(
    dialogId: String,
    node: JsWidgetNode.TabControl,
    onWidgetAction: (String, String, String, String?) -> Unit,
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
                    onClick = { onWidgetAction(dialogId, node.id, "selecttab", tab.id) },
                    text = { Text(text = tab.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        JsWidgetTreeNode(dialogId, activePage.content, onWidgetAction)
    }
}

@Composable
private fun RenderTreeList(
    dialogId: String,
    node: JsWidgetNode.TreeList,
    onWidgetAction: (String, String, String, String?) -> Unit,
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
                            onWidgetAction(dialogId, node.id, "select", row.rowId)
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
                        onClick = { onWidgetAction(dialogId, node.id, "activate", row.rowId) },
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
private fun RenderColorPicker(
    dialogId: String,
    node: JsWidgetNode.ColorPicker,
    onWidgetAction: (String, String, String, String?) -> Unit,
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
                                    onWidgetAction(dialogId, node.id, "selected", hex)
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

private fun formatSpinNumber(value: Double): String {
    val rounded = value.roundToInt()
    return if (abs(value - rounded) < 0.001) {
        rounded.toString()
    } else {
        String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    }
}

@Preview(showBackground = true, widthDp = 440, heightDp = 640)
@Composable
private fun JsDialogModalHostPreview() {
    LibreTheme {
        JsDialogModalHost(
            payload = JsDialogPayload(
                dialogId = "42",
                kind = JsDialogKind.MODAL_DIALOG,
                title = "단락 스타일 속성",
                actionType = JsDialogActionType.FULL_UPDATE,
                rootWidget = JsWidgetNode.Container(
                    id = "root",
                    enabled = true,
                    visible = true,
                    orientation = JsWidgetNode.Orientation.VERTICAL,
                    children = listOf(
                        JsWidgetNode.TabControl(
                            id = "tabs",
                            enabled = true,
                            visible = true,
                            selectedTabId = "indents",
                            tabs = listOf(
                                JsWidgetNode.TabPage(
                                    id = "indents",
                                    title = "들여쓰기·간격",
                                    content = JsWidgetNode.Container(
                                        id = "indents_box",
                                        enabled = true,
                                        visible = true,
                                        orientation = JsWidgetNode.Orientation.VERTICAL,
                                        children = listOf(
                                            JsWidgetNode.SpinField("indent", true, true, 12.0, 0.0, 100.0, 1.0, "pt"),
                                            JsWidgetNode.ComboOrList(
                                                id = "spacing",
                                                enabled = true,
                                                visible = true,
                                                entries = listOf("1줄", "1.5줄", "2줄"),
                                                selectedIndex = 1,
                                                label = "줄 간격",
                                            ),
                                            JsWidgetNode.CheckOrSwitch(
                                                id = "widow",
                                                enabled = true,
                                                visible = true,
                                                label = "외톨이 줄 방지",
                                                checked = true,
                                                style = JsWidgetNode.CheckStyle.SWITCH,
                                            ),
                                            JsWidgetNode.ColorPicker(
                                                id = "bg_color",
                                                enabled = true,
                                                visible = true,
                                                label = "단락 배경색",
                                                selectedColorHex = "#1565C0",
                                            ),
                                        ),
                                    ),
                                ),
                                JsWidgetNode.TabPage(
                                    id = "styles",
                                    title = "스타일 트리",
                                    content = JsWidgetNode.TreeList(
                                        id = "style_tree",
                                        enabled = true,
                                        visible = true,
                                        headers = listOf("스타일 이름"),
                                        rows = listOf(
                                            JsWidgetNode.TreeRow(
                                                rowId = "0",
                                                columns = listOf("제목"),
                                                selected = false,
                                                children = listOf(
                                                    JsWidgetNode.TreeRow("1", listOf("제목 1"), true, emptyList()),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            onWidgetAction = { _, _, _, _ -> },
            onDismiss = {},
            isCompact = false,
        )
    }
}
