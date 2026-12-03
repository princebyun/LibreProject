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
}
