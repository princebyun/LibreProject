package com.libreproject.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The remote ETag each account last uploaded (or saw) for a remote file: the baseline the next
 * upload checks, so a version someone else saved on the server is never overwritten.
 */
interface WebDavEtagStore {
    fun etag(accountId: String, remoteUrl: String): String?
    fun remember(accountId: String, remoteUrl: String, etag: String)
}

@Singleton
class SharedPreferencesWebDavEtagStore @Inject constructor(
    @ApplicationContext context: Context,
) : WebDavEtagStore {

    // Not a secret: an ETag only identifies a server-side version.
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun etag(accountId: String, remoteUrl: String): String? = prefs.getString(key(accountId, remoteUrl), null)

    override fun remember(accountId: String, remoteUrl: String, etag: String) {
        prefs.edit().putString(key(accountId, remoteUrl), etag).apply()
    }

    private fun key(accountId: String, remoteUrl: String) = "$accountId$SEPARATOR$remoteUrl"

    private companion object {
        const val PREFS_NAME = "webdav_etags"
        const val SEPARATOR = "\u0001"
    }
}
