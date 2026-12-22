package com.libreproject.core.lok

import android.content.ComponentCallbacks2

/**
 * Translates Android memory pressure levels (at most 80) to the targets LibreOfficeKit's
 * `trimMemory` understands (`lo_trimMemory` in `desktop/source/lib/init.cxx`): below 1000 it does
 * nothing, from 1000 it drops the caches it can rebuild, and above 2000 it also frees buffered
 * drawing data and ends idle helper threads.
 */
internal object LokMemoryTrim {
    const val NONE = 0
    const val DROP_CACHES = 1000
    const val RELEASE_ALL = 3000

    fun targetFor(androidLevel: Int): Int = when {
        // In the background the process is a candidate for being killed: give back all it can.
        androidLevel >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> RELEASE_ALL
        androidLevel >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> DROP_CACHES
        else -> NONE
    }
}
