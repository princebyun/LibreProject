package com.libreproject.core.data

import java.io.File
import java.io.RandomAccessFile

/**
 * Reads the family names a TrueType/OpenType font, or every font of a collection, declares in its
 * `name` table. That is the name LibreOffice registers the font under, so it is the name a
 * `.uno:CharFontName` command has to use: the file name often differs ("NanumGothicBold.ttf" is
 * family "NanumGothic").
 *
 * Only the table directory and the `name` table are read: a Korean font is often tens of MiB.
 */
object FontFamilyNameReader {
    private const val NAME_FAMILY = 1
    private const val NAME_TYPOGRAPHIC_FAMILY = 16
    private const val PLATFORM_UNICODE = 0
    private const val PLATFORM_MAC = 1
    private const val PLATFORM_WINDOWS = 3
    private const val LANGUAGE_EN_US = 0x0409

    /** Far beyond real collections; keeps a damaged header from causing endless reads. */
    private const val MAX_COLLECTION_FONTS = 256

    /** 65,535 records and 64 KiB offsets cannot reach further than this. */
    private const val MAX_NAME_TABLE_BYTES = 1024 * 1024

    /** One family per font in [file], without repeats; empty when it is not a readable font. */
    fun readFamilyNames(file: File): List<String> = runCatching {
        RandomAccessFile(file, "r").use { font ->
            fontOffsets(font).mapNotNull { offset -> runCatching { familyNameAt(font, offset) }.getOrNull() }.distinct()
        }
    }.getOrDefault(emptyList())

    private fun fontOffsets(font: RandomAccessFile): List<Long> {
        if (font.readTag(0) != "ttcf") return listOf(0L)
        font.seek(8)
        val count = font.readInt().coerceIn(0, MAX_COLLECTION_FONTS)
        return List(count) { font.readUnsignedInt() }
    }

    private fun familyNameAt(font: RandomAccessFile, fontOffset: Long): String? {
        font.seek(fontOffset + 4)
        val tableCount = font.readUnsignedShort()
        for (i in 0 until tableCount) {
            val record = fontOffset + 12 + i * 16L
            if (font.readTag(record) != "name") continue
            font.seek(record + 8)
            val offset = font.readUnsignedInt()
            val length = minOf(font.readUnsignedInt(), font.length() - offset, MAX_NAME_TABLE_BYTES.toLong())
            if (length <= 0) return null
            font.seek(offset)
            return bestFamilyName(ByteArray(length.toInt()).also(font::readFully))
        }
        return null
    }

    private fun bestFamilyName(table: ByteArray): String? {
        fun short(at: Int) = ((table[at].toInt() and 0xFF) shl 8) or (table[at + 1].toInt() and 0xFF)

        class Candidate(val nameId: Int, val score: Int, val text: String)
        val candidates = ArrayList<Candidate>()
        val storage = short(4)
        for (i in 0 until short(2)) {
            val r = 6 + i * 12
            if (r + 12 > table.size) break
            val platform = short(r)
            val nameId = short(r + 6)
            if (nameId != NAME_FAMILY && nameId != NAME_TYPOGRAPHIC_FAMILY) continue
            val length = short(r + 8)
            val start = storage + short(r + 10)
            if (start + length > table.size) continue
            val text = when (platform) {
                PLATFORM_WINDOWS, PLATFORM_UNICODE -> String(table, start, length, Charsets.UTF_16BE)
                PLATFORM_MAC -> String(table, start, length, Charsets.ISO_8859_1)
                else -> continue
            }.trim().trimEnd('\u0000')
            if (text.isEmpty()) continue
            val score = when {
                platform == PLATFORM_WINDOWS && short(r + 4) == LANGUAGE_EN_US -> 3
                platform == PLATFORM_WINDOWS || platform == PLATFORM_UNICODE -> 2
                else -> 1
            }
            candidates += Candidate(nameId, score, text)
        }
        // The typographic family groups all weights under one name; plain family is the fallback.
        return candidates.sortedWith(
            compareByDescending<Candidate> { it.nameId == NAME_TYPOGRAPHIC_FAMILY }.thenByDescending { it.score },
        ).firstOrNull()?.text
    }

    private fun RandomAccessFile.readTag(at: Long): String {
        seek(at)
        return String(ByteArray(4).also(::readFully), Charsets.US_ASCII)
    }

    private fun RandomAccessFile.readUnsignedInt(): Long = readInt().toLong() and 0xFFFFFFFFL
}
