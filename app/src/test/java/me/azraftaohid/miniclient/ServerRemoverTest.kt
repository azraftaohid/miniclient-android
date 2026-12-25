package me.azraftaohid.miniclient

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.editing.Draft
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.protocol.file
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerBelongings
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.accessTo
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.allFiles
import me.azraftaohid.miniclient.storage.newKey
import me.azraftaohid.miniclient.storage.withStores
import me.azraftaohid.miniclient.transfers.DownloadsInFolder
import me.azraftaohid.miniclient.transfers.SourcesInMemory
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.TransferQueue
import me.azraftaohid.miniclient.transfers.TransferState
import me.azraftaohid.miniclient.transfers.activeConnections
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
        val drafts = DraftStore(folder.root)
        val downloads = DownloadsInFolder(folder.root.resolve("Download"))
        val transfers = TransferEngine(
            TransferQueue(folder.root, scope), RemoteFiles(servers, passwords, clients), downloads, SourcesInMemory(),
            scope,
        )
        val previews = folder.root.resolve("preview")
        val damaged = folder.root.resolve("damaged")
        val remover = ServerRemover(servers, passwords, settings, clients, drafts, transfers, previews, damaged)

        /** Both servers have the same address, so only the ID tells them apart (`A-14`). */
        suspend fun add(id: String, address: ServerAddress = ServerAddress(Scheme.HTTPS, "nas", 443)): ServerProfile {
            val server = ServerProfile(id, "Server $id", address, "me", certificate, createdAt = 1)
            servers.save(server)
            passwords.save(id, "secret $id")
            previews.resolve(id).apply { mkdirs() }.resolve("page.pdf").writeText("x")
            repeat(2) { addDraft(id, "note $it.txt") }
            return server
        }

        suspend fun addDraft(serverId: String, name: String) =
            drafts.create(RemoteRef(serverId, RemotePath(listOf(name))), TextDocument("draft for $serverId"))

        suspend fun download(serverId: String, name: String): String {
            val source = RemoteRef(serverId, RemotePath(listOf(name)))
            return transfers.download(source, TransferKind.DOWNLOAD_FILE, "$serverId-$name")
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
                assertEquals(emptyList<Draft>(), drafts.listFor("a"))
                assertEquals(2, drafts.listFor("b").size)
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
        assertEquals(emptyList<File>(), folder.root.resolve(DraftStore.PATH).listFiles()?.toList())
    }

    @Test
    fun `copies of damaged files go with the server`() {
        folder.root.resolve(PasswordStore.PATH).writeText("{\"a\":\"cut")
        withStores { scope ->
            with(Fixture(scope)) {
                add("a")
                assertEquals(1, damaged.list()?.size)
                remover.remove("x")
                assertEquals("Nothing was deleted", 1, damaged.list()?.size)
                remover.remove("a")
                assertFalse(damaged.exists())
            }
        }
    }

    @Test
    fun `the user is told how many drafts go with a server`() {
        withStores { scope ->
            with(Fixture(scope)) {
                add("a")
                add("b")
                addDraft("a", "third.txt")
                assertEquals(ServerBelongings(drafts = 3, transfers = 0), remover.belongingsOf("a"))
                assertEquals(ServerBelongings(drafts = 2, transfers = 0), remover.belongingsOf("b"))
                remover.remove("a")
                assertEquals(ServerBelongings(drafts = 0, transfers = 0), remover.belongingsOf("a"))
            }
        }
    }

    @Test
    fun `transfers are cancelled and forgotten, but complete downloads stay`() {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.url.encodedPath == "/done.txt") {
                        file("done")
                    } else {
                        file("x".repeat(1_000_000)).newBuilder()
                            .throttleBody(10_000, 100, TimeUnit.MILLISECONDS).build()
                    }
            }
            server.start()
            withStores { scope ->
                withTimeout(20_000) {
                    with(Fixture(scope)) {
                        for (id in listOf("a", "b")) add(id, server.address())
                        val done = listOf("a", "b").map { download(it, "done.txt") }
                        val running = listOf("a", "b").map { download(it, "running.txt") }
                        transfers.items.first { items ->
                            items.filter { it.id in done }.all { it.state == TransferState.COMPLETED }
                        }
                        transfers.progress.first { it.keys == running.toSet() }
                        assertEquals(2, clients.activeConnections)
                        assertEquals(ServerBelongings(drafts = 2, transfers = 1), remover.belongingsOf("a"))

                        withTimeout(2_000) { remover.remove("a") }

                        assertEquals(listOf(done[1], running[1]), transfers.items.first().map { it.id })
                        assertEquals(ServerBelongings(drafts = 0, transfers = 0), remover.belongingsOf("a"))
                        assertEquals(ServerBelongings(drafts = 2, transfers = 1), remover.belongingsOf("b"))
                        assertEquals(listOf("a-done.txt", "b-done.txt"), downloads.published.map { it.name })
                        assertEquals(listOf("b-running.txt"), downloads.unfinished.map { it.name })
                        assertEquals(1, clients.activeConnections)
                        assertFalse("\"a\"" in folder.root.resolve(TransferQueue.PATH).readText())
                    }
                }
            }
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
                assertEquals(2, drafts.listFor("a").size)
            }
        }
    }
}
