package com.libreproject.core.jsdialog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.JsWidgetNode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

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

private fun formatSpinNumber(value: Double): String {
    val rounded = value.roundToInt()
    return if (abs(value - rounded) < 0.001) {
        rounded.toString()
    } else {
        String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    }
}
