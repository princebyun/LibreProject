package com.libreproject.core.lok

import com.libreproject.core.lok.DelimitedTextFormat.Encoding
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset

class DelimitedTextFormatTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cp949: Charset = Charset.forName("windows-949")
    private val utf8Bom = Encoding.UTF_8.bom

    private fun file(name: String, bytes: ByteArray): File = File(tempFolder.root, name).apply { writeBytes(bytes) }

    @Test
    fun detect_recognizesEncodingInBomUtf8Cp949Order() {
        val text = "이름,금액\n서울,1\n"
        fun encodingOf(bytes: ByteArray) = DelimitedTextFormat.detect(file("a.csv", bytes))!!.let { it.encoding to it.hasBom }

        assertEquals(Encoding.UTF_8 to false, encodingOf(text.toByteArray()))
        assertEquals(Encoding.UTF_8 to true, encodingOf(utf8Bom + text.toByteArray()))
        assertEquals(Encoding.UTF_16LE to true, encodingOf(Encoding.UTF_16LE.bom + text.toByteArray(Charsets.UTF_16LE)))
        assertEquals(Encoding.UTF_16BE to true, encodingOf(Encoding.UTF_16BE.bom + text.toByteArray(Charsets.UTF_16BE)))
        assertEquals(Encoding.WINDOWS_949 to false, encodingOf(text.toByteArray(cp949)))
        assertEquals(Encoding.WINDOWS_1252 to false, encodingOf("caf\u00e9,1\n".toByteArray(Charsets.ISO_8859_1)))
        assertEquals(Encoding.UTF_8 to false, encodingOf(ByteArray(0)))
    }

    @Test
    fun detect_looksAtTheWholeFileForTheEncoding() {
        val longAscii = "a,b\n".repeat(50_000)
        assertEquals(Encoding.WINDOWS_949, DelimitedTextFormat.detect(file("late.csv", (longAscii + "서울,1\n").toByteArray(cp949)))!!.encoding)
    }

    @Test
    fun detect_findsTheSeparatorOutsideQuotes() {
        fun separatorOf(name: String, text: String) = DelimitedTextFormat.detect(file(name, text.toByteArray()))!!.separator

        assertEquals(',', separatorOf("a.csv", "a,b\n1,2\n"))
        assertEquals(';', separatorOf("b.csv", "a;b\n1,5;2,5\n3;4\n"))
        assertEquals(';', separatorOf("c.csv", "\"x,y,z\";1\n\"p,q,r\";2\n"))
        assertEquals('\t', separatorOf("d.csv", "a\tb\n1\t2\n"))
        assertEquals('|', separatorOf("e.csv", "a|b"))
        assertEquals(',', separatorOf("f.csv", "single\ncolumn\n"))
        assertEquals('\t', separatorOf("g.tsv", "a,b\n1,2\n"))
        assertNull(DelimitedTextFormat.detect(file("h.txt", "a,b".toByteArray())))
    }

    @Test
    fun loadOptions_followTheEnginesTokenOrderAndSuppressTheDialog() {
        assertEquals(
            "9,34,62,1,,0,false,false,true,false,false,0,false,false,false,Batch=true",
            DelimitedTextFormat(separator = '\t', encoding = Encoding.WINDOWS_949).loadOptions(),
        )
        assertEquals("76", DelimitedTextFormat().loadOptions().split(',')[2])
        assertEquals("65535", DelimitedTextFormat(encoding = Encoding.UTF_16LE).loadOptions().split(',')[2])
        assertEquals("true", DelimitedTextFormat(hasBom = true).loadOptions().split(',')[13])
    }

    @Test
    fun applyTo_restoresSeparatorEncodingAndLineEnds() {
        val saved = file("s.csv", "\"서울, 종로\",1;2\n\"그는 \"\"예\"\"라고\n했다\",3\n".toByteArray())
        DelimitedTextFormat(separator = ';', encoding = Encoding.WINDOWS_949, usesCrLf = true).applyTo(saved)
        // The line break inside the quoted cell is content, not a record end.
        assertEquals("\"서울, 종로\";\"1;2\"\r\n\"그는 \"\"예\"\"라고\n했다\";3\r\n", saved.readBytes().toString(cp949))
    }

    @Test
    fun applyTo_writesTheBomBack() {
        val saved = file("bom.csv", "가,1\n".toByteArray())
        DelimitedTextFormat(hasBom = true).applyTo(saved)
        assertArrayEquals(utf8Bom + "가,1\n".toByteArray(), saved.readBytes())

        val utf16 = file("u16.csv", "가,1\n".toByteArray())
        DelimitedTextFormat(encoding = Encoding.UTF_16LE, hasBom = true).applyTo(utf16)
        assertArrayEquals(Encoding.UTF_16LE.bom + "가,1\n".toByteArray(Charsets.UTF_16LE), utf16.readBytes())
    }

    @Test
    fun applyTo_switchesToUtf8InsteadOfLosingCharacters() {
        val saved = file("emoji.csv", "서울 \uD83D\uDE00,1\n".toByteArray())
        DelimitedTextFormat(separator = ';', encoding = Encoding.WINDOWS_949).applyTo(saved)
        assertArrayEquals(utf8Bom + "서울 \uD83D\uDE00;1\n".toByteArray(), saved.readBytes())
        assertEquals(listOf("emoji.csv"), tempFolder.root.list()!!.toList())
    }
}
