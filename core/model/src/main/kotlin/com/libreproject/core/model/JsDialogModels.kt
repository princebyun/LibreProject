package com.libreproject.core.model

enum class JsDialogKind {
    MODAL_DIALOG,
    SIDEBAR_DECK,
    NOTEBOOKBAR,
    POPUP,
}

enum class JsDialogActionType {
    FULL_UPDATE,
    PARTIAL_CONTROL_UPDATE,
    CLOSE,
}

data class JsDialogPayload(
    val dialogId: String,
    val kind: JsDialogKind,
    val title: String?,
    val actionType: JsDialogActionType,
    val rootWidget: JsWidgetNode?,
)

sealed interface JsWidgetNode {
    val id: String
    val enabled: Boolean
    val visible: Boolean

    data class Container(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val orientation: Orientation,
        val children: List<JsWidgetNode>,
        val title: String? = null,
        val collapsible: Boolean = false,
        val expanded: Boolean = true,
        val columns: Int = 2,
    ) : JsWidgetNode

    data class TabControl(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val selectedTabId: String,
        val tabs: List<TabPage>,
    ) : JsWidgetNode

    data class ActionButton(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val label: String,
        val unoCommand: String?,
        val role: ButtonRole = ButtonRole.STANDARD,
    ) : JsWidgetNode

    data class FixedText(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val text: String,
    ) : JsWidgetNode

    data class EditInput(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val text: String,
        val placeholder: String?,
        val multiline: Boolean = false,
    ) : JsWidgetNode

    data class SpinField(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val value: Double,
        val min: Double,
        val max: Double,
        val step: Double,
        val unit: String?,
    ) : JsWidgetNode

    data class CheckOrSwitch(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val label: String,
        val checked: Boolean,
        val style: CheckStyle = CheckStyle.CHECKBOX,
    ) : JsWidgetNode

    data class ComboOrList(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val entries: List<String>,
        val selectedIndex: Int,
        val label: String? = null,
    ) : JsWidgetNode

    data class TreeList(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val headers: List<String>,
        val rows: List<TreeRow>,
    ) : JsWidgetNode

    data class ColorPicker(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val label: String,
        val selectedColorHex: String,
        val paletteHexColors: List<String> = DEFAULT_COLOR_PALETTE,
    ) : JsWidgetNode

    enum class Orientation { HORIZONTAL, VERTICAL, GRID }
    enum class CheckStyle { CHECKBOX, RADIO, SWITCH }
    enum class ButtonRole { STANDARD, PRIMARY_OK, CANCEL }

    data class TabPage(
        val id: String,
        val title: String,
        val content: JsWidgetNode,
    )

    data class TreeRow(
        val rowId: String,
        val columns: List<String>,
        val selected: Boolean,
        val children: List<TreeRow>,
        val expanded: Boolean = true,
    )

    companion object {
        val DEFAULT_COLOR_PALETTE: List<String> = listOf(
            "#000000", "#424242", "#757575", "#BDBDBD", "#FFFFFF",
            "#C62828", "#EF6C00", "#F9A825", "#2E7D32", "#00838F",
            "#1565C0", "#283593", "#6A1B9A", "#AD1457", "#4E342E",
        )
    }
}
