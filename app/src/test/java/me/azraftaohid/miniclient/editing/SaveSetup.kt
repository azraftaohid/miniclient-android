package me.azraftaohid.miniclient.editing

import java.io.File
import kotlinx.coroutines.cancel
import me.azraftaohid.miniclient.ServerRemover
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.newKey

/** Everything behind an editor, as `AppGraph` builds it. */
internal class SaveSetup(private val root: File) : AutoCloseable {
    private val scope = JsonStore.defaultScope()
    private val key = newKey()
    private val servers = ServerStore(root, root, scope)
    private val passwords = PasswordStore(root, SecretBox { key }, scope)

    val clients = HttpClients()
    val files = RemoteFiles(servers, passwords, clients)
    val drafts = DraftStore(root)
    val saver = DocumentSaver(drafts, files, scope)
    val remover = ServerRemover(
        servers, passwords, SettingsStore(root, root, scope), clients, drafts, root.resolve("preview"),
    )

    /** Saves the server with the ID `a`. */
    suspend fun addServer(address: ServerAddress) =
        servers.save(ServerProfile("a", "NAS", address, createdAt = 1))

    /** Opens a file of the server for editing. */
    suspend fun edit(file: RemotePath): Draft {
        val bytes = files.readBytes("a", file, limitBytes = 1_000_000)
        val listing = files.open("a", requireNotNull(file.parent), Sorting()) as RemotePage.Folder
        return drafts.create(
            RemoteRef("a", file),
            requireNotNull(TextDocument.decodeOrNull(bytes)),
            sha256Of(bytes),
            isSymlink = listing.entries.single { it.name == file.name }.isSymlink,
        )
    }

    suspend fun createNew(file: RemotePath): Draft = drafts.create(RemoteRef("a", file), TextDocument(""))

    /** The draft as the app finds it after it was killed. */
    suspend fun storedDraft(id: String): Draft? = DraftStore(root).find(id)

    override fun close() = scope.cancel()
}

internal fun versionOf(content: String) = RemoteVersion(sha256Of(content.toByteArray()))
