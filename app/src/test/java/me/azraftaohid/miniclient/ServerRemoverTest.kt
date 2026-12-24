package me.azraftaohid.miniclient

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.accessTo
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.allFiles
import me.azraftaohid.miniclient.storage.newKey
import me.azraftaohid.miniclient.storage.withStores
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Deleting a server removes everything that belongs to it, and nothing else (`INV-8`). */
class ServerRemoverTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val key = newKey()
    private val certificate = HeldCertificate.Builder().commonName("nas").build().approved()

    private inner class Fixture(scope: CoroutineScope) {
        val servers = ServerStore(folder.root, folder.root, scope)
        val passwords = PasswordStore(folder.root, SecretBox { key }, scope)
        val settings = SettingsStore(folder.root, folder.root, scope)
        val clients = HttpClients()
        val previews = folder.root.resolve("preview")
        val remover = ServerRemover(servers, passwords, settings, clients, previews)

        /** Both servers have the same address, so only the ID tells them apart (`A-14`). */
        suspend fun add(id: String): ServerProfile {
            val server = ServerProfile(
                id, "Server $id", ServerAddress(Scheme.HTTPS, "nas", 443), "me", certificate, createdAt = 1,
            )
            servers.save(server)
            passwords.save(id, "secret $id")
            previews.resolve(id).apply { mkdirs() }.resolve("page.pdf").writeText("x")
            return server
        }
    }

    @Test
    fun `everything of the server is removed, and other servers stay`() {
        withStores { scope ->
            with(Fixture(scope)) {
                val removed = add("a")
                val kept = add("b")
                settings.update { it.copy(startup = StartupBehavior.SPECIFIC_SERVER, startupServerId = "a", wordWrap = true) }
                val removedAccess = passwords.accessTo(removed)
                val keptAccess = passwords.accessTo(kept)
                val removedClient = clients.clientFor(removedAccess)
                val keptClient = clients.clientFor(keptAccess)

                remover.remove("a")

                assertEquals(listOf(kept), servers.servers.first())
                assertNull(passwords.find("a"))
                assertEquals("secret b", passwords.find("b"))
                assertNotSame(removedClient, clients.clientFor(removedAccess))
                assertSame(keptClient, clients.clientFor(keptAccess))
                assertFalse(previews.resolve("a").exists())
                assertTrue(previews.resolve("b/page.pdf").exists())
                assertNull(settings.settings.first().startupServerId)
                assertTrue(settings.settings.first().wordWrap)

                remover.remove("b")
            }
        }
        // The certificate was in the server list, and the password file is a map by ID.
        for (file in folder.root.allFiles()) {
            val content = file.readText()
            assertFalse(file.name, "\"a\"" in content || "\"b\"" in content || "nas" in content)
        }
    }

    @Test
    fun `another startup server stays chosen`() {
        withStores { scope ->
            with(Fixture(scope)) {
                add("a")
                add("b")
                settings.update { it.copy(startupServerId = "b") }
                remover.remove("a")
                assertEquals("b", settings.settings.first().startupServerId)
            }
        }
    }

    @Test
    fun `removing an unknown server does nothing`() {
        withStores { scope ->
            with(Fixture(scope)) {
                val server = add("a")
                remover.remove("x")
                assertEquals(listOf(server), servers.servers.first())
                assertTrue(previews.resolve("a").exists())
            }
        }
    }
}
