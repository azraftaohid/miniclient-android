package me.azraftaohid.miniclient.servers

import java.io.IOException
import kotlinx.coroutines.flow.first
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.storage.withStores
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ServerStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val files get() = folder.root.resolve("files")
    private val noBackup get() = folder.root.resolve("no_backup")

    private fun <T> withStore(block: suspend (ServerStore) -> T): T =
        withStores { block(ServerStore(files, noBackup, it)) }

    private fun all() = withStore { it.servers.first() }

    private val address = ServerAddress(Scheme.HTTPS, "fd00::1", 8443, RemotePath(listOf("my files")))

    private fun server(name: String) = ServerProfile(ServerProfile.newId(), name, address, createdAt = 1)

    @Test
    fun `servers survive a restart with everything they have`() {
        val certificate = HeldCertificate.Builder().build().approved()
        val servers = listOf(
            server("Home").copy(user = "jösé", approvedCertificate = certificate, lastConnectedAt = 2),
            server("Work"),
        )
        withStore { store -> servers.forEach { store.save(it) } }
        assertEquals(servers, all())
        assertEquals(servers[1], withStore { it.find(servers[1].id) })
        assertNull(withStore { it.find("missing") })
    }

    @Test
    fun `servers with the same address stay separate`() {
        val first = server("Admin").copy(user = "admin")
        val second = server("Guest").copy(user = "guest")
        assertNotEquals(first.id, second.id)
        withStore { store ->
            store.save(first)
            store.save(second)
            store.save(first.copy(name = "Root"))
        }
        assertEquals(listOf(first.copy(name = "Root"), second), all())
        withStore { it.delete(first.id) }
        assertEquals(listOf(second), all())
    }

    @Test
    fun `connecting is remembered, but does not bring back a deleted server`() {
        val server = server("Home")
        withStore { store ->
            store.save(server)
            store.markConnected(server.id, 5)
            store.markConnected("deleted", 6)
        }
        assertEquals(listOf(server.copy(lastConnectedAt = 5)), all())
    }

    @Test
    fun `a server opens even if the phone is full`() {
        val server = server("Home")
        withStore { it.save(server) }
        // Takes the place of the temporary file, so that nothing can be written.
        val blocker = files.resolve("${ServerStore.PATH}.tmp/x").apply { parentFile?.mkdirs() }.apply { writeText("x") }
        assertThrows(IOException::class.java) { withStore { it.save(server.copy(name = "New")) } }
        withStore { it.markConnected(server.id, 5) }
        assertTrue(blocker.exists())
        assertEquals(listOf(server), all())
    }

    @Test
    fun `a damaged file gives an empty list and is kept`() {
        withStore { it.save(server("Home")) }
        val file = files.resolve(ServerStore.PATH)
        val cut = file.readText().dropLast(5)
        file.writeText(cut)

        assertEquals(emptyList<ServerProfile>(), all())
        val copy = noBackup.resolve("damaged").listFiles().orEmpty().single()
        assertTrue(copy.name.startsWith("servers.json-"))
        assertEquals(cut, copy.readText())
    }

    @Test
    fun `a broken certificate is damage, and not a crash`() {
        withStore { it.save(server("Home").copy(approvedCertificate = HeldCertificate.Builder().build().approved())) }
        val file = files.resolve(ServerStore.PATH)
        file.writeText(file.readText().replace(Regex("\"approvedCertificate\":\"[^\"]+"), "\"approvedCertificate\":\"AQID"))
        assertEquals(emptyList<ServerProfile>(), all())
        assertEquals(1, noBackup.resolve("damaged").listFiles().orEmpty().size)
    }
}
