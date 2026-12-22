package com.libreproject.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OdfFormulaParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun formula(contentXml: String): File = tempFolder.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("content.xml"))
            zip.write(contentXml.toByteArray())
            zip.closeEntry()
        }
    }

    @Test
    fun read_returnsTheStarMathAnnotation() {
        assertEquals(
            "{a} over {b} <> \"x & y\"",
            OdfFormulaParser.read(
                formula(
                    """<math xmlns="http://www.w3.org/1998/Math/MathML" display="block"><semantics><mrow/>""" +
                        """<annotation encoding="StarMath 5.0">{a} over {b} &lt;&gt; "x &amp; y"</annotation></semantics></math>""",
                ),
            ),
        )
    }

    @Test
    fun read_acceptsPrefixedNamesAndTheDoctypeOfOlderFiles() {
        assertEquals(
            "a + b",
            OdfFormulaParser.read(
                formula(
                    """<!DOCTYPE math:math PUBLIC "-//OpenOffice.org//DTD Modified W3C MathML 1.01//EN" "math.dtd">""" +
                        """<math:math><math:annotation math:encoding="StarMath 5.0">a + b</math:annotation></math:math>""",
                ),
            ),
        )
    }

    @Test
    fun read_isNullWithoutStarMathMarkup() {
        assertNull(OdfFormulaParser.read(formula("<math><mi>x</mi></math>")))
        assertNull(OdfFormulaParser.read(tempFolder.newFile().apply { writeText("not a zip") }))
        assertNull(OdfFormulaParser.read(File(tempFolder.root, "missing.odf")))
    }
}
