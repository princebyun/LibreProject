package com.libreproject.core.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.flow.first
import java.io.File
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Triggered right after a local `file:` document is saved so WebDAV uploads start immediately from
 * the editor window instead of waiting for the Home screen to come back alive (G12).
 */
interface WebDavSaveNotifier {
    suspend fun onOriginSaved(originUri: DocumentUri)

    companion object {
        val NONE = object : WebDavSaveNotifier {
            override suspend fun onOriginSaved(originUri: DocumentUri) = Unit
        }
    }
}

@Singleton
class DefaultWebDavSaveNotifier @Inject constructor(
    private val preferencesStore: UserPreferencesStore,
    private val documents: WebDavDocuments,
    private val uploadQueue: WebDavUploadQueue,
) : WebDavSaveNotifier {
    override suspend fun onOriginSaved(originUri: DocumentUri) {
        if (!originUri.raw.startsWith("file:", ignoreCase = true)) return
        suspendRunCatching {
            val file = File(URI(originUri.raw))
            if (!file.isFile) return@suspendRunCatching
            val accounts = preferencesStore.preferences.first().webDavAccounts
                .map { it.toModel() }
                .associateBy { it.id }
            if (accounts.isEmpty()) return@suspendRunCatching
            documents.linksForLocalFile(file).forEach { link ->
                val account = accounts[link.accountId] ?: return@forEach
                uploadQueue.enqueue(account, link.localPath, link.remoteUrl, restart = false)
            }
        }
    }
}

/** Tells of documents whose window is closed and that could not be saved where they came from (G22). */
internal object SaveNotifier {
    private const val CHANNEL_ID = "libre_origin_save"

    fun notifySaveConflict(context: Context, documentName: String) = WebDavSyncNotifier.post(
        context = context,
        id = (documentName.hashCode() and 0x7FFFFFFF) + 30_000,
        title = context.getString(R.string.save_notify_conflict_title),
        text = context.getString(R.string.save_notify_conflict_body, documentName),
        channelId = CHANNEL_ID,
        channelName = context.getString(R.string.save_notify_channel_name),
    )

    fun notifySaveFailed(context: Context, documentName: String) = WebDavSyncNotifier.post(
        context = context,
        id = (documentName.hashCode() and 0x7FFFFFFF) + 40_000,
        title = context.getString(R.string.save_notify_failed_title),
        text = context.getString(R.string.save_notify_failed_body, documentName),
        channelId = CHANNEL_ID,
        channelName = context.getString(R.string.save_notify_channel_name),
    )
}

/** Posts system notifications only when a background WebDAV sync ends in final failure or conflict (G12). */
internal object WebDavSyncNotifier {
    private const val CHANNEL_ID = "libre_webdav_sync"

    fun notifyConflict(context: Context, documentName: String) {
        post(
            context = context,
            id = (documentName.hashCode() and 0x7FFFFFFF) + 10_000,
            title = context.getString(R.string.webdav_notify_conflict_title),
            text = context.getString(R.string.webdav_notify_conflict_body, documentName),
        )
    }

    fun notifyFailed(context: Context, documentName: String) {
        post(
            context = context,
            id = (documentName.hashCode() and 0x7FFFFFFF) + 20_000,
            title = context.getString(R.string.webdav_notify_failed_title),
            text = context.getString(R.string.webdav_notify_failed_body, documentName),
        )
    }

    fun post(
        context: Context,
        id: Int,
        title: String,
        text: String,
        channelId: String = CHANNEL_ID,
        channelName: String = context.getString(R.string.webdav_notify_channel_name),
    ) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    channelId,
                    channelName,
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
                manager.createNotificationChannel(channel)
            }
            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            manager.notify(id, notification)
        }
    }
}
