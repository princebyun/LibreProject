package com.libreproject.core.lok

import android.content.ComponentCallbacks2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LokMemoryTrimTest {

    @Test
    fun levelsUnderPressure_reachTheTargetsTheEngineActsOn() {
        listOf(
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
        ).forEach { assertEquals("level $it", LokMemoryTrim.DROP_CACHES, LokMemoryTrim.targetFor(it)) }
        listOf(
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
        ).forEach { assertEquals("level $it", LokMemoryTrim.RELEASE_ALL, LokMemoryTrim.targetFor(it)) }
        // lo_trimMemory: ">= 1000" drops caches, "> 2000" also ends idle threads.
        assertTrue(LokMemoryTrim.DROP_CACHES in 1000..2000)
        assertTrue(LokMemoryTrim.RELEASE_ALL > 2000)
    }

    @Test
    fun mildPressure_keepsTheCachesOfTheDocumentInUse() {
        assertEquals(LokMemoryTrim.NONE, LokMemoryTrim.targetFor(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertEquals(LokMemoryTrim.NONE, LokMemoryTrim.targetFor(0))
    }
}
