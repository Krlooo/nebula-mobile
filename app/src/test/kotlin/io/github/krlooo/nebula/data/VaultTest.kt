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

    @Test
    fun aKeyThatFailsOnceIsKept() {
        vault.put("old", "secret-value")
        var calls = 0
        var resets = 0
        val flaky = Vault(prefs, reset = { resets++ }) {
            if (calls++ == 0) throw java.security.UnrecoverableKeyException() else key
        }
        flaky.put("a", "new-value")
        assertEquals(0, resets)
        assertEquals("new-value", vault.get("a"))
        assertEquals("secret-value", vault.get("old"))
    }

    @Test
    fun aWriteThatDoesNotReachTheDiskIsReported() {
        val full = object : android.content.SharedPreferences by prefs {
            override fun edit(): android.content.SharedPreferences.Editor {
                val real = prefs.edit()
                return object : android.content.SharedPreferences.Editor by real {
                    override fun putString(key: String?, value: String?) = also { real.putString(key, value) }
                    override fun remove(key: String?) = also { real.remove(key) }
                    override fun commit() = false
                }
            }
        }
        val failing = Vault(full) { key }
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { failing.put("a", "secret-value") }
        val removed: Any = failing.remove("a")
        assertEquals(false, removed)
    }
}
