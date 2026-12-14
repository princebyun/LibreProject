package com.libreproject.core.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.libreproject.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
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
 * Pure classification policy separating permanent Keystore/ciphertext invalidations from transient
 * Android Keystore/TEE/binder errors so a temporary hiccup NEVER regenerates the shared AES key
 * or deletes stored WebDAV credentials.
 */
internal object KeystoreErrorPolicy {

    /** Whether [error] means the Keystore key itself is permanently dead and must be recreated. */
    fun isPermanentKeyInvalidation(error: Throwable): Boolean =
        error is KeyPermanentlyInvalidatedException ||
            error is UnrecoverableKeyException ||
            error.cause?.let(::isPermanentKeyInvalidation) == true

    /** Whether [error] means this specific ciphertext entry can never be decrypted and should be purged. */
    fun isPermanentCiphertextFailure(error: Throwable): Boolean =
        isPermanentKeyInvalidation(error) ||
            error is AEADBadTagException ||
            error is BadPaddingException ||
            error is IllegalBlockSizeException ||
            error is IllegalArgumentException ||
            error is IndexOutOfBoundsException ||
            error.cause?.let(::isPermanentCiphertextFailure) == true
}

/**
 * Keeps each secret AES-256-GCM encrypted under a non-exportable Android Keystore key; only the
 * ciphertext (bound to its account id) lands in app-private preferences.
 * Transient Keystore failures preserve both the key and stored ciphertexts untouched.
 */
@Singleton
class KeystoreWebDavCredentialStore @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : WebDavCredentialStore {

    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val keyLock = Any()

    override suspend fun save(accountId: String, secret: String) = withContext(ioDispatcher) {
        val encoded = try {
            encryptSecret(accountId, secret, getOrCreateSecretKey())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            if (!KeystoreErrorPolicy.isPermanentKeyInvalidation(err)) throw err
            // Recreate the alias ONLY when Android permanently invalidated the key (never on transient TEE errors).
            val recreated = synchronized(keyLock) {
                resetSecretKey()
                generateSecretKey()
            }
            encryptSecret(accountId, secret, recreated)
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
        try {
            val parts = stored.split(':', limit = 2)
            if (parts.size != 2) {
                prefs.edit().remove(accountId).commit()
                return@withContext null
            }
            val key = existingSecretKey() ?: return@withContext null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.getDecoder().decode(parts[0])))
            cipher.updateAAD(accountId.toByteArray(Charsets.UTF_8))
            cipher.doFinal(Base64.getDecoder().decode(parts[1])).toString(Charsets.UTF_8)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            if (KeystoreErrorPolicy.isPermanentCiphertextFailure(err)) {
                prefs.edit().remove(accountId).commit()
                null
            } else {
                // Transient Keystore/TEE error: keep the stored ciphertext intact for retry.
                throw err
            }
        }
    }

    override suspend fun remove(accountId: String) = withContext(ioDispatcher) {
        prefs.edit().remove(accountId).commit()
        Unit
    }

    override suspend fun accountsWithSecret(): Set<String> = withContext(ioDispatcher) {
        prefs.all.keys.toSet()
    }

    private fun existingSecretKey(): SecretKey? = synchronized(keyLock) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateSecretKey(): SecretKey = synchronized(keyLock) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        generateSecretKey()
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
