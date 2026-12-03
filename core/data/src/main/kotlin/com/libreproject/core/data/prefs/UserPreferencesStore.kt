package com.libreproject.core.data.prefs

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class UserPreferences(
    val autoSaveIntervalSeconds: Int = 15,
    val preferDarkTheme: Boolean? = null,
    val defaultZoomMilli: Int = 1000,
    val customFontPaths: List<String> = emptyList(),
)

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
) {
    val preferences: Flow<UserPreferences> = dataStore.data

    suspend fun setAutoSaveInterval(seconds: Int) {
        dataStore.updateData { it.copy(autoSaveIntervalSeconds = seconds.coerceIn(5, 300)) }
    }

    suspend fun setThemeOverride(dark: Boolean?) {
        dataStore.updateData { it.copy(preferDarkTheme = dark) }
    }
}
