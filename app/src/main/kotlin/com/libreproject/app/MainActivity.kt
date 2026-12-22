package com.libreproject.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import com.libreproject.core.data.prefs.AppSettingsSource
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.feature.home.HomeRoute
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var appSettings: AppSettingsSource

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            LibreAppTheme(appSettings) {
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
