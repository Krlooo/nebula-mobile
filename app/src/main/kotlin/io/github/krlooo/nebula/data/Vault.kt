package io.github.krlooo.nebula.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val KEYSTORE = "AndroidKeyStore"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val IV_BYTES = 12
private const val TAG_BITS = 128

/** The non-exportable key of this app, created on first use. */
@Synchronized
fun androidKeystoreKey(alias: String = "nebula-vault"): SecretKey {
    val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .setRandomizedEncryptionRequired(true)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
        init(spec)
        generateKey()
    }
}

/**
 * AES-256-GCM bound to an entry name, so a ciphertext moved to another entry does not open.
 * Provider credentials are stored under [io.github.krlooo.nebula.net.Provider.name].
 */
class Vault(private val prefs: SharedPreferences, private val key: () -> SecretKey = { androidKeystoreKey() }) {
    fun seal(name: String, plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        cipher.updateAAD(name.encodeToByteArray())
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plain.encodeToByteArray()))
    }

    /** Null for anything that does not decrypt: the user connects again. */
    fun open(name: String, sealed: String): String? = try {
        val bytes = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        cipher.updateAAD(name.encodeToByteArray())
        cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
    } catch (_: Exception) {
        // Bad data, another key or a broken keystore all mean the same: there is no value.
        null
    }

    fun put(name: String, value: String) {
        val sealed = seal(name, value)
        prefs.edit(commit = true) { putString(name, sealed) }
    }

    fun get(name: String): String? = prefs.getString(name, null)?.let { open(name, it) }

    fun remove(name: String) = prefs.edit(commit = true) { remove(name) }
}
