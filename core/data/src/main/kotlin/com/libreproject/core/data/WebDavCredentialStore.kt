package com.libreproject.core.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.libreproject.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** WebDAV passwords / app tokens, by account id. Never stored or handed around in plain text. */
interface WebDavCredentialStore {
    suspend fun save(accountId: String, secret: String)
    suspend fun load(accountId: String): String?
    suspend fun remove(accountId: String)
    suspend fun accountsWithSecret(): Set<String>
}

/**
 * Keeps each secret AES-256-GCM encrypted under a non-exportable Android Keystore key; only the
 * ciphertext (bound to its account id) lands in app-private preferences. A secret that can no
 * longer be decrypted (key reset, restored backup) is dropped and reported as missing.
 */
@Singleton
class KeystoreWebDavCredentialStore @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : WebDavCredentialStore {

    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override suspend fun save(accountId: String, secret: String) = withContext(ioDispatcher) {
        val encoded = try {
            encryptSecret(accountId, secret, secretKey())
        } catch (err: Exception) {
            if (err !is GeneralSecurityException && err !is ProviderException) throw err
            // Keystore keys can be invalidated across OS/lock-screen changes; recreate once cleanly.
            resetSecretKey()
            encryptSecret(accountId, secret, generateSecretKey())
        }
        prefs.edit().putString(accountId, encoded).commit()
        Unit
    }

    private fun encryptSecret(accountId: String, secret: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(accountId.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(cipher.iv) + ":" + Base64.getEncoder().encodeToString(ciphertext)
    }

    override suspend fun load(accountId: String): String? = withContext(ioDispatcher) {
        val stored = prefs.getString(accountId, null) ?: return@withContext null
        runCatching {
            val (ivB64, ctB64) = stored.split(':', limit = 2)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.getDecoder().decode(ivB64)))
            cipher.updateAAD(accountId.toByteArray(Charsets.UTF_8))
            cipher.doFinal(Base64.getDecoder().decode(ctB64)).toString(Charsets.UTF_8)
        }.getOrElse {
            prefs.edit().remove(accountId).commit()
            null
        }
    }

    override suspend fun remove(accountId: String) = withContext(ioDispatcher) {
        prefs.edit().remove(accountId).commit()
        Unit
    }

    override suspend fun accountsWithSecret(): Set<String> = withContext(ioDispatcher) {
        prefs.all.keys.toSet()
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return generateSecretKey()
    }

    private fun resetSecretKey() {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        }
    }

    private fun generateSecretKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "libreproject_webdav_credentials"
        const val PREFS_NAME = "webdav_credentials"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
