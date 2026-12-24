package me.azraftaohid.miniclient.storage

import java.security.ProviderException
import java.security.UnrecoverableKeyException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The encryption itself. The device test `PasswordStoreTest` uses the Android Keystore. */
class SecretBoxTest {

    private val key = newKey()
    private val box = SecretBox { key }

    @Test
    fun `texts are the same after decrypting`() {
        for (text in listOf("", "secret", "pä ss 日本€ 🔑", "x".repeat(10_000))) {
            assertEquals(text, box.decrypt(box.encrypt(text, "a"), "a"))
        }
    }

    @Test
    fun `every result is different`() {
        val results = List(100) { box.encrypt("secret", "a").toList() }
        assertEquals(100, results.distinct().size)
        // 12 bytes of IV, the text and a tag of 128 bits.
        assertEquals(setOf(12 + 6 + 16), results.map { it.size }.toSet())
        assertEquals(100, results.map { it.take(12) }.distinct().size)
    }

    @Test
    fun `any change makes it unreadable`() {
        val encrypted = box.encrypt("secret", "a")
        for (index in encrypted.indices) {
            val changed = encrypted.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertNull("byte $index", box.decrypt(changed, "a"))
        }
        for (size in encrypted.indices) assertNull("$size bytes", box.decrypt(encrypted.copyOf(size), "a"))
    }

    @Test
    fun `another purpose or key does not decrypt it`() {
        val encrypted = box.encrypt("secret", "a")
        assertNull(box.decrypt(encrypted, "b"))
        assertNull(SecretBox { newKey() }.decrypt(encrypted, "a"))
    }

    @Test
    fun `a key that cannot be used counts as missing`() {
        val encrypted = box.encrypt("secret", "a")
        assertNull(SecretBox { throw UnrecoverableKeyException() }.decrypt(encrypted, "a"))
        assertNull(SecretBox { throw ProviderException("Keystore operation failed") }.decrypt(encrypted, "a"))
        assertFalse("secret" in encrypted.decodeToString())
    }
}
