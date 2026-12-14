package com.libreproject.core.jsdialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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

/**
 * Adaptive Material 3 modal host for `LOK_CALLBACK_JSDIALOG` dialogs.
 * Presents as a spacious [ModalBottomSheet] on Compact phones and as an elevated
 * desktop-ergonomic modal [Dialog] on Medium/Expanded tablets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JsDialogModalHost(
    payload: JsDialogPayload,
    onWidgetAction: (dialogId: String, widgetId: String, widgetType: String, action: String, data: String?) -> Unit,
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
    onWidgetAction: (dialogId: String, widgetId: String, widgetType: String, action: String, data: String?) -> Unit,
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
            onWidgetAction = { _, _, _, _, _ -> },
            onDismiss = {},
            isCompact = false,
        )
    }
}
