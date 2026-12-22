package com.libreproject.core.lok

/** Who the engine names as the author of comments and tracked changes in documents opened from now on. */
fun interface EngineUserName {
    suspend fun engineUserName(): String

    companion object {
        const val DEFAULT = "LibreProject User"
    }
}
