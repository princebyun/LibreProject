package com.libreproject.core.lok

import java.io.File
import java.net.URI

/**
 * The app's own profile folder, which holds the imported fonts. On Android the engine keeps its settings
 * elsewhere, in `<dataDir>/user`, as its `bootstraprc` says.
 */
object LokUserProfile {
    fun profileDir(filesDir: File): File = File(filesDir, "lo_user_profile")

    /**
     * LibreOffice loads fonts placed in `<UserInstallation>/user/fonts` on engine initialization
     * (newly imported or removed fonts apply on the next process start).
     */
    fun fontsDir(filesDir: File): File = File(profileDir(filesDir), "user/fonts")

    /** `lok_init_2` takes the profile as a `file://` URL, not as a path. */
    fun profileUrl(profileDir: File): String =
        "file://" + URI(null, null, profileDir.absolutePath, null).rawPath
}
