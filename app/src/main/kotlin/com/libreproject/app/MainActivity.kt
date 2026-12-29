package com.libreproject.app

import android.os.Bundle
import android.widget.Toast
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
                    onOpenDocument = ::launchDocumentWindow,
                    isDocumentOpen = { uri -> documentWindowOf(uri.raw) != null },
                )
            }
        }
    }

    private fun launchDocumentWindow(uri: DocumentUri, family: DocumentFamily?, isNew: Boolean) {
        val intent = DocumentActivity.createWindowIntent(
            context = this,
            uri = uri,
            family = family,
            launchAdjacent = isInMultiWindowMode,
            startsEditing = isNew,
        )
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(
                this,
                com.libreproject.feature.home.R.string.home_document_open_failed,
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
