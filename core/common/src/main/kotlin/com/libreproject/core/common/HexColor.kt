package com.libreproject.core.common

/** Pure Kotlin `#RRGGBB` / 24-bit RGB hex formatting and parsing utilities. */
object HexColor {

    fun parseRgbLong(hex: String, defaultRgb: Long = 0x000000L): Long {
        val clean = hex.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
        return clean.toLongOrNull(16)?.and(0xFFFFFFL) ?: (defaultRgb and 0xFFFFFFL)
    }

    fun toOpaqueArgbInt(hex: String, defaultRgb: Long = 0x000000L): Int =
        (0xFF000000L or parseRgbLong(hex, defaultRgb)).toInt()

    fun formatRgbHex(rgb: Long): String =
        String.format("#%06X", rgb and 0xFFFFFFL)
}
