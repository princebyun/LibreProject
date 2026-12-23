package com.libreproject.core.data

import com.libreproject.core.common.TwipConverter
import com.libreproject.core.common.XmlText
import com.libreproject.core.model.DocumentFamily
import org.w3c.dom.Element
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.IDN
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.UnknownServiceException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** A file or folder in a WebDAV folder. */
data class WebDavFolderEntry(
    val name: String,
    val url: String,
    val isFolder: Boolean,
    val sizeBytes: Long? = null,
    val lastModifiedMillis: Long? = null,
    val etag: String? = null,
) {
    /** What the app opens the file as; `null` for a folder or a file it cannot open. */
    val family: DocumentFamily?
        get() = if (isFolder) null else TwipConverter.familyForExtension(name.substringAfterLast('.', ""))
}

/**
 * The PROPFIND request that lists a folder. Android's `HttpURLConnection` refuses every method
 * outside plain HTTP, so this one request is sent over a socket of its own. The system's TLS
 * settings and certificates apply to it; a proxy set for the network does not.
 */
internal object WebDavPropfind {
    private const val CONNECT_TIMEOUT_MILLIS = 10_000
    private const val READ_TIMEOUT_MILLIS = 30_000
    private const val HTTP_MULTI_STATUS = 207
    private const val MAX_LINE_BYTES = 16 * 1024
    private const val MAX_HEADERS = 200
    private const val MAX_BODY_BYTES = 8 * 1024 * 1024
    private const val DEFAULT_HTTPS_PORT = 443
    private const val DEFAULT_HTTP_PORT = 80

    private val REQUEST_BODY = (
        """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop>""" +
            "<d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:getetag/></d:prop></d:propfind>"
        ).toByteArray(Charsets.UTF_8)

    /** The multistatus answer for the folder at [folderUrl] and what is directly in it. */
    fun send(folderUrl: String, authorization: String?, allowPlainHttp: Boolean = false): ByteArray {
        val url = URL(folderUrl.trimEnd('/') + "/")
        val secure = url.protocol.equals("https", ignoreCase = true)
        if (!secure && !allowPlainHttp) throw UnknownServiceException("Only https addresses are used")
        connect(url, secure).use { socket ->
            socket.getOutputStream().apply {
                write(requestHead(url, authorization).toByteArray(Charsets.UTF_8))
                write(REQUEST_BODY)
                flush()
            }
            val (status, body) = readResponse(BufferedInputStream(socket.getInputStream()))
            if (status != HTTP_MULTI_STATUS) throw WebDavHttpException(status, "WebDAV PROPFIND failed with HTTP $status")
            return body
        }
    }

    private fun connect(url: URL, secure: Boolean): Socket {
        val host = IDN.toASCII(url.host.removeSurrounding("[", "]"))
        val port = url.port.takeIf { it > 0 } ?: if (secure) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MILLIS)
            plain.soTimeout = READ_TIMEOUT_MILLIS
            if (!secure) return plain
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, port, true) as SSLSocket
            // A bare socket checks the certificate chain, but not that it was issued for this host.
            tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            tls.startHandshake()
            return tls
        } catch (failure: Exception) {
            plain.close()
            throw failure
        }
    }

    private fun requestHead(url: URL, authorization: String?): String = buildString {
        val port = if (url.port > 0) ":${url.port}" else ""
        val host = if (url.host.startsWith("[")) url.host else IDN.toASCII(url.host)
        append("PROPFIND ").append(asciiTarget(url.file)).append(" HTTP/1.1\r\n")
        append("Host: ").append(host).append(port).append("\r\n")
        if (authorization != null) append("Authorization: ").append(authorization).append("\r\n")
        append("Depth: 1\r\n")
        append("Content-Type: application/xml; charset=utf-8\r\n")
        append("Content-Length: ").append(REQUEST_BODY.size).append("\r\n")
        append("User-Agent: WebDAV-Client\r\n")
        append("Connection: close\r\n\r\n")
    }

    /** The server address is typed by the user: whatever may not stand in a request line is encoded. */
    private fun asciiTarget(file: String): String = file.toByteArray(Charsets.UTF_8).joinToString("") { byte ->
        val code = byte.toInt() and 0xFF
        if (code in 0x21..0x7E) code.toChar().toString() else "%%%02X".format(code)
    }

    internal fun readResponse(input: InputStream): Pair<Int, ByteArray> {
        while (true) {
            val statusLine = input.readLine()
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()?.takeIf { statusLine.startsWith("HTTP/") }
                ?: throw IOException("Not an HTTP response")
            val headers = HashMap<String, String>()
            while (true) {
                val line = input.readLine()
                if (line.isEmpty()) break
                if (headers.size >= MAX_HEADERS) throw IOException("Too many response headers")
                headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
            }
            if (status in 100..199) continue
            // The body of an error says nothing the status does not.
            if (status != HTTP_MULTI_STATUS) return status to ByteArray(0)
            val body = ByteArrayOutputStream()
            val length = headers["content-length"]?.toLongOrNull()
            when {
                headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> input.readChunks(body)
                length != null -> input.copyExactly(length, body)
                else -> input.copyToEnd(body)
            }
            return status to body.toByteArray()
        }
    }

    private fun InputStream.readChunks(body: ByteArrayOutputStream) {
        while (true) {
            val size = readLine().substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("Malformed chunk")
            if (size == 0L) return
            copyExactly(size, body)
            readLine()
        }
    }

    private fun InputStream.copyExactly(length: Long, body: ByteArrayOutputStream) {
        if (length < 0 || body.size() + length > MAX_BODY_BYTES) throw IOException("Folder listing too large")
        val buffer = ByteArray(16 * 1024)
        var remaining = length
        while (remaining > 0) {
            val read = read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (read < 0) throw EOFException("The connection closed early")
            body.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun InputStream.copyToEnd(body: ByteArrayOutputStream) {
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = read(buffer)
            if (read < 0) return
            if (body.size() + read > MAX_BODY_BYTES) throw IOException("Folder listing too large")
            body.write(buffer, 0, read)
        }
    }

    private fun InputStream.readLine(): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = read()
            if (byte < 0) throw EOFException("The connection closed early")
            if (byte == '\n'.code) return line.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            if (line.size() >= MAX_LINE_BYTES) throw IOException("Response line too long")
            line.write(byte)
        }
    }

    /**
     * What is directly in the folder at [folderUrl], folders first. The addresses are built from
     * [folderUrl] and the names alone, so an answer can never lead (and send the password) elsewhere.
     */
    fun parse(folderUrl: String, multistatus: ByteArray): List<WebDavFolderEntry> {
        val base = folderUrl.trimEnd('/')
        val responses = XmlText.parseDocument(multistatus).documentElement.davElements("response").mapNotNull { response ->
            response.davElements("href").firstOrNull()?.let { pathSegments(it.textContent.trim()) to response }
        }
        val requested = pathSegments(base)
        // Behind a proxy the server may know the folder by another path: then it is the shortest one.
        val folder = responses.firstOrNull { it.first == requested }?.first
            ?: responses.minByOrNull { it.first.size }?.first
            ?: return emptyList()
        return responses
            .filter { (path, _) -> path.size == folder.size + 1 && path.subList(0, folder.size) == folder }
            .mapNotNull { (path, response) -> entryOf(base, path.last(), response) }
            .distinctBy { it.name }
            .sortedWith(compareByDescending<WebDavFolderEntry> { it.isFolder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    private fun entryOf(base: String, name: String, response: Element): WebDavFolderEntry? {
        if (name.isBlank() || name == "." || name == ".." || '/' in name) return null
        // Properties the server does not know come in a propstat of their own, with a 404.
        val properties = response.davElements("propstat").filter { propstat ->
            val status = propstat.davElements("status").firstOrNull()?.textContent.orEmpty()
            status.isBlank() || status.trim().split(' ').getOrNull(1) == "200"
        }
        fun property(localName: String): Element? = properties.firstNotNullOfOrNull { it.davElements(localName).firstOrNull() }
        fun text(localName: String) = property(localName)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        return WebDavFolderEntry(
            name = name,
            url = "$base/${WebDavSyncEngine.encodePathSegment(name)}",
            isFolder = property("resourcetype")?.davElements("collection")?.isNotEmpty() == true,
            sizeBytes = text("getcontentlength")?.toLongOrNull(),
            lastModifiedMillis = text("getlastmodified")?.let(::httpDateMillis),
            etag = text("getetag"),
        )
    }

    /** The decoded path of [href], which may be a full address or start at the path. */
    private fun pathSegments(href: String): List<String> {
        val path = if ("://" in href) href.substringAfter("://").substringAfter('/', "") else href
        return path.split('/').filter { it.isNotEmpty() }.map(WebDavSyncEngine::decodePathSegment)
    }

    private fun httpDateMillis(value: String): Long? = runCatching {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()

    private fun Element.davElements(localName: String): List<Element> {
        val nodes = getElementsByTagNameNS("DAV:", localName)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }
}
