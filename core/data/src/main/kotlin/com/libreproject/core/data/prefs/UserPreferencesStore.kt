package com.libreproject.core.data.prefs

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import com.libreproject.core.lok.EngineUserName
import com.libreproject.core.model.AppSettings
import com.libreproject.core.model.DocumentFormatPreference
import com.libreproject.core.model.WebDavAccount
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class StoredWebDavAccount(
    val id: String,
    val displayName: String,
    val serverBaseUrl: String,
    val username: String,
    val remoteRootPath: String = "/Documents",
    val lastSyncEpochMillis: Long? = null,
) {
    fun toModel(): WebDavAccount = WebDavAccount(
        id = id,
        displayName = displayName,
        serverBaseUrl = serverBaseUrl,
        username = username,
        remoteRootPath = remoteRootPath,
        lastSyncEpochMillis = lastSyncEpochMillis,
    )

    companion object {
        fun fromModel(account: WebDavAccount): StoredWebDavAccount = StoredWebDavAccount(
            id = account.id,
            displayName = account.displayName,
            serverBaseUrl = account.serverBaseUrl,
            username = account.username,
            remoteRootPath = account.remoteRootPath,
            lastSyncEpochMillis = account.lastSyncEpochMillis,
        )
    }
}

@Serializable
data class UserPreferences(
    val autoSaveIntervalSeconds: Int = 15,
    val preferDarkTheme: Boolean? = null,
    val authorName: String = "",
    // Not the earlier `defaultZoomMilli`: that was stored without ever being chosen or used.
    val openZoomMilli: Int? = null,
    val openInReadOnlyMode: Boolean = false,
    val customFontPaths: List<String> = emptyList(),
    val webDavAccounts: List<StoredWebDavAccount> = emptyList(),
    val defaultFormatPreferenceName: String = DocumentFormatPreference.OFFICE_OPEN_XML.name,
) {
    fun settings() = AppSettings(
        authorName = authorName,
        darkTheme = preferDarkTheme,
        autoSaveSeconds = autoSaveIntervalSeconds,
        openZoomMilli = openZoomMilli,
        openInReadOnlyMode = openInReadOnlyMode,
    )

    fun resolvedDefaultFormatPreference(): DocumentFormatPreference =
        runCatching { DocumentFormatPreference.valueOf(defaultFormatPreferenceName) }
            .getOrDefault(DocumentFormatPreference.OFFICE_OPEN_XML)
}

object UserPreferencesSerializer : Serializer<UserPreferences> {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override val defaultValue: UserPreferences = UserPreferences()

    override suspend fun readFrom(input: InputStream): UserPreferences {
        return try {
            val raw = input.readBytes().decodeToString()
            if (raw.isBlank()) defaultValue else json.decodeFromString(UserPreferences.serializer(), raw)
        } catch (e: SerializationException) {
            throw CorruptionException("Cannot read UserPreferences", e)
        }
    }

    override suspend fun writeTo(t: UserPreferences, output: OutputStream) {
        val serialized = json.encodeToString(UserPreferences.serializer(), t)
        output.write(serialized.encodeToByteArray())
    }
}

@Singleton
class UserPreferencesStore @Inject constructor(
    private val dataStore: DataStore<UserPreferences>,
) : AppSettingsSource {
    /** Falls back to defaults when the file cannot be read (DataStore would otherwise throw to every collector). */
    val preferences: Flow<UserPreferences> = dataStore.data.catch { failure ->
        if (failure is IOException) emit(UserPreferences()) else throw failure
    }

    override val settings: Flow<AppSettings> = preferences.map { it.settings() }.distinctUntilChanged()

    /** For [EngineUserName]. */
    suspend fun engineUserName(): String = preferences.first().authorName.trim().ifEmpty { EngineUserName.DEFAULT }

    suspend fun updateSettings(settings: AppSettings) {
        dataStore.updateData {
            it.copy(
                authorName = settings.authorName,
                preferDarkTheme = settings.darkTheme,
                autoSaveIntervalSeconds = settings.autoSaveSeconds.coerceIn(5, 300),
                openZoomMilli = settings.openZoomMilli,
                openInReadOnlyMode = settings.openInReadOnlyMode,
            )
        }
    }

    suspend fun addCustomFontPath(path: String) {
        dataStore.updateData { prefs ->
            if (path in prefs.customFontPaths) prefs else prefs.copy(customFontPaths = prefs.customFontPaths + path)
        }
    }

    suspend fun removeCustomFontPath(path: String) {
        dataStore.updateData { prefs ->
            prefs.copy(customFontPaths = prefs.customFontPaths.filterNot { it == path })
        }
    }

    suspend fun upsertWebDavAccount(account: WebDavAccount) {
        val stored = StoredWebDavAccount.fromModel(account)
        dataStore.updateData { prefs ->
            val filtered = prefs.webDavAccounts.filterNot { it.id == stored.id }
            prefs.copy(webDavAccounts = filtered + stored)
        }
    }

    suspend fun setWebDavLastSync(accountId: String, epochMillis: Long) {
        dataStore.updateData { prefs ->
            prefs.copy(
                webDavAccounts = prefs.webDavAccounts.map {
                    if (it.id == accountId) it.copy(lastSyncEpochMillis = epochMillis) else it
                },
            )
        }
    }

    suspend fun removeWebDavAccount(accountId: String) {
        dataStore.updateData { prefs ->
            prefs.copy(webDavAccounts = prefs.webDavAccounts.filterNot { it.id == accountId })
        }
    }

    suspend fun setDefaultFormatPreference(preference: DocumentFormatPreference) {
        dataStore.updateData { it.copy(defaultFormatPreferenceName = preference.name) }
    }
}
