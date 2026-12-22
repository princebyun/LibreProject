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
    fun detect_importsOnlyColumnsAsTextWhoseValuesWouldLoseCharacters() {
        val csv = "이름,전화,우편번호,금액,카드,국제,증감,비율,메모\r\n" +
            "김,01012345678,06236,\"1,200\",1234567890123456,+821012345678,+5,0.5,010-1234-5678\r\n" +
            "이,01098765432,48058,0,9876543210987654,+14155550123,-3,0.30000000000000004,10.0.0.1\r\n"
        for (bytes in listOf(csv.toByteArray(), csv.toByteArray(cp949), utf8Bom + csv.toByteArray())) {
            val format = DelimitedTextFormat.detect(file("contacts.csv", bytes))!!
            assertEquals(listOf(1, 2, 4, 5), format.textColumns)
            assertEquals("2/2/3/2/5/2/6/2", format.loadOptions().split(',')[4])
        }
        val utf16 = Encoding.UTF_16LE.bom + csv.toByteArray(Charsets.UTF_16LE)
        assertEquals(listOf(1, 2, 4, 5), DelimitedTextFormat.detect(file("u16.csv", utf16))!!.textColumns)
    }

    @Test
    fun detect_findsAPaddedNumberAnywhereInALargeFile() {
        val rows = "100,200\n".repeat(50_000)
        assertEquals(listOf(1), DelimitedTextFormat.detect(file("big.csv", (rows + "1,007").toByteArray()))!!.textColumns)
        // Directly after the BOM, without a header row.
        assertEquals(listOf(0), DelimitedTextFormat.detect(file("bom.csv", utf8Bom + "010,1\n".toByteArray()))!!.textColumns)
    }

    @Test
    fun textColumns_followTheEnginesFieldAndNumberRules() {
        fun columns(text: String, separator: Char = ',') = NumberLikeTextColumns.find(text.reader(), separator)

        // Separators and line breaks inside quotes do not start a new column.
        assertEquals(listOf(1), columns("\"a,b\nc\",007,1"))
        assertEquals(listOf(1), columns("\"5\"\" 자\", \"007\",1"))
        assertEquals(listOf(1), columns("5\" 자,007,1"))
        assertEquals(listOf(0), columns(" 007 ,1"))
        assertEquals(listOf(0), columns("00.5,1"))
        assertEquals(listOf(0), columns("0,123;1", separator = ';'))
        assertEquals(listOf(0), columns("\"1,234,567,890,123,456\",1"))
        assertEquals(listOf(0, 2), columns("1,1,1\r1,1,00\r01,1,1"))

        assertEquals(emptyList<Int>(), columns("0,0.05,-0.5,.5,100,123456789012345,007a,0 1,2026-01-02,00:30,\"0\"\"1\""))
        assertEquals(emptyList<Int>(), columns(""))
    }

    @Test
    fun applyTo_leavesPlainFilesUntouchedEvenWithTextColumns() {
        val saved = file("plain.csv", "010,1\n".toByteArray()).apply { setLastModified(1_000_000L) }
        DelimitedTextFormat(textColumns = listOf(0)).applyTo(saved)
        assertEquals(1_000_000L, saved.lastModified())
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
