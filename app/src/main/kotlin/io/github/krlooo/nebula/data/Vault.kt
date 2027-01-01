package io.github.krlooo.nebula.data

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val KEYSTORE = "AndroidKeyStore"
private const val ALIAS = "nebula-vault"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val IV_BYTES = 12
private const val TAG_BITS = 128

/** The non-exportable key of this app, created on first use. */
@Synchronized
fun androidKeystoreKey(alias: String = ALIAS): SecretKey {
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

private fun deleteKey() = KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(ALIAS)

/**
 * AES-256-GCM bound to an entry name, so a ciphertext moved to another entry does not open.
 * Provider credentials are stored under [io.github.krlooo.nebula.net.Provider.name].
 */
@SuppressLint("UseKtx") // Its edit() drops the result of commit().
class Vault(
    private val prefs: SharedPreferences,
    private val reset: () -> Unit = ::deleteKey,
    private val key: () -> SecretKey = { androidKeystoreKey() },
) {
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

    /** Throws if the keystore fails, with nothing stored, or if the write does not reach the disk. */
    fun put(name: String, value: String) {
        val sealed = try {
            try {
                seal(name, value)
            } catch (_: UnrecoverableKeyException) {
                // It can be a passing keystore fault: load it again before giving the key up.
                seal(name, value)
            }
        } catch (e: GeneralSecurityException) {
            if (e !is UnrecoverableKeyException && e !is KeyPermanentlyInvalidatedException) throw e
            // The key is lost for good, and with it every old entry: start over, once.
            reset()
            seal(name, value)
        }
        check(prefs.edit().putString(name, sealed).commit())
    }

    fun get(name: String): String? = prefs.getString(name, null)?.let { open(name, it) }

    /** False if the removal did not reach the disk. */
    fun remove(name: String): Boolean = prefs.edit().remove(name).commit()
}
