package com.libreproject.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
            val windowSizeClass = calculateWindowSizeClass(this)
            LibreTheme {
                HomeRoute(
                    widthSizeClass = windowSizeClass.widthSizeClass,
                    onOpenDocument = { uri, family ->
                        launchDocumentWindow(uri, family)
                    },
                )
            }
        }
    }

    private fun launchDocumentWindow(uri: DocumentUri, family: DocumentFamily?) {
        val intent = Intent(this, DocumentActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(uri.raw)
            family?.let { putExtra(DocumentActivity.EXTRA_DOCUMENT_FAMILY, it.name) }
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
            )
        }
        startActivity(intent)
    }
}
