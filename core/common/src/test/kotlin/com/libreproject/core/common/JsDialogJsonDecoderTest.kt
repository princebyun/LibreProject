package com.libreproject.core.common

import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsWidgetNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsDialogJsonDecoderTest {

    @Test
    fun parseFullWidgetSchema_decodesTabsTreeColorPickerSpinComboRadioAndExpander() {
        val raw = """
            {
              "id": "204",
              "jsontype": "dialog",
              "title": "Paragraph Style",
              "type": "container",
              "vertical": true,
              "children": [
                {
                  "id": "tabcontrol",
                  "type": "tabcontrol",
                  "selected": "tab_indents",
                  "tabs": [
                    { "id": "tab_indents", "text": "Indents & Spacing" },
                    { "id": "tab_font", "text": "Font Effects" }
                  ],
                  "children": [
                    {
                      "id": "tab_indents",
                      "type": "expander",
                      "text": "Indent",
                      "expanded": true,
                      "children": [
                        { "id": "spin_before", "type": "metricfield", "value": 12.5, "min": 0.0, "max": 200.0, "step": 0.5, "unit": "pt" },
                        { "id": "radio_left", "type": "radiobutton", "text": "Left", "checked": true },
                        { "id": "combo_line", "type": "combobox", "text": "Line Spacing", "entries": ["Single", "1.5 lines", "Double"], "selected": 1 }
                      ]
                    },
                    {
                      "id": "tab_font",
                      "type": "container",
                      "children": [
                        { "id": "color_font", "type": "colorlistbox", "text": "Font Color", "color": "1398784" },
                        {
                          "id": "tree_styles",
                          "type": "treeview",
                          "headers": [{ "text": "Style" }],
                          "entries": [
                            {
                              "row": "0",
                              "columns": [{ "text": "Heading" }],
                              "selected": false,
                              "children": [
                                { "row": "1", "columns": [{ "text": "Heading 1" }], "selected": true }
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  ]
                },
                { "id": "ok", "type": "okbutton", "text": "OK" }
              ]
            }
        """.trimIndent()

        val payload = JsDialogJsonDecoder.parse(raw).getOrThrow()
        assertEquals("204", payload.dialogId)
        assertEquals(JsDialogKind.MODAL_DIALOG, payload.kind)
        assertEquals(JsDialogActionType.FULL_UPDATE, payload.actionType)

        val root = payload.rootWidget as JsWidgetNode.Container
        val tabs = root.children[0] as JsWidgetNode.TabControl
        assertEquals("tab_indents", tabs.selectedTabId)
        assertEquals(2, tabs.tabs.size)

        val expander = tabs.tabs[0].content as JsWidgetNode.Container
        assertTrue(expander.collapsible)
        assertEquals("Indent", expander.title)
        val spin = expander.children[0] as JsWidgetNode.SpinField
        assertEquals(12.5, spin.value, 0.001)
        assertEquals("pt", spin.unit)
        val radio = expander.children[1] as JsWidgetNode.CheckOrSwitch
        assertEquals(JsWidgetNode.CheckStyle.RADIO, radio.style)
        val combo = expander.children[2] as JsWidgetNode.ComboOrList
        assertEquals(1, combo.selectedIndex)
        assertEquals("1.5 lines", combo.entries[1])

        val fontContainer = tabs.tabs[1].content as JsWidgetNode.Container
        val colorPicker = fontContainer.children[0] as JsWidgetNode.ColorPicker
        assertEquals("#155800", colorPicker.selectedColorHex)
        val tree = fontContainer.children[1] as JsWidgetNode.TreeList
        assertEquals(1, tree.rows.size)
        assertEquals("Heading 1", tree.rows[0].children[0].columns[0])
        assertTrue(tree.rows[0].children[0].selected)

        val okBtn = root.children[1] as JsWidgetNode.ActionButton
        assertEquals(JsWidgetNode.ButtonRole.PRIMARY_OK, okBtn.role)
    }

    @Test
    fun treeMerger_appliesPartialControlUpdateInsideNestedTabAndHandlesClose() {
        val full = JsDialogJsonDecoder.parse(
            """
            {
              "id": "99",
              "title": "Table Properties",
              "type": "container",
              "children": [
                {
                  "id": "tabs",
                  "type": "tabcontrol",
                  "selected": "t1",
                  "tabs": [{ "id": "t1", "text": "Borders" }],
                  "children": [
                    {
                      "id": "t1",
                      "type": "container",
                      "children": [
                        { "id": "spin_width", "type": "spinfield", "value": 1.0, "unit": "pt" },
                        { "id": "chk_shadow", "type": "checkbox", "text": "Shadow", "checked": false }
                      ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        ).getOrThrow()

        val partial = JsDialogJsonDecoder.parse(
            """
            {
              "id": "99",
              "action": "update",
              "control": { "id": "spin_width", "type": "spinfield", "value": 2.5, "unit": "pt" }
            }
            """.trimIndent(),
        ).getOrThrow()
        assertEquals(JsDialogActionType.PARTIAL_CONTROL_UPDATE, partial.actionType)

        val merged = JsDialogTreeMerger.applyUpdate(full, partial)!!
        assertEquals("Table Properties", merged.title)
        val root = merged.rootWidget as JsWidgetNode.Container
        val tabContent = (root.children[0] as JsWidgetNode.TabControl).tabs[0].content as JsWidgetNode.Container
        val updatedSpin = tabContent.children[0] as JsWidgetNode.SpinField
        val preservedCheckbox = tabContent.children[1] as JsWidgetNode.CheckOrSwitch
        assertEquals(2.5, updatedSpin.value, 0.001)
        assertFalse(preservedCheckbox.checked)

        val close = JsDialogJsonDecoder.parse("""{"id":"99","action":"close"}""").getOrThrow()
        assertNull(JsDialogTreeMerger.applyUpdate(merged, close))
    }

    @Test
    fun parseMalformedJson_returnsFailureSafely() {
        assertTrue(JsDialogJsonDecoder.parse("{not valid json").isFailure)
    }

    @Test
    fun treeMerger_updatesSidebarColorPickerWithoutLosingSiblingSwitch() {
        val base = JsDialogJsonDecoder.parse(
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

        val delta = JsDialogJsonDecoder.parse(
            """
            {
              "id": "55",
              "action": "update",
              "control": { "id": "clr", "type": "colorlistbox", "text": "Text Color", "color": "#1565C0" }
            }
            """.trimIndent(),
        ).getOrThrow()

        val merged = JsDialogTreeMerger.applyUpdate(base, delta)!!
        assertEquals(JsDialogKind.SIDEBAR_DECK, merged.kind)
        val container = merged.rootWidget as JsWidgetNode.Container
        assertEquals("#1565C0", (container.children[0] as JsWidgetNode.ColorPicker).selectedColorHex)
        assertEquals(JsWidgetNode.CheckStyle.SWITCH, (container.children[1] as JsWidgetNode.CheckOrSwitch).style)
    }
}
