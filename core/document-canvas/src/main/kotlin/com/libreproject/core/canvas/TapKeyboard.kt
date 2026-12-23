package com.libreproject.core.canvas

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect

/**
 * Whether a tap or click opens the soft keyboard. In Calc the first tap on a cell only selects it, as
 * the keyboard would hide half the sheet; a tap on the selected cell opens it. A keyboard that is open
 * stays, so values can be typed one after another. [overlay] is the state before the tap.
 */
internal fun tapOpensKeyboard(
    family: DocumentFamily,
    overlay: SelectionOverlayState,
    isKeyboardOpen: Boolean,
    xTwip: Twip,
    yTwip: Twip,
): Boolean = when {
    family != DocumentFamily.CALC || isKeyboardOpen || overlay.isCaretVisible -> true
    overlay.graphicSelection != null -> false
    else -> overlay.cellCursor?.bounds?.containsPoint(xTwip, yTwip) == true
}

/** The right and bottom edge belong to the next cell. */
internal fun TwipRect.containsPoint(xTwip: Twip, yTwip: Twip): Boolean =
    xTwip.value in x.value until right.value && yTwip.value in y.value until bottom.value
