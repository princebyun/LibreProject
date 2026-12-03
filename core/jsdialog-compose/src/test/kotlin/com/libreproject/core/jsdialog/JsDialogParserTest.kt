package com.libreproject.core.jsdialog

import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsWidgetNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsDialogParserTest {

    @Test
    fun parseModalDialog_mapsNestedWidgetsCorrectly() {
        val raw = """
            {
              "id": "105",
              "jsontype": "dialog",
              "title": "Page Style",
              "type": "container",
              "vertical": true,
              "children": [
                { "id": "chk_landscape", "type": "checkbox", "text": "Landscape", "checked": true },
                { "id": "spin_margin", "type": "spinfield", "value": 20.0, "min": 0.0, "max": 100.0, "unit": "mm" },
                { "id": "btn_ok", "type": "okbutton", "text": "OK" }
              ]
            }
        """.trimIndent()

        val payload = JsDialogParser.parse(raw).getOrThrow()
        assertEquals("105", payload.dialogId)
        assertEquals(JsDialogKind.MODAL_DIALOG, payload.kind)
        assertEquals(JsDialogActionType.FULL_UPDATE, payload.actionType)

        val container = payload.rootWidget as JsWidgetNode.Container
        assertEquals(3, container.children.size)
        val checkbox = container.children[0] as JsWidgetNode.CheckOrSwitch
        assertTrue(checkbox.checked)
        val spin = container.children[1] as JsWidgetNode.SpinField
        assertEquals("mm", spin.unit)
    }

    @Test
    fun parseCloseAction_returnsNullRootWidget() {
        val payload = JsDialogParser.parse("""{"id":"105","action":"close"}""").getOrThrow()
        assertEquals(JsDialogActionType.CLOSE, payload.actionType)
        assertNull(payload.rootWidget)
    }

    @Test
    fun parseMalformedJson_returnsFailureSafely() {
        assertTrue(JsDialogParser.parse("{not valid json").isFailure)
    }

    @Test
    fun mergeUpdate_updatesNestedColorPickerWithoutLosingDialogStructure() {
        val base = JsDialogParser.parse(
            """
            {
              "id": "55",
              "jsontype": "sidebar",
              "title": "Properties",
              "type": "container",
              "children": [
                { "id": "clr", "type": "colorlistbox", "text": "Text Color", "color": "#000000" },
                { "id": "sw", "type": "switch", "text": "Auto", "checked": false }
              ]
            }
            """.trimIndent(),
        ).getOrThrow()

        val delta = JsDialogParser.parse(
            """
            {
              "id": "55",
              "action": "update",
              "control": { "id": "clr", "type": "colorlistbox", "text": "Text Color", "color": "#1565C0" }
            }
            """.trimIndent(),
        ).getOrThrow()

        val merged = JsDialogParser.mergeUpdate(base, delta)!!
        assertEquals(JsDialogKind.SIDEBAR_DECK, merged.kind)
        val container = merged.rootWidget as JsWidgetNode.Container
        assertEquals("#1565C0", (container.children[0] as JsWidgetNode.ColorPicker).selectedColorHex)
        assertEquals(JsWidgetNode.CheckStyle.SWITCH, (container.children[1] as JsWidgetNode.CheckOrSwitch).style)
    }
}
