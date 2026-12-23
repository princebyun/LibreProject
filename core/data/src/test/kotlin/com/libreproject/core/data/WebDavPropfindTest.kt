package com.libreproject.core.data

import com.libreproject.core.model.DocumentFamily
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xml.sax.SAXException
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.UnknownServiceException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class WebDavPropfindTest {

    private fun response(href: String, properties: String = "", isFolder: Boolean = false) = """
        <d:response><d:href>$href</d:href>
          <d:propstat><d:prop><d:resourcetype>${if (isFolder) "<d:collection/>" else ""}</d:resourcetype>$properties</d:prop>
            <d:status>HTTP/1.1 200 OK</d:status></d:propstat>
          <d:propstat><d:prop><d:getcontentlength>999</d:getcontentlength></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>
        </d:response>"""

    private fun multistatus(vararg responses: String) =
        """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">${responses.joinToString("")}</d:multistatus>""".toByteArray()

    @Test
    fun parse_listsWhatIsDirectlyInTheFolder_foldersFirst() {
        val folder = "https://cloud.example.com/remote.php/dav/files/kim/%EB%AC%B8%EC%84%9C"
        val entries = WebDavPropfind.parse(
            folder,
            multistatus(
                response("/remote.php/dav/files/kim/%EB%AC%B8%EC%84%9C/", isFolder = true),
                response(
                    "/remote.php/dav/files/kim/%EB%AC%B8%EC%84%9C/b%20%231.docx",
                    "<d:getcontentlength>42</d:getcontentlength><d:getetag>&quot;abc&quot;</d:getetag>" +
                        "<d:getlastmodified>Mon, 21 Dec 2026 10:00:00 GMT</d:getlastmodified>",
                ),
                response("https://cloud.example.com/remote.php/dav/files/kim/%eb%ac%b8%ec%84%9c/A+B.zip"),
                response("/remote.php/dav/files/kim/%EB%AC%B8%EC%84%9C/z/", isFolder = true),
                response("/remote.php/dav/files/kim/%EB%AC%B8%EC%84%9C/z/deeper.odt"),
            ),
        )
        assertEquals(listOf("z", "A+B.zip", "b #1.docx"), entries.map { it.name })
        val (z, zip, docx) = entries
        assertTrue(z.isFolder)
        assertNull(z.family)
        assertNull("not something the app opens", zip.family)
        assertNull("a property the server does not know", zip.sizeBytes)
        assertEquals("$folder/b%20%231.docx", docx.url)
        assertEquals(42L, docx.sizeBytes)
        assertEquals("\"abc\"", docx.etag)
        assertEquals(1_797_847_200_000L, docx.lastModifiedMillis)
        assertEquals(DocumentFamily.WRITER, docx.family)
    }

    @Test
    fun parse_neverLeavesTheFolderThatWasAsked() {
        val folder = "https://cloud.example.com/dav/Docs"
        // The server knows the folder by another path, on another host.
        val behindProxy = WebDavPropfind.parse(
            folder,
            multistatus(
                response("http://internal:8080/files/", isFolder = true),
                response("http://internal:8080/files/a.odt"),
                response("http://internal:8080/files/%2E%2E"),
                response("http://internal:8080/files/x%2Fy.odt"),
            ),
        )
        assertEquals(listOf("https://cloud.example.com/dav/Docs/a.odt"), behindProxy.map { it.url })
        assertTrue(WebDavPropfind.parse(folder, multistatus(response("/dav/Docs/", isFolder = true))).isEmpty())
        assertTrue(WebDavPropfind.parse(folder, multistatus()).isEmpty())
        assertThrows(SAXException::class.java) {
            WebDavPropfind.parse(folder, """<!DOCTYPE x [<!ENTITY a "b">]><x>&a;</x>""".toByteArray())
        }
    }

    @Test
    fun readResponse_understandsEveryWayABodyIsSent() {
        fun read(text: String) = WebDavPropfind.readResponse(text.replace("\n", "\r\n").byteInputStream())
        val head = "HTTP/1.1 207 Multi-Status\n"
        assertArrayEquals("hello".toByteArray(), read("${head}Content-Length: 5\n\nhelloXX").second)
        assertArrayEquals("hello".toByteArray(), read("${head}\nhello").second)
        val chunked = read("HTTP/1.1 100 Continue\n\n${head}Transfer-Encoding: chunked\n\n3;x=1\nhel\n2\nlo\n0\n\n")
        assertArrayEquals("hello".toByteArray(), chunked.second)
        assertEquals(404, read("HTTP/1.1 404 Not Found\nContent-Length: 100\n\n").first)

        assertThrows(EOFException::class.java) { read("${head}Content-Length: 50\n\nhello") }
        assertThrows(EOFException::class.java) { read("${head}Transfer-Encoding: chunked\n\n5\nhello\n") }
        assertThrows(IOException::class.java) { read("${head}Content-Length: 999999999\n\n") }
        assertThrows(IOException::class.java) { read("SSH-2.0-OpenSSH\n") }
    }

    @Test
    fun send_asksForOneLevel_andRefusesPlainHttp() {
        val answer = multistatus(response("/a%20b/", isFolder = true))
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val received = CompletableFuture<String>()
            thread {
                server.accept().use { socket ->
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(socket.getInputStream().read().toChar())
                    val length = Regex("Content-Length: (\\d+)").find(head)!!.groupValues[1].toInt()
                    repeat(length) { head.append(socket.getInputStream().read().toChar()) }
                    socket.getOutputStream().write("HTTP/1.1 207 Multi-Status\r\nContent-Length: ${answer.size}\r\n\r\n".toByteArray() + answer)
                    received.complete(head.toString())
                }
            }
            val address = "http://127.0.0.1:${server.localPort}/a b"
            assertThrows(UnknownServiceException::class.java) { WebDavPropfind.send(address, "Basic x") }
            assertArrayEquals(answer, WebDavPropfind.send(address, "Basic x", allowPlainHttp = true))
            val request = received.get(5, TimeUnit.SECONDS)
            assertTrue(request, request.startsWith("PROPFIND /a%20b/ HTTP/1.1\r\nHost: 127.0.0.1:${server.localPort}\r\n"))
            assertTrue("Authorization: Basic x\r\n" in request && "Depth: 1\r\n" in request)
            assertTrue(request.endsWith("</d:propfind>"))
            assertFalse(request.contains("Accept-Encoding"))
        }
    }
}
