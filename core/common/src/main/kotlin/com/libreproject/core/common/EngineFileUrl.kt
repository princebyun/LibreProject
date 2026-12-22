package com.libreproject.core.common

import java.io.File
import java.net.URI

/** [localPath] as the percent-encoded `file://` URL the engine expects in command arguments. */
fun engineFileUrl(localPath: String): String {
    val normalized = File(localPath).absolutePath.replace('\\', '/')
    val absolutePath = if (normalized.startsWith("/")) normalized else "/$normalized"
    return URI("file", "", absolutePath, null).toASCIIString()
}
