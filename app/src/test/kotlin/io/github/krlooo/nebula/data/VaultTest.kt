package io.github.krlooo.nebula.data

import android.content.Context
import androidx.core.content.edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
class VaultTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vault", Context.MODE_PRIVATE)
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val vault = Vault(prefs) { key }

    private fun stored(name: String) = prefs.getString(name, null)!!

    @Test
    fun keepsOnlyCiphertextWithAFreshIv() {
        vault.put("a", "secret-value")
        assertEquals("secret-value", vault.get("a"))
        val first = stored("a")
        assertTrue("secret-value" !in first)
        vault.put("a", "secret-value")
        assertNotEquals(first, stored("a"))
        vault.remove("a")
        assertNull(vault.get("a"))
    }

    @Test
    fun tamperedMovedForeignOrGarbageEntriesAreAbsent() {
        vault.put("a", "secret-value")
        val good = stored("a")
        val flipped = good.toCharArray().also { it[it.size / 2] = if (it[it.size / 2] == 'A') 'B' else 'A' }
        for (bad in listOf(String(flipped), "", "no base64 !", "QUJD")) {
            prefs.edit { putString("a", bad) }
            assertNull(bad, vault.get("a"))
        }
        prefs.edit { putString("b", good) }
        assertNull(vault.get("b"))
        prefs.edit { putString("a", good) }
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertNull(Vault(prefs) { other }.get("a"))
        assertNull(Vault(prefs) { error("keystore unavailable") }.get("a"))
        assertEquals("secret-value", vault.get("a"))
    }

    @Test
    fun aPermanentlyUnusableKeyIsRecreatedOnce() {
        vault.put("old", "secret-value")
        var fresh: javax.crypto.SecretKey? = null
        var resets = 0
        val recovering = Vault(prefs, reset = { resets++; fresh = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }) {
            fresh ?: throw java.security.UnrecoverableKeyException()
        }
        assertNull(recovering.get("old"))
        recovering.put("a", "new-value")
        assertEquals(1, resets)
        assertEquals("new-value", recovering.get("a"))
        assertNull("sealed with the lost key", recovering.get("old"))
    }

    @Test
    fun anyOtherKeystoreFailureKeepsTheKeyAndStoresNothing() {
        var resets = 0
        val broken = Vault(prefs, reset = { resets++ }) { throw java.security.ProviderException() }
        org.junit.Assert.assertThrows(java.security.ProviderException::class.java) { broken.put("a", "secret-value") }
        assertEquals(0, resets)
        assertTrue(prefs.all.isEmpty())
    }
}
