package com.libreproject.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import com.libreproject.core.data.prefs.AppSettingsSource
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.feature.basestudio.BaseStudioRoute
import com.libreproject.feature.editorshell.EditorRoute
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class DocumentActivity : ComponentActivity() {

    @Inject
    lateinit var appSettings: AppSettingsSource

    /** URI this window has claimed in [DocumentWindowRegistry]; `null` until the claim succeeds. */
    private var claimedUri: String? = null

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val incomingUri = intent?.data
        val uriString = incomingUri?.toString()
        if (incomingUri == null || uriString.isNullOrBlank() || !isAuthorizedDocumentIntent(intent)) {
            finish()
            return
        }

        // After Save As / an editable copy this window edits another file than its launch intent names:
        // a recreated window (process death, a configuration change it does not handle) resumes that
        // file instead of reopening the original. The value only ever came from this window's own state.
        val activeUriString = savedInstanceState?.getString(STATE_ACTIVE_DOCUMENT_URI) ?: uriString
        val existingTaskId = DocumentWindowRegistry.instance.claim(activeUriString, taskId) { id -> findAppTask(id) != null }
        if (existingTaskId != null) {
            // The document is already open in another window: focus it instead of mounting it twice.
            findAppTask(existingTaskId)?.moveToFront()
            if (isTaskRoot) finishAndRemoveTask() else finish()
            return
        }
        claimedUri = activeUriString

        val documentUri = DocumentUri(activeUriString)
        val inferredFamily = inferFamily(intent)
        val fileName = intent.data?.lastPathSegment.orEmpty()

        updateWindowTaskLabel(fileName.ifBlank { inferredFamily.name })

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            LibreAppTheme(appSettings) {
                val isOpenInAnotherWindow = { target: DocumentUri ->
                    documentWindowOf(target.raw).let { it != null && it != taskId }
                }
                if (inferredFamily == DocumentFamily.BASE) {
                    BaseStudioRoute(
                        documentUri = documentUri,
                        onClose = { finish() },
                        isOpenInAnotherWindow = { target ->
                            // The database itself is no place for a CSV file either.
                            target == documentUri || isOpenInAnotherWindow(target)
                        },
                    )
                } else {
                    EditorRoute(
                        documentUri = documentUri,
                        widthSizeClass = windowSizeClass.widthSizeClass,
                        onCloseDocument = { finish() },
                        heightSizeClass = windowSizeClass.heightSizeClass,
                        onActiveDocumentChanged = { activeUri, activeDisplayName ->
                            updateClaimedDocument(activeUri.raw, activeDisplayName)
                        },
                        isOpenInAnotherWindow = isOpenInAnotherWindow,
                        startsEditing = intent.getBooleanExtra(EXTRA_STARTS_EDITING, false),
                        onRestartApp = ::restartApp,
                        onSecureScreenRequiredChanged = { secure ->
                            if (secure) {
                                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                            } else {
                                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                            }
                        },
                    )
                }
            }
        }
    }

    /**
     * Reached when a launch is routed into this existing document task (`intoExisting`). The same
     * document just comes to the front; a different one gets its own window rather than replacing the
     * live editing session here. That happens after Save As: the system still knows this task by the
     * file it was started with, so a launch of that file always lands here first.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val incoming = intent.data ?: return
        if (!isAuthorizedDocumentIntent(intent)) return
        if (incoming.toString() == claimedUri) return
        documentWindowOf(incoming.toString())?.let { openWindow ->
            findAppTask(openWindow)?.moveToFront()
            return
        }
        val isInternal = isInternalLaunch(intent)
        val forward = Intent(this, DocumentActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            setDataAndType(incoming, intent.type)
            if (isInternal) {
                putExtra(EXTRA_DOCUMENT_FAMILY, inferFamily(intent).name)
                putExtra(EXTRA_INTERNAL_LAUNCH_TOKEN, DocumentIntentValidator.internalLaunchToken(filesDir))
            }
            // Pass on only the URI grants we actually received. MULTIPLE_TASK: without it the system would
            // route this launch straight back into this task, over and over.
            addFlags(
                (intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) or
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
            )
        }
        startActivity(forward)
    }

    /** The hanging engine call cannot be stopped, only the process it runs in. */
    private fun restartApp() {
        packageManager.getLaunchIntentForPackage(packageName)?.let { home ->
            startActivity(home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        Process.killProcess(Process.myPid())
    }

    private fun isInternalLaunch(source: Intent): Boolean = DocumentIntentValidator.hasValidInternalToken(
        providedToken = source.getStringExtra(EXTRA_INTERNAL_LAUNCH_TOKEN),
        expectedToken = DocumentIntentValidator.internalLaunchToken(filesDir),
    )

    private fun isAuthorizedDocumentIntent(source: Intent): Boolean {
        val uri = source.data ?: return false
        return DocumentIntentValidator.isAllowedDocumentUri(
            scheme = uri.scheme,
            rawPath = uri.path,
            providedToken = source.getStringExtra(EXTRA_INTERNAL_LAUNCH_TOKEN),
            allowedLocalRoots = DocumentIntentValidator.allowedLocalDocumentRoots(filesDir),
            expectedToken = DocumentIntentValidator.internalLaunchToken(filesDir),
        )
    }

    private fun updateClaimedDocument(newUriRaw: String, displayName: String) {
        val previous = claimedUri
        if (previous != newUriRaw) {
            previous?.let { DocumentWindowRegistry.instance.release(it, taskId) }
            DocumentWindowRegistry.instance.claim(newUriRaw, taskId) { id -> findAppTask(id) != null }
            claimedUri = newUriRaw
        }
        if (displayName.isNotBlank()) {
            updateWindowTaskLabel(displayName)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        claimedUri?.let { outState.putString(STATE_ACTIVE_DOCUMENT_URI, it) }
    }

    override fun onDestroy() {
        if (isFinishing) {
            claimedUri?.let { DocumentWindowRegistry.instance.release(it, taskId) }
        }
        super.onDestroy()
    }

    private fun inferFamily(source: Intent): DocumentFamily {
        val explicitExtra = source.getStringExtra(EXTRA_DOCUMENT_FAMILY)
        val hasValidToken = isInternalLaunch(source)
        if (hasValidToken && !explicitExtra.isNullOrBlank()) {
            // Skip ContentResolver IPC on the main thread when the internal launcher already knows the family (#52).
            runCatching { DocumentFamily.valueOf(explicitExtra) }.getOrNull()?.let { return it }
        }
        val resolvedMime = source.type ?: source.data?.let { uri ->
            runCatching { contentResolver.getType(uri) }.getOrNull()
        }
        return DocumentIntentValidator.resolveDocumentFamily(
            explicitFamilyExtra = explicitExtra,
            hasValidInternalToken = hasValidToken,
            fileName = source.data?.lastPathSegment.orEmpty(),
            mimeType = resolvedMime,
        )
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
        private const val EXTRA_STARTS_EDITING = "extra_starts_editing"
        private const val EXTRA_INTERNAL_LAUNCH_TOKEN = "extra_internal_launch_token"
        private const val STATE_ACTIVE_DOCUMENT_URI = "state_active_document_uri"

        fun createWindowIntent(
            context: Context,
            uri: DocumentUri,
            family: DocumentFamily?,
            launchAdjacent: Boolean = false,
            startsEditing: Boolean = false,
        ): Intent = Intent(context, DocumentActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            val parsed = Uri.parse(uri.raw)
            data = parsed
            family?.let { putExtra(EXTRA_DOCUMENT_FAMILY, it.name) }
            putExtra(EXTRA_STARTS_EDITING, startsEditing)
            putExtra(EXTRA_INTERNAL_LAUNCH_TOKEN, DocumentIntentValidator.internalLaunchToken(context.filesDir))
            // Only forward URI grant flags this process actually holds: attaching an unheld grant
            // flag causes startActivity() to throw SecurityException and terminate the whole app.
            if (parsed.scheme.equals("content", ignoreCase = true)) {
                val pid = Process.myPid()
                val uid = Process.myUid()
                if (context.checkUriPermission(parsed, pid, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                if (context.checkUriPermission(parsed, pid, uid, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
            }
            // NEW_DOCUMENT without MULTIPLE_TASK: a second launch of the same URI focuses its existing
            // window (documentLaunchMode="intoExisting") instead of opening a duplicate editing session.
            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            if (launchAdjacent) {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            }
        }
    }
}
