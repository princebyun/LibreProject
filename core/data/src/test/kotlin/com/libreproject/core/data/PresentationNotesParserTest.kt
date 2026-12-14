package com.libreproject.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PresentationNotesParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun read_extractsOdpSpeakerNotesAndIgnoresSlideThumbnailFrames() {
        val odpFile = tempFolder.newFile("deck.odp")
        val contentXml = """
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body>
                <office:presentation>
                  <draw:page draw:name="Slide 1">
                    <draw:frame><draw:text-box><text:p>Visible Title</text:p></draw:text-box></draw:frame>
                    <presentation:notes>
                      <draw:frame presentation:class="page"><draw:text-box><text:p>Thumbnail</text:p></draw:text-box></draw:frame>
                      <draw:frame presentation:class="notes">
                        <draw:text-box>
                          <text:p>Open with Q4 metrics.</text:p>
                          <text:p>Pause for questions.</text:p>
                        </draw:text-box>
                      </draw:frame>
                    </presentation:notes>
                  </draw:page>
                  <draw:page draw:name="Slide 2">
                    <draw:frame><draw:text-box><text:p>No notes here</text:p></draw:text-box></draw:frame>
                  </draw:page>
                  <draw:page draw:name="Slide 3">
                    <presentation:notes>
                      <draw:frame presentation:class="notes">
                        <draw:text-box><text:p>Wrap up with timeline.</text:p></draw:text-box>
                      </draw:frame>
                    </presentation:notes>
                  </draw:page>
                </office:presentation>
              </office:body>
            </office:document-content>
        """.trimIndent()

        ZipOutputStream(odpFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.presentation".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.xml"))
            zip.write(contentXml.toByteArray())
            zip.closeEntry()
        }

        val notes = PresentationNotesParser.read(odpFile)
        assertEquals(2, notes.size)
        assertEquals("Open with Q4 metrics.\nPause for questions.", notes[0])
        assertEquals(null, notes[1])
        assertEquals("Wrap up with timeline.", notes[2])
    }

    @Test
    fun read_extractsPptxSpeakerNotesAndSkipsSlideNumberPlaceholders() {
        val pptxFile = tempFolder.newFile("deck.pptx")
        val relsXml = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1"
                Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide"
                Target="../notesSlides/notesSlide1.xml"/>
            </Relationships>
        """.trimIndent()
        val notesXml = """
            <p:notes xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                     xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="sldNum"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:t>1</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr>
                    <p:txBody>
                      <a:p><a:r><a:t>Highlight mobile </a:t></a:r><a:r><a:t>LOK performance</a:t></a:r></a:p>
                    </p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
            </p:notes>
        """.trimIndent()

        ZipOutputStream(pptxFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("ppt/slides/_rels/slide1.xml.rels"))
            zip.write(relsXml.toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("ppt/notesSlides/notesSlide1.xml"))
            zip.write(notesXml.toByteArray())
            zip.closeEntry()
        }

        val notes = PresentationNotesParser.read(pptxFile)
        assertEquals(mapOf(0 to "Highlight mobile LOK performance"), notes)
        assertTrue(PresentationNotesParser.read(tempFolder.newFile("plain.txt").apply { writeText("hello") }).isEmpty())
    }
}
