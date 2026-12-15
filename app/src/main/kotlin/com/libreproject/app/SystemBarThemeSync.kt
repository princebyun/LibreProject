package com.libreproject.app

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

private val LIGHT_NAV_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DARK_NAV_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)

/**
 * Keeps status/navigation bar icon polarity synchronized with Compose's [darkTheme] even when
 * `configChanges` includes `uiMode` and the Activity is not recreated on dark/light switches.
 */
@Composable
internal fun ComponentActivity.SyncSystemBarsWithTheme(darkTheme: Boolean) {
    DisposableEffect(this, darkTheme) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                lightScrim = Color.TRANSPARENT,
                darkScrim = Color.TRANSPARENT,
                detectDarkMode = { darkTheme },
            ),
            navigationBarStyle = SystemBarStyle.auto(
                lightScrim = LIGHT_NAV_SCRIM,
                darkScrim = DARK_NAV_SCRIM,
                detectDarkMode = { darkTheme },
            ),
        )
        onDispose {}
    }
}
