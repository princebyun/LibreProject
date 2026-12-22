package com.libreproject.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.feature.home.HomeRoute
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val darkTheme = isSystemInDarkTheme()
            SyncSystemBarsWithTheme(darkTheme = darkTheme)
            val windowSizeClass = calculateWindowSizeClass(this)
            LibreTheme(darkTheme = darkTheme) {
                HomeRoute(
                    widthSizeClass = windowSizeClass.widthSizeClass,
                    onOpenDocument = { uri, family ->
                        launchDocumentWindow(uri, family)
                    },
                    isDocumentOpen = { uri -> documentWindowOf(uri.raw) != null },
                )
            }
        }
    }

    private fun launchDocumentWindow(uri: DocumentUri, family: DocumentFamily?) {
        val intent = DocumentActivity.createWindowIntent(
            context = this,
            uri = uri,
            family = family,
            launchAdjacent = isInMultiWindowMode,
        )
        startActivity(intent)
    }
}
