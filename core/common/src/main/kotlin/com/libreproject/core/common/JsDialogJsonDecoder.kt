package com.libreproject.core.common

import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.JsWidgetNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Shared pure-Kotlin decoder for upstream LibreOffice `LOK_CALLBACK_JSDIALOG` JSON payloads
 * into immutable [JsDialogPayload] / [JsWidgetNode] trees.
 */
object JsDialogJsonDecoder {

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
            "pushbutton", "toolitem", "button", "okbutton", "cancelbutton", "responsebutton" -> {
                val role = when {
                    type == "okbutton" || id.equals("ok", ignoreCase = true) -> JsWidgetNode.ButtonRole.PRIMARY_OK
                    type == "cancelbutton" || id.equals("cancel", ignoreCase = true) -> JsWidgetNode.ButtonRole.CANCEL
                    else -> JsWidgetNode.ButtonRole.STANDARD
                }
                JsWidgetNode.ActionButton(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    label = text.ifBlank { id },
                    unoCommand = obj["command"]?.jsonPrimitive?.contentOrNull,
                    role = role,
                )
            }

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
                multiline = type == "multilineedit",
            )

            "spinfield", "metricfield", "formattedfield" -> JsWidgetNode.SpinField(
                id = id,
                enabled = enabled,
                visible = visible,
                value = obj["value"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                min = obj["min"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                max = obj["max"]?.jsonPrimitive?.doubleOrNull ?: 1000.0,
                step = obj["step"]?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0.0 } ?: 1.0,
                unit = obj["unit"]?.jsonPrimitive?.contentOrNull,
            )

            "checkbox", "radiobutton", "togglebutton", "switch" -> {
                val style = when (type) {
                    "radiobutton" -> JsWidgetNode.CheckStyle.RADIO
                    "togglebutton", "switch" -> JsWidgetNode.CheckStyle.SWITCH
                    else -> JsWidgetNode.CheckStyle.CHECKBOX
                }
                JsWidgetNode.CheckOrSwitch(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    label = text.ifBlank { id },
                    checked = obj["checked"]?.jsonPrimitive?.booleanOrNull
                        ?: obj["selected"]?.jsonPrimitive?.booleanOrNull
                        ?: false,
                    style = style,
                )
            }

            "combobox", "listbox" -> {
                val entries = (obj["entries"] as? JsonArray)?.mapNotNull { element ->
                    when (element) {
                        is JsonPrimitive -> element.contentOrNull
                        is JsonObject -> element["text"]?.jsonPrimitive?.contentOrNull
                        else -> null
                    }
                }.orEmpty()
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
                    label = text.takeIf { it.isNotBlank() },
                )
            }

            "colorlistbox", "colorpicker", "toolboxcolor" -> {
                val rawColor = obj["color"]?.jsonPrimitive?.contentOrNull
                    ?: obj["selected"]?.jsonPrimitive?.contentOrNull
                    ?: "#000000"
                val palette = (obj["palette"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::normalizeColorHex) }
                    ?.takeIf { it.isNotEmpty() }
                    ?: JsWidgetNode.DEFAULT_COLOR_PALETTE
                JsWidgetNode.ColorPicker(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    label = text.ifBlank { id },
                    selectedColorHex = normalizeColorHex(rawColor),
                    paletteHexColors = palette,
                )
            }

            "tabcontrol" -> {
                val selectedTab = obj["selected"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tabsArray = obj["tabs"] as? JsonArray
                val childrenArray = obj["children"] as? JsonArray
                val childrenById = childrenArray
                    ?.mapNotNull { it as? JsonObject }
                    ?.associateBy { it["id"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                    .orEmpty()

                val pages = tabsArray?.mapIndexedNotNull { idx, element ->
                    val tabObj = element as? JsonObject ?: return@mapIndexedNotNull null
                    val tabId = tabObj["id"]?.jsonPrimitive?.contentOrNull ?: idx.toString()
                    val tabText = tabObj["text"]?.jsonPrimitive?.contentOrNull ?: "Tab ${idx + 1}"
                    val contentObj = childrenById[tabId] ?: (childrenArray?.getOrNull(idx) as? JsonObject)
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

            "treeview", "treelistbox" -> {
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
                val title = text.ifBlank { obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                    .takeIf { it.isNotBlank() && (type == "frame" || type == "expander" || type == "panel") }
                val collapsible = type == "expander"
                val expanded = obj["expanded"]?.jsonPrimitive?.booleanOrNull ?: true
                val columns = obj["cols"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 4) ?: 2
                JsWidgetNode.Container(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    orientation = orientation,
                    children = children,
                    title = title,
                    collapsible = collapsible,
                    expanded = expanded,
                    columns = columns,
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
        val expanded = obj["expanded"]?.jsonPrimitive?.booleanOrNull ?: true
        val children = (obj["children"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(::parseTreeRow) }
            .orEmpty()
        return JsWidgetNode.TreeRow(rowId, columns, selected, children, expanded)
    }

    internal fun normalizeColorHex(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "#000000"
        val cleanHex = trimmed.removePrefix("#").removePrefix("0x").removePrefix("0X")
        if (cleanHex.length == 6 && cleanHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return "#${cleanHex.uppercase()}"
        }
        val asInt = trimmed.toLongOrNull()
        if (asInt != null && asInt >= 0L) {
            return String.format("#%06X", (asInt and 0xFFFFFFL))
        }
        return "#000000"
    }
}

/**
 * Immutable tree reducer applying incremental `PARTIAL_CONTROL_UPDATE` and `CLOSE` JSDialog
 * payloads onto an active dialog tree without losing sibling controls or scroll state.
 */
object JsDialogTreeMerger {

    fun applyUpdate(existing: JsDialogPayload?, incoming: JsDialogPayload): JsDialogPayload? {
        return when (incoming.actionType) {
            JsDialogActionType.CLOSE -> {
                if (existing == null || existing.dialogId == incoming.dialogId) null else existing
            }
            JsDialogActionType.FULL_UPDATE -> incoming
            JsDialogActionType.PARTIAL_CONTROL_UPDATE -> {
                val updatedWidget = incoming.rootWidget ?: return existing
                if (existing == null || existing.dialogId != incoming.dialogId || existing.rootWidget == null) {
                    return incoming
                }
                val mergedRoot = replaceWidgetById(existing.rootWidget!!, updatedWidget)
                existing.copy(
                    title = incoming.title ?: existing.title,
                    rootWidget = mergedRoot,
                )
            }
        }
    }

    private fun replaceWidgetById(current: JsWidgetNode, replacement: JsWidgetNode): JsWidgetNode {
        if (current.id.isNotEmpty() && current.id == replacement.id) {
            return replacement
        }
        return when (current) {
            is JsWidgetNode.Container -> {
                val nextChildren = current.children.map { child -> replaceWidgetById(child, replacement) }
                if (nextChildren == current.children) current else current.copy(children = nextChildren)
            }
            is JsWidgetNode.TabControl -> {
                val nextTabs = current.tabs.map { page ->
                    val nextContent = replaceWidgetById(page.content, replacement)
                    if (nextContent == page.content) page else page.copy(content = nextContent)
                }
                if (nextTabs == current.tabs) current else current.copy(tabs = nextTabs)
            }
            else -> current
        }
    }
}
