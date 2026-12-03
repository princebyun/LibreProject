package com.libreproject.core.jsdialog

import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.JsWidgetNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Parses upstream LibreOffice vcl/jsdialog JSON payloads (LOK_CALLBACK_JSDIALOG)
 * into immutable Compose-ready widget trees.
 */
object JsDialogParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(rawJson: String): Result<JsDialogPayload> = runCatching {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val dialogId = root["id"]?.jsonPrimitive?.contentOrNull?.ifBlank { "0" } ?: "0"
        val title = root["title"]?.jsonPrimitive?.contentOrNull

        val actionStr = root["action"]?.jsonPrimitive?.contentOrNull?.lowercase()
        val actionType = when (actionStr) {
            "close" -> JsDialogActionType.CLOSE
            "update", "update_control" -> JsDialogActionType.PARTIAL_CONTROL_UPDATE
            else -> JsDialogActionType.FULL_UPDATE
        }

        val kindStr = root["jsontype"]?.jsonPrimitive?.contentOrNull?.lowercase()
        val kind = when (kindStr) {
            "sidebar" -> JsDialogKind.SIDEBAR_DECK
            "notebookbar" -> JsDialogKind.NOTEBOOKBAR
            "popup", "autofilter" -> JsDialogKind.POPUP
            else -> JsDialogKind.MODAL_DIALOG
        }

        val widgetRoot = if (actionType == JsDialogActionType.CLOSE) {
            null
        } else {
            val controlObj = root["control"] as? JsonObject ?: root
            parseWidget(controlObj)
        }

        JsDialogPayload(
            dialogId = dialogId,
            kind = kind,
            title = title,
            actionType = actionType,
            rootWidget = widgetRoot,
        )
    }

    private fun parseWidget(obj: JsonObject): JsWidgetNode {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val type = obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
        val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
        val visible = obj["visible"]?.jsonPrimitive?.booleanOrNull ?: true
        val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()

        return when (type) {
            "pushbutton", "toolitem", "button", "okbutton", "cancelbutton" -> JsWidgetNode.ActionButton(
                id = id,
                enabled = enabled,
                visible = visible,
                label = text.ifBlank { id },
                unoCommand = obj["command"]?.jsonPrimitive?.contentOrNull,
            )

            "fixedtext", "label" -> JsWidgetNode.FixedText(
                id = id,
                enabled = enabled,
                visible = visible,
                text = text,
            )

            "edit", "multilineedit" -> JsWidgetNode.EditInput(
                id = id,
                enabled = enabled,
                visible = visible,
                text = text,
                placeholder = obj["placeholder"]?.jsonPrimitive?.contentOrNull,
            )

            "spinfield", "metricfield" -> JsWidgetNode.SpinField(
                id = id,
                enabled = enabled,
                visible = visible,
                value = obj["value"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                min = obj["min"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                max = obj["max"]?.jsonPrimitive?.doubleOrNull ?: 1000.0,
                step = obj["step"]?.jsonPrimitive?.doubleOrNull ?: 1.0,
                unit = obj["unit"]?.jsonPrimitive?.contentOrNull,
            )

            "checkbox", "radiobutton", "togglebutton" -> JsWidgetNode.CheckOrSwitch(
                id = id,
                enabled = enabled,
                visible = visible,
                label = text.ifBlank { id },
                checked = obj["checked"]?.jsonPrimitive?.booleanOrNull
                    ?: obj["selected"]?.jsonPrimitive?.booleanOrNull
                    ?: false,
            )

            "combobox", "listbox" -> {
                val entries = (obj["entries"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    .orEmpty()
                val selected = obj["selectedEntries"]
                    ?.let { (it as? JsonArray)?.firstOrNull()?.jsonPrimitive?.contentOrNull?.toIntOrNull() }
                    ?: obj["selected"]?.jsonPrimitive?.intOrNull
                    ?: 0
                JsWidgetNode.ComboOrList(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    entries = entries,
                    selectedIndex = selected.coerceIn(0, (entries.size - 1).coerceAtLeast(0)),
                )
            }

            "tabcontrol" -> {
                val selectedTab = obj["selected"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tabsArray = obj["tabs"] as? JsonArray
                val childrenArray = obj["children"] as? JsonArray
                val pages = tabsArray?.mapIndexedNotNull { idx, element ->
                    val tabObj = element as? JsonObject ?: return@mapIndexedNotNull null
                    val tabId = tabObj["id"]?.jsonPrimitive?.contentOrNull ?: idx.toString()
                    val tabText = tabObj["text"]?.jsonPrimitive?.contentOrNull ?: "Tab ${idx + 1}"
                    val contentObj = (childrenArray?.getOrNull(idx) as? JsonObject)
                    val contentNode = if (contentObj != null) {
                        parseWidget(contentObj)
                    } else {
                        JsWidgetNode.Container(tabId, true, true, JsWidgetNode.Orientation.VERTICAL, emptyList())
                    }
                    JsWidgetNode.TabPage(tabId, tabText, contentNode)
                }.orEmpty()
                JsWidgetNode.TabControl(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    selectedTabId = selectedTab.ifBlank { pages.firstOrNull()?.id.orEmpty() },
                    tabs = pages,
                )
            }

            "treeview" -> {
                val headers = (obj["headers"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
                    .orEmpty()
                val rows = (obj["entries"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.let(::parseTreeRow) }
                    .orEmpty()
                JsWidgetNode.TreeList(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    headers = headers,
                    rows = rows,
                )
            }

            else -> {
                val orientation = when {
                    type.contains("grid") -> JsWidgetNode.Orientation.GRID
                    obj["vertical"]?.jsonPrimitive?.booleanOrNull == false -> JsWidgetNode.Orientation.HORIZONTAL
                    else -> JsWidgetNode.Orientation.VERTICAL
                }
                val children = (obj["children"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.let(::parseWidget) }
                    .orEmpty()
                JsWidgetNode.Container(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    orientation = orientation,
                    children = children,
                )
            }
        }
    }

    private fun parseTreeRow(obj: JsonObject): JsWidgetNode.TreeRow {
        val rowId = obj["row"]?.jsonPrimitive?.contentOrNull ?: obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val columns = (obj["columns"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
            ?: listOfNotNull(obj["text"]?.jsonPrimitive?.contentOrNull)
        val selected = obj["selected"]?.jsonPrimitive?.booleanOrNull ?: false
        val children = (obj["children"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(::parseTreeRow) }
            .orEmpty()
        return JsWidgetNode.TreeRow(rowId, columns, selected, children)
    }
}
