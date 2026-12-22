package com.libreproject.core.data

import com.libreproject.core.data.prefs.UserPreferences
import com.libreproject.core.data.prefs.UserPreferencesSerializer
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.data.testing.InMemoryDataStore
import com.libreproject.core.lok.EngineUserName
import com.libreproject.core.model.AppSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class AppSettingsStoreTest {

    @Test
    fun settings_areKeptAndTheAuthorFallsBackToTheAppsName() = runTest {
        val store = UserPreferencesStore(InMemoryDataStore(UserPreferences()))
        assertEquals(AppSettings(), store.settings.first())
        assertEquals(EngineUserName.DEFAULT, store.engineUserName())

        val chosen = AppSettings(authorName = " 김하나 ", darkTheme = true, autoSaveSeconds = 30, openZoomMilli = 1250)
        store.updateSettings(chosen)
        assertEquals(chosen, store.settings.first())
        assertEquals("김하나", store.engineUserName())
    }

    @Test
    fun preferencesOfEarlierVersions_doNotTurnAnUnusedZoomIntoAChoice() = runTest {
        val stored = """{"autoSaveIntervalSeconds":15,"preferDarkTheme":null,"defaultZoomMilli":1000}"""
        assertEquals(AppSettings(), UserPreferencesSerializer.readFrom(stored.byteInputStream()).settings())
    }
}
