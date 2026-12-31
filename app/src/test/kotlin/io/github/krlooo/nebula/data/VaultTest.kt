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
}
