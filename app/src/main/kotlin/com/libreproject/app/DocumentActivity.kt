package com.libreproject.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.feature.basestudio.BaseStudioRoute
import com.libreproject.feature.editorshell.EditorRoute
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class DocumentActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val uriString = intent?.data?.toString()
        if (uriString.isNullOrBlank()) {
            finish()
            return
        }

        val documentUri = DocumentUri(uriString)
        val explicitFamily = intent.getStringExtra(EXTRA_DOCUMENT_FAMILY)
            ?.let { name -> runCatching { DocumentFamily.valueOf(name) }.getOrNull() }
        val inferredFamily = explicitFamily ?: TwipConverter.inferDocumentFamily(
            fileName = intent.data?.lastPathSegment.orEmpty(),
            mimeType = intent.type,
        )

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            LibreTheme {
                if (inferredFamily == DocumentFamily.BASE) {
                    BaseStudioRoute(
                        documentUri = documentUri,
                        onClose = { finish() },
                    )
                } else {
                    EditorRoute(
                        documentUri = documentUri,
                        widthSizeClass = windowSizeClass.widthSizeClass,
                        onCloseDocument = { finish() },
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_DOCUMENT_FAMILY = "extra_document_family"
    }
}
