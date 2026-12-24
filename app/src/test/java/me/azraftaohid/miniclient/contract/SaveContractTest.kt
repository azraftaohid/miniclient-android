package me.azraftaohid.miniclient.contract

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.SaveResult
import me.azraftaohid.miniclient.editing.SaveResult.SaveAsOnly.Reason
import me.azraftaohid.miniclient.editing.SaveSetup
import me.azraftaohid.miniclient.editing.sha256Of
import me.azraftaohid.miniclient.editing.versionOf
import me.azraftaohid.miniclient.protocol.serverErrorOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Saving with every duplicate setting (`B-6`), on symlinks (`B-17`), and with every kind of name (`B-25`). */
@RunWith(Parameterized::class)
class SaveContractTest(private val version: MiniserveVersion, private val duplicates: String) {

    @get:Rule
    val folder = TemporaryFolder()

    private val served by lazy { folder.newFolder("served") }
    private val app by lazy { SaveSetup(folder.newFolder("app")) }

    @After
    fun stop() = app.close()

    /** Runs [block] while the server is running. Without other [options], it allows everything and marks symlinks. */
    private fun serve(
        vararg options: String = arrayOf("-R", "-H", "-l"),
        address: String = "",
        block: suspend CoroutineScope.() -> Unit,
    ) = MiniserveProcess.start(version, served, "-u", "--on-duplicate-files", duplicates, *options).use { server ->
        runBlocking {
            app.addServer(server.access(address).address)
            block()
        }
    }

    private fun content(name: String) = served.resolve(name).readText()

    /** Every file in the served folder with its content. */
    private fun allContent(): Map<String, String> = served.list().orEmpty().associateWith(::content)

    /** B-25, spelled out. */
    private val names = mapOf(
        "notes.md" to "notes-1.md",
        "a.tar.gz" to "a.tar-1.gz",
        ".env.local" to ".env-1.local",
        "Makefile" to "Makefile-1",
        ".gitignore" to ".gitignore-1",
        "a  \"b\" %22+#&\\.txt" to "a  \"b\" %22+#&\\-1.txt",
    )

    @Test
    fun `an existing file is saved, or the save stops with the right question`() {
        for (name in names.keys) served.write(name, "old $name")
        serve {
            for ((name, renamed) in names) {
                val path = pathOf(name)
                val draft = app.edit(path)
                val result = app.saver.save(draft.id, "new $name")
                val isDirty = requireNotNull(app.storedDraft(draft.id)).isDirty
                val original = versionOf("old $name")
                when (duplicates) {
                    "error" -> {
                        assertEquals(SaveResult.NeedsGuardedReplace(path, original), result)
                        assertEquals("old $name", content(name))
                        assertTrue(name, isDirty)
                    }
                    "overwrite" -> {
                        assertEquals(path, (result as SaveResult.Saved).draft.path)
                        assertEquals("new $name", content(name))
                        assertFalse(name, isDirty)
                    }
                    "rename" -> {
                        assertEquals(SaveResult.StoredAsRenamedCopy(path, original, pathOf(renamed), canDelete = true), result)
                        assertEquals("old $name", content(name))
                        assertEquals("new $name", content(renamed))
                        assertTrue(name, isDirty)
                    }
                }
                // Until it is answered, a question comes back.
                if (duplicates != "overwrite") assertEquals(result, app.saver.save(draft.id, "new $name"))
            }
            // The second save did not add a second copy.
            val expected = if (duplicates == "rename") names.keys + names.values else names.keys
            assertEquals(expected, served.list()?.toSet())
        }
    }

    @Test
    fun `text that the server already has is not uploaded`() {
        val longAgo = 1_000_000_000_000
        for (name in names.keys) assertTrue(served.write(name, "same").setLastModified(longAgo))
        serve {
            for (name in names.keys) {
                val draft = app.edit(pathOf(name))
                assertTrue(name, app.saver.save(draft.id, "same") is SaveResult.Saved)
            }
        }
        assertEquals(names.keys.associateWith { longAgo }, served.listFiles().orEmpty().associate { it.name to it.lastModified() })
    }

    @Test
    fun `new files and Save As work with every setting and ask before they replace anything`() {
        served.write("a.txt", "a")
        served.write("b.txt", "b")
        serve {
            for (name in names.keys) {
                val new = app.createNew(pathOf(name))
                assertEquals(pathOf(name), (app.saver.save(new.id, "x $name") as SaveResult.Saved).draft.path)
                assertEquals("x $name", content(name))
            }

            val draft = app.edit(pathOf("a.txt"))
            val taken = app.saver.saveAs(draft.id, "a2", pathOf("b.txt"))
            assertEquals(SaveResult.NameTaken(pathOf("b.txt"), versionOf("b")), taken)
            assertEquals("b", content("b.txt"))

            val result = app.saver.overwrite(draft.id, "a2", taken as SaveResult.Conflict)
            when (duplicates) {
                "error" -> assertEquals(SaveResult.NeedsGuardedReplace(pathOf("b.txt"), versionOf("b")), result)
                "overwrite" -> assertEquals(pathOf("b.txt") to "a2", (result as SaveResult.Saved).draft.path to content("b.txt"))
                "rename" -> assertEquals(
                    SaveResult.StoredAsRenamedCopy(pathOf("b.txt"), versionOf("b"), pathOf("b-1.txt"), canDelete = true),
                    result,
                )
            }

            val saved = app.saver.saveAs(draft.id, "a3", pathOf("c.txt")) as SaveResult.Saved
            assertEquals(pathOf("c.txt"), saved.draft.path)
            assertEquals("a3", content("c.txt"))
            assertEquals("The document that was opened is never touched (EDIT-09)", "a", content("a.txt"))
        }
    }

    @Test
    fun `changes by others are found first`() {
        served.write("a.txt", "old")
        serve {
            val draft = app.edit(pathOf("a.txt"))
            served.write("a.txt", "theirs")
            assertEquals(SaveResult.RemoteChanged(draft.path, versionOf("theirs")), app.saver.save(draft.id, "mine"))
            assertEquals(mapOf("a.txt" to "theirs"), allContent())

            assertTrue(served.resolve("a.txt").delete())
            val missing = app.saver.save(draft.id, "mine")
            assertEquals(SaveResult.MissingOnServer(draft.path), missing)
            assertEquals(emptyMap<String, String>(), allContent())

            assertTrue(app.saver.overwrite(draft.id, "mine", missing as SaveResult.Conflict) is SaveResult.Saved)
            assertEquals(mapOf("a.txt" to "mine"), allContent())
        }
    }

    @Test
    fun `a known symlink is never replaced`() {
        val outside = folder.root.write("outside.txt", "old")
        val link = served.toPath().resolve("link.txt")
        Files.createSymbolicLink(link, Path.of("../outside.txt"))
        serve {
            val draft = app.edit(pathOf("link.txt"))
            assertTrue(draft.isSymlink)
            assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.SYMLINK), app.saver.save(draft.id, "new"))
            assertEquals(listOf("link.txt"), served.list()?.toList())

            // As the target of a Save As too.
            served.write("a.txt", "a")
            val other = app.edit(pathOf("a.txt"))
            val saveAs = app.saver.saveAs(other.id, "new", draft.path)
            assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.SYMLINK), saveAs)

            assertTrue(app.saver.saveAs(draft.id, "new", pathOf("copy.txt")) is SaveResult.Saved)
            assertEquals("new", content("copy.txt"))
            assertTrue(Files.isSymbolicLink(link))
            assertEquals("old", outside.readText())

            // This is why: an upload that overwrites replaces the link, and leaves its target as it was (B-17).
            val upload: suspend () -> Unit = { app.files.uploadText("a", draft.path, "new".toByteArray()) }
            if (duplicates == "error") assertEquals(ServerError.NameTaken("link.txt"), serverErrorOf(upload)) else upload()
            assertEquals(duplicates != "overwrite", Files.isSymbolicLink(link))
            assertEquals(duplicates == "rename", served.resolve("link-1.txt").exists())
            assertEquals("old", outside.readText())
        }
    }

    @Test
    fun `without delete permission only Save As and keeping both are offered`() {
        served.write("a.txt", "old")
        serve("-l") {
            val draft = app.edit(pathOf("a.txt"))
            val result = app.saver.save(draft.id, "new")
            when (duplicates) {
                "error" -> assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.CANNOT_DELETE), result)
                "overwrite" -> assertEquals(draft.path to "new", (result as SaveResult.Saved).draft.path to content("a.txt"))
                "rename" -> assertEquals(
                    SaveResult.StoredAsRenamedCopy(draft.path, versionOf("old"), pathOf("a-1.txt"), canDelete = false),
                    result,
                )
            }
        }
    }

    @Test
    fun `an unrelated file is never mistaken for the renamed copy`() {
        served.write("report.txt", "old")
        served.write("report-1.txt", "new")
        serve {
            val draft = app.edit(pathOf("report.txt"))
            val other = launchOnUpload {
                served.write("report-final.txt", "new")
                served.write("report-4.txt", "something else")
            }
            val result = app.saver.save(draft.id, "new")
            other.join()
            when (duplicates) {
                "error" -> assertEquals(SaveResult.NeedsGuardedReplace(draft.path, versionOf("old")), result)
                "overwrite" -> assertEquals(draft.path, (result as SaveResult.Saved).draft.path)
                "rename" -> assertEquals(
                    SaveResult.StoredAsRenamedCopy(draft.path, versionOf("old"), pathOf("report-2.txt"), canDelete = true),
                    result,
                )
            }
            val expected = mapOf(
                "report.txt" to if (duplicates == "overwrite") "new" else "old",
                "report-1.txt" to "new", "report-final.txt" to "new", "report-4.txt" to "something else",
            )
            assertEquals(if (duplicates == "rename") expected + ("report-2.txt" to "new") else expected, allContent())
        }
    }

    /** Runs [action] when the upload is done, before the app looks for the result. */
    private fun CoroutineScope.launchOnUpload(action: () -> Unit) =
        launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            app.files.changedFolders.first()
            action()
        }

    @Test
    fun `only a renamed copy can be kept or deleted`() {
        served.write("a.txt", "a")
        served.write("b.txt", "b")
        serve {
            val kept = app.edit(pathOf("a.txt"))
            app.saver.save(kept.id, "a2")
            val deleted = app.edit(pathOf("b.txt"))
            app.saver.save(deleted.id, "b2")
            val before = allContent()

            val path = app.saver.keepCopy(kept.id)?.path
            assertTrue(app.saver.deleteCopy(deleted.id))
            val stored = requireNotNull(app.storedDraft(deleted.id))
            assertEquals("b2" to pathOf("b.txt"), stored.document.text to stored.path)
            assertNull(stored.activeSave)

            if (duplicates == "rename") {
                assertEquals(mapOf("a.txt" to "a", "a-1.txt" to "a2", "b.txt" to "b", "b-1.txt" to "b2"), before)
                assertEquals(before - "b-1.txt", allContent())
                assertTrue(stored.isDirty)
                // The next save is about the copy.
                assertEquals(pathOf("a-1.txt"), path)
                assertTrue(app.saver.save(kept.id, "a2") is SaveResult.Saved)
                assertEquals(
                    SaveResult.StoredAsRenamedCopy(pathOf("a-1.txt"), versionOf("a2"), pathOf("a-1-1.txt"), canDelete = true),
                    app.saver.save(kept.id, "a3"),
                )
            } else {
                assertEquals(pathOf("a.txt"), path)
                assertEquals(before, allContent())
            }
        }
    }

    @Test
    fun `saving works below a route prefix and keeps line endings`() {
        val file = served.write("docs/a.txt", "\uFEFFa\r\nb\r\n")
        serve("--route-prefix", "pre", address = "pre/docs") {
            val draft = app.edit(pathOf("docs", "a.txt"))
            assertFalse(draft.isDirty)
            assertTrue(app.saver.save(draft.id, draft.document.text) is SaveResult.Saved)

            val expected = "\uFEFFa\r\nc\r\n"
            val saved = app.saver.saveAs(draft.id, "a\nc\n", pathOf("docs", "new.txt")) as SaveResult.Saved
            assertEquals(expected, served.resolve("docs/new.txt").readText())
            assertEquals(sha256Of(expected.toByteArray()), saved.draft.baselineSha256)
            assertEquals("\uFEFFa\r\nb\r\n", file.readText())
            assertEquals(RemotePath(listOf("docs", "new.txt")), saved.draft.path)
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}, {1}")
        fun settings() = MiniserveVersion.entries.flatMap { version ->
            listOf("error", "overwrite", "rename").map { arrayOf<Any>(version, it) }
        }
    }
}
