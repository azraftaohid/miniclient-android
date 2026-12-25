package me.azraftaohid.miniclient.servers

import java.io.File
import java.util.Base64
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.core.TypedAddress
import me.azraftaohid.miniclient.editing.Draft
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.allFiles
import me.azraftaohid.miniclient.storage.newKey
import me.azraftaohid.miniclient.storage.withStores
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.TransferItem
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.TransferQueue
import me.azraftaohid.miniclient.transfers.TransferState
import me.azraftaohid.miniclient.transfers.UploadAttempt
import me.azraftaohid.miniclient.transfers.UploadDetails
import me.azraftaohid.miniclient.ui.BrowseRoute
import me.azraftaohid.miniclient.ui.EditorRoute
import me.azraftaohid.miniclient.ui.ServersRoute
import me.azraftaohid.miniclient.ui.SettingsRoute
import me.azraftaohid.miniclient.ui.TransfersRoute
import me.azraftaohid.miniclient.ui.ViewerRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A password is never written unencrypted (`INV-1`). */
class NoSecretsTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** Everything the app writes or puts in a route. Types inside these are found by themselves. */
    private val roots = listOf(
        ServerProfile.serializer(),
        Settings.serializer(),
        RemoteRef.serializer(),
        TextDocument.serializer(),
        Draft.serializer(),
        TransferItem.serializer(),
        ServersRoute.serializer(),
        BrowseRoute.serializer(),
        ViewerRoute.serializer(),
        EditorRoute.serializer(),
        TransfersRoute.serializer(),
        SettingsRoute.serializer(),
    ).map { it.descriptor }

    private fun reachable(from: List<SerialDescriptor>): Map<String, SerialDescriptor> {
        val found = mutableMapOf<String, SerialDescriptor>()
        fun visit(descriptor: SerialDescriptor) {
            if (found.put(descriptor.serialName.removeSuffix("?"), descriptor) == null) {
                descriptor.elementDescriptors.forEach(::visit)
            }
        }
        from.forEach(::visit)
        return found
    }

    @Test
    fun `no serialized type has a place for a password`() {
        val forbidden = Regex("password|passwd|secret|credential|authorization|token", RegexOption.IGNORE_CASE)
        val names = reachable(roots).values.flatMap { type -> type.elementNames.map { "${type.serialName}.$it" } }
        assertTrue("$names", names.any { it.endsWith("ServerProfile.user") })
        assertEquals(emptyList<String>(), names.filter { forbidden.containsMatchIn(it.substringAfterLast('.')) })
    }

    @Test
    fun `every serialized type in the code is checked`() {
        val declaration = Regex("""@Serializable(?:\([^)]*\))?\s+(?:(?:data|enum|sealed|value|internal|private)\s+)*(?:class|interface|object)\s+(\w+)""")
        val sources = File("src/main/java/me/azraftaohid/miniclient")
        val declared = sources.allFiles().filter { it.extension == "kt" }.flatMap { file ->
            val code = file.readText()
            // If this fails, the pattern above does not know the way a type is declared.
            val count = Regex("""(?m)^\s*@Serializable\b""").findAll(code).count()
            declaration.findAll(code).map { it.groupValues[1] }.toList().also { assertEquals(file.name, count, it.size) }
        }
        assertTrue("$declared", "ServerProfile" in declared)
        val checked = reachable(roots).keys.map { it.substringAfterLast('.') }
        assertEquals("Add these to the roots", emptyList<String>(), declared - checked.toSet())
    }

    @Test
    fun `no file contains the password`() {
        val password = "pä ss-S3cret"
        val typed = requireNotNull(TypedAddress.parseOrNull("https://me:p%C3%A4%20ss-S3cret@example.org/files"))
        assertEquals(password, typed.password)
        val key = newKey()
        val noBackup = folder.root.resolve("no_backup")
        val id = ServerProfile.newId()

        withStores { scope ->
            val attempt = ConnectionAttempt.of(typed)
            val files = folder.root.resolve("files")
            ServerStore(files, noBackup, scope)
                .save(ServerProfile(id, "Home", attempt.address, attempt.user, createdAt = 1))
            SettingsStore(files, noBackup, scope)
                .update { it.copy(startup = StartupBehavior.SPECIFIC_SERVER, startupServerId = id) }
            PasswordStore(noBackup, SecretBox { key }, scope).save(id, attempt.password)
            val file = attempt.address.path.child("a.txt")
            DraftStore(noBackup).create(RemoteRef(id, file), TextDocument("x"))
            TransferQueue(noBackup, scope).add(
                TransferItem(
                    "t", id, file, TransferKind.DOWNLOAD_FILE, "a.txt", TransferState.FAILED,
                    message = ServerError.RedirectsElsewhere(attempt.address.url).message,
                    uri = "content://media/external/downloads/1", etag = "\"1\"", size = 1,
                    upload = UploadDetails(
                        "content://media/external/images/1", ExistingName.ASK,
                        UploadAttempt("a.txt", "00", isReplacing = true, replacedTag = "\"1\"", copies = listOf("a-1.txt")),
                    ),
                ),
            )
        }

        val written = folder.root.allFiles()
        val names = setOf("servers.json", "settings.json", "passwords.json", "draft.json", "transfers.json")
        assertEquals(names, written.map { it.name }.toSet())
        val forms = listOf(password, "S3cret", "p%C3%A4", Base64.getEncoder().encodeToString(password.toByteArray()))
        for (file in written) {
            // In this encoding, every byte is one character.
            val content = file.readText(Charsets.ISO_8859_1)
            for (form in forms) {
                assertFalse(file.name, String(form.toByteArray(), Charsets.ISO_8859_1) in content)
            }
            if (file.name != "passwords.json") assertFalse(file.name, '@' in content)
        }
        assertEquals(password, withStores { PasswordStore(noBackup, SecretBox { key }, it).find(id) })
    }

    @Test
    fun `passwords cannot be swapped, and damaged ones are missing`() {
        val key = newKey()
        fun <T> passwords(block: suspend (PasswordStore) -> T) =
            withStores { block(PasswordStore(folder.root, SecretBox { key }, it)) }
        passwords {
            it.save("a", "first")
            it.save("b", "second")
            it.save("c", "third")
            it.delete("c")
        }
        val file = folder.root.resolve(PasswordStore.PATH)
        val original = file.readText()
        assertEquals(listOf("first", "second", null), passwords { store -> listOf("a", "b", "c").map { store.find(it) } })

        file.writeText(original.replace("\"a\"", "\"x\"").replace("\"b\"", "\"a\"").replace("\"x\"", "\"b\""))
        assertNull(passwords { it.find("a") })

        file.writeText("""{"a":"not base64!","b":"AQID"}""")
        assertEquals(listOf(null, null), passwords { store -> listOf("a", "b").map { store.find(it) } })
        passwords { it.save("a", "again") }
        assertEquals("again", passwords { it.find("a") })
    }
}
