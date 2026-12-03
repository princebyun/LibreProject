package com.libreproject.core.jsdialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.JsWidgetNode

@Composable
fun JsDialogModalHost(
    payload: JsDialogPayload,
    onWidgetAction: (dialogId: String, widgetId: String, action: String, data: String?) -> Unit,
    onDismiss: (dialogId: String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onDismiss(payload.dialogId) },
        title = {
            Text(text = payload.title ?: stringResource(R.string.jsdialog_default_title))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                payload.rootWidget?.let { root ->
                    JsWidgetTreeNode(
                        dialogId = payload.dialogId,
                        node = root,
                        onWidgetAction = onWidgetAction,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(payload.dialogId) }) {
                Text(text = stringResource(R.string.jsdialog_action_close))
            }
        },
    )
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
        is JsWidgetNode.Container -> {
            if (node.orientation == JsWidgetNode.Orientation.HORIZONTAL) {
                Row(
                    modifier = modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    node.children.forEach { child ->
                        JsWidgetTreeNode(dialogId, child, onWidgetAction)
                    }
                }
            } else {
                Column(
                    modifier = modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    node.children.forEach { child ->
                        JsWidgetTreeNode(dialogId, child, onWidgetAction)
                    }
                }
            }
        }

        is JsWidgetNode.FixedText -> {
            Text(
                text = node.text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = modifier,
            )
        }

        is JsWidgetNode.ActionButton -> {
            Button(
                onClick = { onWidgetAction(dialogId, node.id, "click", node.unoCommand) },
                enabled = node.enabled,
                modifier = modifier,
            ) {
                Text(text = node.label)
            }
        }

        is JsWidgetNode.EditInput -> {
            OutlinedTextField(
                value = node.text,
                onValueChange = { next -> onWidgetAction(dialogId, node.id, "change", next) },
                enabled = node.enabled,
                placeholder = node.placeholder?.let { { Text(text = it) } },
                singleLine = true,
                modifier = modifier.fillMaxWidth(),
            )
        }

        is JsWidgetNode.CheckOrSwitch -> {
            Row(
                modifier = modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                Checkbox(
                    checked = node.checked,
                    onCheckedChange = { checked ->
                        onWidgetAction(dialogId, node.id, "change", checked.toString())
                    },
                    enabled = node.enabled,
                )
                Text(text = node.label, style = MaterialTheme.typography.bodyMedium)
            }
        }

        is JsWidgetNode.SpinField -> {
            Row(
                modifier = modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                Text(
                    text = "${node.value}${node.unit.orEmpty()}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onWidgetAction(dialogId, node.id, "minus", null) },
                    enabled = node.enabled && node.value > node.min,
                ) { Text("-") }
                TextButton(
                    onClick = { onWidgetAction(dialogId, node.id, "plus", null) },
                    enabled = node.enabled && node.value < node.max,
                ) { Text("+") }
            }
        }

        is JsWidgetNode.ComboOrList -> {
            val selectedLabel = node.entries.getOrElse(node.selectedIndex) { "" }
            Text(
                text = selectedLabel,
                style = MaterialTheme.typography.bodyMedium,
                modifier = modifier.padding(vertical = LibreSpacing.xxs),
            )
        }

        is JsWidgetNode.TabControl -> {
            val active = node.tabs.firstOrNull { it.id == node.selectedTabId } ?: node.tabs.firstOrNull()
            Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs)) {
                    node.tabs.forEach { tab ->
                        TextButton(onClick = { onWidgetAction(dialogId, node.id, "selecttab", tab.id) }) {
                            Text(text = tab.title)
                        }
                    }
                }
                active?.let { JsWidgetTreeNode(dialogId, it.content, onWidgetAction) }
            }
        }

        is JsWidgetNode.TreeList -> {
            Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs)) {
                node.rows.forEach { row ->
                    TextButton(
                        onClick = { onWidgetAction(dialogId, node.id, "select", row.rowId) },
                    ) {
                        Text(text = row.columns.joinToString(" · "))
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun JsDialogPreview() {
    LibreTheme {
        JsDialogModalHost(
            payload = JsDialogPayload(
                dialogId = "42",
                kind = JsDialogKind.MODAL_DIALOG,
                title = "Paragraph Properties",
                actionType = JsDialogActionType.FULL_UPDATE,
                rootWidget = JsWidgetNode.Container(
                    id = "root",
                    enabled = true,
                    visible = true,
                    orientation = JsWidgetNode.Orientation.VERTICAL,
                    children = listOf(
                        JsWidgetNode.CheckOrSwitch("widow", true, true, "Widow control", true),
                        JsWidgetNode.SpinField("indent", true, true, 12.0, 0.0, 100.0, 1.0, "pt"),
                    ),
                ),
            ),
            onWidgetAction = { _, _, _, _ -> },
            onDismiss = {},
        )
    }
}
