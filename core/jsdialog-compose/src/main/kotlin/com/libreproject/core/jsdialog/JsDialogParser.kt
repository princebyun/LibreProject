package com.libreproject.core.jsdialog

import com.libreproject.core.common.JsDialogJsonDecoder
import com.libreproject.core.common.JsDialogTreeMerger
import com.libreproject.core.model.JsDialogPayload

/**
 * Public entry point in `:core:jsdialog-compose` for parsing and incrementally merging
 * LibreOffice `LOK_CALLBACK_JSDIALOG` JSON payloads.
 */
object JsDialogParser {

    fun parse(rawJson: String): Result<JsDialogPayload> = JsDialogJsonDecoder.parse(rawJson)

    fun mergeUpdate(existing: JsDialogPayload?, incoming: JsDialogPayload): JsDialogPayload? =
        JsDialogTreeMerger.applyUpdate(existing, incoming)
}
