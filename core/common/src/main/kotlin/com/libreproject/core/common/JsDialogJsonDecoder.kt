package com.libreproject.core.common

import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.JsWidgetNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Shared pure-Kotlin decoder for upstream LibreOffice `LOK_CALLBACK_JSDIALOG` JSON payloads
 * into immutable [JsDialogPayload] / [JsWidgetNode] trees.
 */
object JsDialogJsonDecoder {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(rawJson: String): Result<JsDialogPayload> = runCatching {
        val root = json.parseToJsonElement(rawJson) as? JsonObject
            ?: throw IllegalArgumentException("Expected JSDialog root JSON object")
        val dialogId = root.stringOrNull("id")?.ifBlank { "0" } ?: "0"
        val title = root.stringOrNull("title")

        val actionStr = root.stringOrNull("action")?.trim()?.lowercase()
        val actionType = when {
            actionStr.isNullOrEmpty() ||
                actionStr == "full" ||
                actionStr == "full_update" ||
                actionStr == "create" -> JsDialogActionType.FULL_UPDATE
            actionStr == "close" -> JsDialogActionType.CLOSE
            actionStr == "update" || actionStr == "update_control" -> JsDialogActionType.PARTIAL_CONTROL_UPDATE
            else -> throw IllegalArgumentException("Unsupported JSDialog action: $actionStr")
        }

        val kindStr = root.stringOrNull("jsontype")?.trim()?.lowercase()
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
        val id = obj.stringOrNull("id").orEmpty()
        val type = obj.stringOrNull("type")?.trim()?.lowercase().orEmpty()
        val enabled = obj.boolOrNull("enabled") ?: true
        val visible = obj.boolOrNull("visible") ?: true
        val text = obj.stringOrNull("text").orEmpty()

        return when (type) {
            "pushbutton", "toolitem", "button", "okbutton", "cancelbutton", "responsebutton" -> {
                val role = when {
                    type == "okbutton" || id.equals("ok", ignoreCase = true) -> JsWidgetNode.ButtonRole.PRIMARY_OK
                    type == "cancelbutton" || id.equals("cancel", ignoreCase = true) -> JsWidgetNode.ButtonRole.CANCEL
                    else -> JsWidgetNode.ButtonRole.STANDARD
                }
                val executorType = when (type) {
                    "toolitem" -> "toolbox"
                    "responsebutton" -> "responsebutton"
                    else -> "pushbutton"
                }
                JsWidgetNode.ActionButton(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    label = text.ifBlank { id },
                    unoCommand = obj.stringOrNull("command"),
                    role = role,
                    widgetType = executorType,
                )
            }

            "fixedtext", "label" -> JsWidgetNode.FixedText(
                id = id,
                enabled = enabled,
                visible = visible,
                text = text,
                widgetType = "fixedtext",
            )

            "edit", "multilineedit" -> JsWidgetNode.EditInput(
                id = id,
                enabled = enabled,
                visible = visible,
                text = text,
                placeholder = obj.stringOrNull("placeholder"),
                multiline = type == "multilineedit",
                widgetType = "edit",
            )

            "spinfield", "metricfield", "formattedfield" -> JsWidgetNode.SpinField(
                id = id,
                enabled = enabled,
                visible = visible,
                value = obj.doubleOrNull("value") ?: 0.0,
                min = obj.doubleOrNull("min") ?: 0.0,
                max = obj.doubleOrNull("max") ?: 1000.0,
                step = obj.doubleOrNull("step")?.takeIf { it > 0.0 } ?: 1.0,
                unit = obj.stringOrNull("unit"),
                widgetType = "spinfield",
            )

            "checkbox", "radiobutton", "togglebutton", "switch" -> {
                val style = when (type) {
                    "radiobutton" -> JsWidgetNode.CheckStyle.RADIO
                    "togglebutton", "switch" -> JsWidgetNode.CheckStyle.SWITCH
                    else -> JsWidgetNode.CheckStyle.CHECKBOX
                }
                val executorType = when (type) {
                    "radiobutton" -> "radiobutton"
                    "togglebutton" -> "pushbutton"
                    else -> "checkbox"
                }
                JsWidgetNode.CheckOrSwitch(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    label = text.ifBlank { id },
                    checked = obj.boolOrNull("checked")
                        ?: obj.boolOrNull("selected")
                        ?: false,
                    style = style,
                    widgetType = executorType,
                )
            }

            "combobox", "listbox" -> {
                val entries = (obj["entries"] as? JsonArray)?.mapNotNull { element ->
                    when (element) {
                        is JsonPrimitive -> element.contentOrNull
                        is JsonObject -> element.stringOrNull("text")
                        else -> null
                    }
                }.orEmpty()
                val selected = (obj["selectedEntries"] as? JsonArray)
                    ?.firstOrNull()
                    ?.asPrimitiveOrNull()
                    ?.contentOrNull
                    ?.trim()
                    ?.toIntOrNull()
                    ?: obj.intOrNull("selected")
                    ?: 0
                JsWidgetNode.ComboOrList(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    entries = entries,
                    selectedIndex = selected.coerceIn(0, (entries.size - 1).coerceAtLeast(0)),
                    label = text.takeIf { it.isNotBlank() },
                    widgetType = if (type == "listbox") "listbox" else "combobox",
                )
            }

            "colorlistbox", "colorpicker", "toolboxcolor" -> {
                val colorPrimitive = obj["color"].asPrimitiveOrNull()
                    ?: obj["selected"].asPrimitiveOrNull()
                val palette = (obj["palette"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.let(::normalizeColorPrimitive) }
                    ?.takeIf { it.isNotEmpty() }
                    ?: JsWidgetNode.DEFAULT_COLOR_PALETTE
                JsWidgetNode.ColorPicker(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    label = text.ifBlank { id },
                    selectedColorHex = colorPrimitive?.let(::normalizeColorPrimitive) ?: "#000000",
                    paletteHexColors = palette,
                    widgetType = if (type == "toolboxcolor") "toolbox" else "combobox",
                )
            }

            "tabcontrol" -> {
                val selectedTab = obj.stringOrNull("selected").orEmpty()
                val tabsArray = obj["tabs"] as? JsonArray
                val childrenArray = obj["children"] as? JsonArray
                val childrenById = childrenArray
                    ?.mapNotNull { it as? JsonObject }
                    ?.associateBy { it.stringOrNull("id").orEmpty() }
                    .orEmpty()

                val pages = tabsArray?.mapIndexedNotNull { idx, element ->
                    val tabObj = element as? JsonObject ?: return@mapIndexedNotNull null
                    val tabId = tabObj.stringOrNull("id") ?: idx.toString()
                    val tabText = tabObj.stringOrNull("text") ?: "Tab ${idx + 1}"
                    val contentObj = childrenById[tabId] ?: (childrenArray?.getOrNull(idx) as? JsonObject)
                    val contentNode = if (contentObj != null) {
                        runCatching { parseWidget(contentObj) }.getOrElse {
                            JsWidgetNode.Container(tabId, true, true, JsWidgetNode.Orientation.VERTICAL, emptyList())
                        }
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
                    widgetType = "tabcontrol",
                )
            }

            "treeview", "treelistbox" -> {
                val headers = (obj["headers"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.stringOrNull("text") }
                    .orEmpty()
                val rows = (obj["entries"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.let { rowObj -> runCatching { parseTreeRow(rowObj) }.getOrNull() } }
                    .orEmpty()
                JsWidgetNode.TreeList(
                    id = id,
                    enabled = enabled,
                    visible = visible,
                    headers = headers,
                    rows = rows,
                    widgetType = "treeview",
                )
            }

            else -> {
                val orientation = when {
                    type.contains("grid") -> JsWidgetNode.Orientation.GRID
                    obj.boolOrNull("vertical") == false -> JsWidgetNode.Orientation.HORIZONTAL
                    else -> JsWidgetNode.Orientation.VERTICAL
                }
                val children = (obj["children"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.let { childObj -> runCatching { parseWidget(childObj) }.getOrNull() } }
                    .orEmpty()
                val title = text.ifBlank { obj.stringOrNull("title").orEmpty() }
                    .takeIf { it.isNotBlank() && (type == "frame" || type == "expander" || type == "panel") }
                val collapsible = type == "expander"
                val expanded = obj.boolOrNull("expanded") ?: true
                val columns = obj.intOrNull("cols")?.coerceIn(1, 4) ?: 2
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
                    widgetType = if (collapsible) "expander" else type.ifBlank { "container" },
                )
            }
        }
    }

    private fun parseTreeRow(obj: JsonObject): JsWidgetNode.TreeRow {
        val rowId = obj.stringOrNull("row") ?: obj.stringOrNull("id").orEmpty()
        val columns = (obj["columns"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.stringOrNull("text") }
            ?: listOfNotNull(obj.stringOrNull("text"))
        val selected = obj.boolOrNull("selected") ?: false
        val expanded = obj.boolOrNull("expanded") ?: true
        val children = (obj["children"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(::parseTreeRow) }
            .orEmpty()
        return JsWidgetNode.TreeRow(rowId, columns, selected, children, expanded)
    }

    private fun normalizeColorPrimitive(primitive: JsonPrimitive): String {
        if (!primitive.isString) {
            val numeric = primitive.content.trim().toLongOrNull()
            return if (numeric != null && numeric >= 0L) {
                String.format("#%06X", (numeric and 0xFFFFFFL))
            } else {
                "#000000"
            }
        }
        return normalizeColorHex(primitive.contentOrNull.orEmpty())
    }

    internal fun normalizeColorHex(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "#000000"
        val hasHexPrefix = trimmed.startsWith("#") || trimmed.startsWith("0x", ignoreCase = true)
        if (hasHexPrefix) {
            val cleanHex = trimmed.removePrefix("#").removePrefix("0x").removePrefix("0X")
            if (cleanHex.length == 6 && cleanHex.all(::isHexDigit)) {
                return "#${cleanHex.uppercase()}"
            }
            return "#000000"
        }
        // Unprefixed pure decimal integers (including 6-digit LibreOffice RGB ints like "123456"
        // or negative COL_AUTO like "-1") must parse as base-10, never silently as hex.
        val asDecimal = trimmed.toLongOrNull()
        if (asDecimal != null) {
            return if (asDecimal >= 0L) {
                String.format("#%06X", (asDecimal and 0xFFFFFFL))
            } else {
                "#000000"
            }
        }
        if (trimmed.length == 6 && trimmed.all(::isHexDigit)) {
            return "#${trimmed.uppercase()}"
        }
        return "#000000"
    }

    private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun JsonElement?.asPrimitiveOrNull(): JsonPrimitive? = this as? JsonPrimitive

    private fun JsonObject.stringOrNull(key: String): String? = this[key].asPrimitiveOrNull()?.contentOrNull

    private fun JsonObject.boolOrNull(key: String): Boolean? {
        val prim = this[key].asPrimitiveOrNull() ?: return null
        prim.booleanOrNull?.let { return it }
        return when (prim.contentOrNull?.trim()?.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }

    private fun JsonObject.intOrNull(key: String): Int? {
        val prim = this[key].asPrimitiveOrNull() ?: return null
        return prim.intOrNull ?: prim.contentOrNull?.trim()?.toIntOrNull()
    }

    private fun JsonObject.doubleOrNull(key: String): Double? {
        val prim = this[key].asPrimitiveOrNull() ?: return null
        return prim.doubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull()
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
                val existingRoot = existing?.rootWidget ?: return existing
                if (existing.dialogId != incoming.dialogId || updatedWidget.id.isEmpty()) {
                    return existing
                }
                val (mergedRoot, replaced) = replaceWidgetById(existingRoot, updatedWidget)
                if (!replaced) return existing
                existing.copy(
                    title = incoming.title ?: existing.title,
                    rootWidget = mergedRoot,
                )
            }
        }
    }

    private fun replaceWidgetById(
        current: JsWidgetNode,
        replacement: JsWidgetNode,
    ): Pair<JsWidgetNode, Boolean> {
        if (current.id.isNotEmpty() && current.id == replacement.id) {
            return replacement to true
        }
        return when (current) {
            is JsWidgetNode.Container -> {
                var replacedAny = false
                val nextChildren = current.children.map { child ->
                    val (nextChild, replaced) = replaceWidgetById(child, replacement)
                    if (replaced) replacedAny = true
                    nextChild
                }
                if (!replacedAny) {
                    current to false
                } else {
                    current.copy(children = nextChildren) to true
                }
            }
            is JsWidgetNode.TabControl -> {
                var replacedAny = false
                val nextTabs = current.tabs.map { page ->
                    val (nextContent, replaced) = replaceWidgetById(page.content, replacement)
                    if (replaced) {
                        replacedAny = true
                        page.copy(content = nextContent)
                    } else {
                        page
                    }
                }
                if (!replacedAny) {
                    current to false
                } else {
                    current.copy(tabs = nextTabs) to true
                }
            }
            else -> current to false
        }
    }
}
