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
    ) : JsWidgetNode

    data class ComboOrList(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val entries: List<String>,
        val selectedIndex: Int,
    ) : JsWidgetNode

    data class TreeList(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val headers: List<String>,
        val rows: List<TreeRow>,
    ) : JsWidgetNode

    enum class Orientation { HORIZONTAL, VERTICAL, GRID }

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
    )
}
