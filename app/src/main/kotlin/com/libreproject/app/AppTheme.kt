package com.libreproject.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libreproject.core.data.prefs.AppSettingsSource
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.AppSettings
import kotlinx.coroutines.flow.Flow

/**
 * [content] in the theme the user chose. Shows nothing until the choice is read (a few milliseconds):
 * starting with the system's theme would flash in the wrong colors.
 */
@Composable
internal fun ComponentActivity.LibreAppTheme(appSettings: AppSettingsSource, content: @Composable () -> Unit) {
    val settingsFlow: Flow<AppSettings?> = remember(appSettings) { appSettings.settings }
    val settings by settingsFlow.collectAsStateWithLifecycle(initialValue = null)
    val darkTheme = (settings ?: return).darkTheme ?: isSystemInDarkTheme()
    SyncSystemBarsWithTheme(darkTheme = darkTheme)
    LibreTheme(darkTheme = darkTheme, content = content)
}
