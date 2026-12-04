package com.libreproject.core.data

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads the family name a TrueType/OpenType font (or the first font of a collection) declares in
 * its `name` table. That is the name LibreOffice registers the font under, so it is the name a
 * `.uno:CharFontName` command has to use: the file name often differs ("NanumGothicBold.ttf" is
 * family "NanumGothic").
 */
object FontFamilyNameReader {
    private const val NAME_FAMILY = 1
    private const val NAME_TYPOGRAPHIC_FAMILY = 16
    private const val PLATFORM_UNICODE = 0
    private const val PLATFORM_MAC = 1
    private const val PLATFORM_WINDOWS = 3
    private const val LANGUAGE_EN_US = 0x0409

    fun readFamilyName(bytes: ByteArray): String? = runCatching {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        var fontOffset = 0
        if (bytes.size >= 16 && String(bytes, 0, 4, Charsets.US_ASCII) == "ttcf") {
            fontOffset = buf.getInt(12)
        }
        val numTables = buf.getShort(fontOffset + 4).toInt() and 0xFFFF
        var nameOffset = -1
        for (i in 0 until numTables) {
            val record = fontOffset + 12 + i * 16
            if (String(bytes, record, 4, Charsets.US_ASCII) == "name") {
                nameOffset = buf.getInt(record + 8)
                break
            }
        }
        if (nameOffset < 0) return@runCatching null
        val count = buf.getShort(nameOffset + 2).toInt() and 0xFFFF
        val storage = nameOffset + (buf.getShort(nameOffset + 4).toInt() and 0xFFFF)

        data class Candidate(val nameId: Int, val score: Int, val text: String)
        val candidates = ArrayList<Candidate>()
        for (i in 0 until count) {
            val r = nameOffset + 6 + i * 12
            val platform = buf.getShort(r).toInt() and 0xFFFF
            val language = buf.getShort(r + 4).toInt() and 0xFFFF
            val nameId = buf.getShort(r + 6).toInt() and 0xFFFF
            if (nameId != NAME_FAMILY && nameId != NAME_TYPOGRAPHIC_FAMILY) continue
            val length = buf.getShort(r + 8).toInt() and 0xFFFF
            val start = storage + (buf.getShort(r + 10).toInt() and 0xFFFF)
            if (start < 0 || start + length > bytes.size) continue
            val text = when (platform) {
                PLATFORM_WINDOWS, PLATFORM_UNICODE -> String(bytes, start, length, Charsets.UTF_16BE)
                PLATFORM_MAC -> String(bytes, start, length, Charsets.ISO_8859_1)
                else -> continue
            }.trim().trimEnd('\u0000')
            if (text.isEmpty()) continue
            val score = when {
                platform == PLATFORM_WINDOWS && language == LANGUAGE_EN_US -> 3
                platform == PLATFORM_WINDOWS || platform == PLATFORM_UNICODE -> 2
                else -> 1
            }
            candidates += Candidate(nameId, score, text)
        }
        // The typographic family groups all weights under one name; plain family is the fallback.
        candidates.sortedWith(compareByDescending<Candidate> { it.nameId == NAME_TYPOGRAPHIC_FAMILY }.thenByDescending { it.score })
            .firstOrNull()?.text
    }.getOrNull()
}
