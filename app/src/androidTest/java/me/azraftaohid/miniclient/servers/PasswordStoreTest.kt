package me.azraftaohid.miniclient.servers

import android.content.Context
import android.security.keystore.KeyInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SecretBox
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Passwords encrypted with the real Android Keystore (`INV-1`). */
@RunWith(AndroidJUnit4::class)
class PasswordStoreTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    // Not the app's own file and key, so that the test leaves saved passwords alone.
    private val folder = File(context.noBackupFilesDir, "password-store-test")
    private val file = File(folder, PasswordStore.PATH)

    private val passwords = mapOf(
        "a" to "correct horse battery staple",
        "b" to "pä ss 日本€ 🔑",
        "c" to "",
    )

    @Before
    @After
    fun clean() {
        folder.deleteRecursively()
        deleteKey()
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun deleteKey() = keyStore().deleteEntry(ALIAS)

    /** Opens the store as the app does after a restart. */
    private fun <T> withStore(block: suspend (PasswordStore) -> T): T = runBlocking {
        val scope = JsonStore.defaultScope()
        try {
            block(PasswordStore(folder, SecretBox.withKeystoreKey(ALIAS), scope))
        } finally {
            requireNotNull(scope.coroutineContext[Job]).cancelAndJoin()
        }
    }

    private fun savePasswords() = withStore { store -> passwords.forEach { (id, password) -> store.save(id, password) } }

    private fun findAll() = withStore { store -> passwords.mapValues { (id, _) -> store.find(id) } }

    @Test
    fun passwordsSurviveARestart() {
        savePasswords()
        assertEquals(passwords, findAll())
        withStore { it.delete("a") }
        assertEquals(passwords + ("a" to null), findAll())
    }

    @Test
    fun noFileContainsAPassword() {
        savePasswords()
        val files = listOf(context.dataDir, context.noBackupFilesDir).flatMap { it.walkTopDown() }.filter { it.isFile }
        assertTrue("$files", file in files)
        for (password in passwords.values.filter { it.isNotEmpty() }) {
            val bytes = password.toByteArray()
            val forms = listOf(bytes, password.toByteArray(Charsets.UTF_16LE), Base64.getEncoder().encode(bytes))
            for (found in files) {
                // In this encoding, every byte is one character.
                val content = found.readText(Charsets.ISO_8859_1)
                forms.forEach { assertFalse("$found", String(it, Charsets.ISO_8859_1) in content) }
            }
        }
    }

    @Test
    fun theKeyNeverLeavesTheKeystore() {
        savePasswords()
        val key = keyStore().getKey(ALIAS, null) as SecretKey
        assertNull(key.encoded)
        val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
            .getKeySpec(key, KeyInfo::class.java) as KeyInfo
        assertEquals(256, info.keySize)
    }

    @Test
    fun changedDataIsAMissingPassword() {
        savePasswords()
        val original = file.readText()
        // Changes one character in the middle of every value.
        file.writeText(Regex("\":\"([^\"]+)\"").replace(original) { match ->
            val value = match.groupValues[1].toCharArray()
            val middle = value.size / 2
            value[middle] = if (value[middle] == 'A') 'B' else 'A'
            "\":\"${value.concatToString()}\""
        })
        assertEquals(passwords.mapValues { null }, findAll())
        // The user enters it again.
        withStore { it.save("a", "new") }
        assertEquals("new", withStore { it.find("a") })
    }

    @Test
    fun aLostKeyIsAMissingPassword() {
        savePasswords()
        deleteKey()
        assertEquals(passwords.mapValues { null }, findAll())
        savePasswords()
        assertEquals(passwords, findAll())
    }

    private companion object {
        const val ALIAS = "password-store-test"
    }
}
