package com.libreproject.core.lok

import java.io.File
import java.net.URI

/** Where the engine keeps its user profile under the app's files directory. */
object LokUserProfile {
    fun profileDir(filesDir: File): File = File(filesDir, "lo_user_profile")

    /** LibreOffice loads every font in `<UserInstallation>/user/fonts` when it starts. */
    fun fontsDir(filesDir: File): File = File(profileDir(filesDir), "user/fonts")

    /** `lok_init_2` takes the profile as a `file://` URL, not as a path. */
    fun profileUrl(profileDir: File): String =
        "file://" + URI(null, null, profileDir.absolutePath, null).rawPath
}
