package com.libreproject.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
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
        val fileName = intent.data?.lastPathSegment.orEmpty()
        val inferredFamily = explicitFamily ?: TwipConverter.inferDocumentFamily(
            fileName = fileName,
            mimeType = intent.type,
        )

        updateWindowTaskLabel(fileName.ifBlank { inferredFamily.name })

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

    private fun updateWindowTaskLabel(label: String) {
        val description = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityManager.TaskDescription.Builder()
                .setLabel(label)
                .build()
        } else {
            @Suppress("DEPRECATION")
            ActivityManager.TaskDescription(label)
        }
        setTaskDescription(description)
    }

    companion object {
        const val EXTRA_DOCUMENT_FAMILY = "extra_document_family"

        fun createWindowIntent(
            context: Context,
            uri: DocumentUri,
            family: DocumentFamily?,
            launchAdjacent: Boolean = false,
        ): Intent = Intent(context, DocumentActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(uri.raw)
            family?.let { putExtra(EXTRA_DOCUMENT_FAMILY, it.name) }
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
            )
            if (launchAdjacent) {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            }
        }
    }
}
