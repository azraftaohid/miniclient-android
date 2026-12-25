package me.azraftaohid.miniclient.editing

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.FakeMiniserve.Duplicates
import me.azraftaohid.miniclient.editing.SaveResult.SaveAsOnly.Reason
import me.azraftaohid.miniclient.protocol.ServerAccess
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.file
import me.azraftaohid.miniclient.protocol.redirect
import me.azraftaohid.miniclient.protocol.serverErrorOf
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The normal save in Blueprint section 3.6, with everything that can happen in between. */
class DocumentSaverTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val nas = FakeMiniserve()
    private val web = quickWebServer(nas)
    private lateinit var app: SaveSetup

    @Before
    fun start() {
        web.start()
        app = SaveSetup(folder.root)
        runBlocking { app.addServer(web.address()) }
    }

    @After
    fun stop() {
        app.close()
        web.close()
    }

    private fun path(name: String) = RemotePath(listOf(name))

    /** Opens a file that is on the server, and forgets the requests for that. */
    private suspend fun edit(name: String): Draft = app.edit(path(name)).also { nas.log.clear() }

    private fun SaveResult.draft(): Draft = (this as SaveResult.Saved).draft

    /** Runs [action] once, just before the server acts on the first request that is [request]. */
    private fun once(request: String, action: () -> Unit) {
        var isDone = false
        nas.before = {
            if (it == request && !isDone) {
                isDone = true
                action()
            }
        }
    }

    /** Holds back the first request that is [request], from when the server has received it until [goOn]. */
    private inner class Pause(request: String) {
        private val reached = CountDownLatch(1)
        private val released = CountDownLatch(1)

        init {
            once(request) {
                reached.countDown()
                released.awaitOrFail()
            }
        }

        fun awaitRequest() = reached.awaitOrFail()

        fun goOn() = released.countDown()

        private fun CountDownLatch.awaitOrFail() = check(await(10, TimeUnit.SECONDS)) { "Not within 10 seconds" }
    }

    // The four steps

    @Test
    fun `a save checks, uploads and reads the result back`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        val saved = app.saver.save(draft.id, "new").draft()

        assertEquals(listOf("list", "read a.txt", "upload a.txt", "read a.txt"), nas.log)
        assertEquals("new", nas.files["a.txt"])
        assertEquals(draft.path, saved.path)
        assertEquals(sha256Of("new".toByteArray()), saved.baselineSha256)
        assertFalse(saved.isDirty)
        assertNull(saved.activeSave)
        assertEquals(saved, app.storedDraft(draft.id))
    }

    @Test
    fun `the draft is on the disk before any network use`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        val stored = mutableListOf<Draft?>()
        nas.before = { stored += runBlocking { app.storedDraft(draft.id) } }
        app.saver.save(draft.id, "new")

        assertEquals(listOf("new", "new", "new", "new"), stored.map { it?.document?.text })
        assertTrue(stored.all { it?.isDirty == true })
        // The upload is recorded before it starts, in case the app is killed.
        val progress = ActiveSave(
            SaveStep.UPLOAD, draft.path, sha256Of("new".toByteArray()), draft.baselineSha256,
            expectedCopy = path("a-1.txt"),
        )
        assertEquals(listOf(null, null, progress, progress), stored.map { it?.activeSave })
    }

    @Test
    fun `nothing is sent if the draft cannot be stored`() {
        nas.files["a.txt"] = "old"
        val draft = runInTime { edit("a.txt") }
        folder.root.resolve("drafts/${draft.id}/draft.json.tmp/x").mkdirs()
        assertEquals(ServerError.CannotStore, serverErrorOf { app.saver.save(draft.id, "new") })
        assertEquals(emptyList<String>(), nas.log)
    }

    @Test
    fun `text that the server already has is not uploaded`() = runInTime {
        nas.files["a.txt"] = "same"
        val draft = edit("a.txt")
        assertFalse(app.saver.save(draft.id, "same").draft().isDirty)

        // Somebody else made the same change.
        nas.files["a.txt"] = "new"
        val saved = app.saver.save(draft.id, "new").draft()
        assertEquals(sha256Of("new".toByteArray()), saved.baselineSha256)
        assertEquals(emptyList<String>(), nas.uploads)
    }

    @Test
    fun `line endings and the byte order mark stay`() = runInTime {
        nas.files["a.txt"] = "\uFEFFa\r\nb\r\n"
        val draft = edit("a.txt")
        assertEquals("a\nb\n", draft.document.text)
        app.saver.save(draft.id, "a\nb\n").draft()
        assertEquals(emptyList<String>(), nas.uploads)
        app.saver.save(draft.id, "a\nc\n").draft()
        assertEquals("\uFEFFa\r\nc\r\n", nas.files["a.txt"])
    }

    @Test
    fun `every open view of the folder hears of an upload`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        val change = async(start = CoroutineStart.UNDISPATCHED) { app.files.changedFolders.first() }
        app.saver.save(draft.id, "new")
        assertEquals(RemoteRef("a", RemotePath.ROOT), change.await())
    }

    // Changes by others (EDIT-10)

    @Test
    fun `a file that somebody changed is not overwritten without asking`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        nas.files["a.txt"] = "theirs"
        val changed = app.saver.save(draft.id, "mine")
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf("theirs")), changed)
        assertEquals("theirs", nas.files["a.txt"])
        assertEquals("mine", app.storedDraft(draft.id)?.document?.text)
        assertEquals("The question comes back", changed, app.saver.save(draft.id, "mine"))
        assertEquals(emptyList<String>(), nas.uploads)

        // The user agreed to replace that version, but not one that they have never seen.
        nas.files["a.txt"] = "theirs again"
        val again = app.saver.overwrite(draft.id, "mine", changed as SaveResult.Conflict)
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf("theirs again")), again)
        assertEquals("theirs again", nas.files["a.txt"])

        app.saver.overwrite(draft.id, "mine", again as SaveResult.Conflict).draft()
        assertEquals("mine", nas.files["a.txt"])
        // From now on, this is the version that the next save expects.
        app.saver.save(draft.id, "mine too").draft()
        assertEquals("mine too", nas.files["a.txt"])
    }

    @Test
    fun `a file that was deleted is created again only after asking`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        nas.files.remove("a.txt")
        val missing = app.saver.save(draft.id, "new")
        assertEquals(SaveResult.MissingOnServer(draft.path), missing)
        assertTrue(nas.files.isEmpty())

        app.saver.overwrite(draft.id, "new", missing as SaveResult.Conflict).draft()
        assertEquals("new", nas.files["a.txt"])
    }

    @Test
    fun `a file that somebody replaces right after the upload is not taken for saved`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        nas.answer = { action, response -> response.also { if (action.startsWith("upload")) nas.files["a.txt"] = "theirs" } }
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf("theirs")), app.saver.save(draft.id, "mine"))
        val stored = requireNotNull(app.storedDraft(draft.id))
        assertTrue(stored.isDirty)
        assertNull(stored.activeSave)
    }

    /** Android can freeze the app while it waits for the file, and the answer is still there hours later. */
    @Test
    fun `a file that was compared long ago is not overwritten`() {
        nas.files["a.txt"] = "old"
        val draft = runInTime { edit("a.txt") }
        app.hoursUntilNow = 1
        once("read a.txt") { app.hoursUntilNow = 0 }
        assertEquals(ServerError.ConnectionLost, serverErrorOf { app.saver.save(draft.id, "new") })
        assertEquals(emptyList<String>(), nas.uploads)

        nas.files["a.txt"] = "theirs"
        val changed = SaveResult.RemoteChanged(draft.path, versionOf("theirs"))
        assertEquals(changed, runInTime { app.saver.save(draft.id, "new") })
    }

    /** The list of a large folder can take long. */
    @Test
    fun `the look at the file has to be recent, not the list`() {
        nas.files["a.txt"] = "old"
        val draft = runInTime { edit("a.txt") }
        val newDraft = runInTime { app.createNew(path("b.txt")) }
        fun saveAfterSlowList(id: String): SaveResult {
            app.hoursUntilNow = 1
            once("list") { app.hoursUntilNow = 0 }
            return runInTime { app.saver.save(id, "new") }
        }
        assertTrue(saveAfterSlowList(draft.id) is SaveResult.Saved)
        assertTrue(saveAfterSlowList(newDraft.id) is SaveResult.Saved)
        assertEquals(mapOf("a.txt" to "new", "b.txt" to "new"), nas.files.toMap())
    }

    /** On a disk that does not tell upper from lower case, the list has only `Notes.md` (`INV-22`). */
    @Test
    fun `a new file never replaces one that the list does not show`() {
        nas.files["Notes.md"] = "theirs"
        nas.instead = { if (it == "read notes.md") file("theirs") else null }
        val draft = runInTime { app.createNew(path("notes.md")) }
        val result = runInTime { app.saver.save(draft.id, "mine") }
        assertFalse("$result", result is SaveResult.Saved)
        assertEquals(emptyList<String>(), nas.uploads)
        assertEquals(mapOf("Notes.md" to "theirs"), nas.files.toMap())
    }

    @Test
    fun `a file that is too large to compare is never replaced`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        nas.files["a.txt"] = "x".repeat(4 * 1024 * 1024 + 1)
        assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.TOO_LARGE), app.saver.save(draft.id, "new"))
        assertEquals(emptyList<String>(), nas.uploads)
    }

    // New files and Save As (EDIT-09)

    @Test
    fun `a new file is created`() = runInTime {
        val draft = app.createNew(path("a.txt"))
        val saved = app.saver.save(draft.id, "new").draft()
        assertEquals("new", nas.files["a.txt"])
        assertFalse(saved.isNewFile)
        assertFalse(saved.isDirty)
        // Editing on is an ordinary save.
        app.saver.save(draft.id, "newer").draft()
        assertEquals("newer", nas.files["a.txt"])
    }

    @Test
    fun `after a name conflict only the new name is replaced`() = runInTime {
        nas.files["a.txt"] = "original"
        nas.files["b.txt"] = "other"
        val draft = edit("a.txt")
        val taken = app.saver.saveAs(draft.id, "mine", path("b.txt"))
        assertEquals(SaveResult.NameTaken(path("b.txt"), versionOf("other")), taken)
        assertEquals(emptyList<String>(), nas.uploads)
        val stored = requireNotNull(app.storedDraft(draft.id))
        assertEquals(draft.path, stored.path)
        assertEquals(draft.baselineSha256, stored.baselineSha256)

        val saved = app.saver.overwrite(draft.id, "mine", taken as SaveResult.Conflict).draft()
        assertEquals(mapOf("a.txt" to "original", "b.txt" to "mine"), nas.files.toMap())
        assertEquals(path("b.txt"), saved.path)
        app.saver.save(draft.id, "mine 2").draft()
        assertEquals(mapOf("a.txt" to "original", "b.txt" to "mine 2"), nas.files.toMap())
    }

    @Test
    fun `without overwriting, the guarded replace is about the new name too`() = runInTime {
        nas.duplicates = Duplicates.ERROR
        nas.files["a.txt"] = "original"
        nas.files["b.txt"] = "other"
        val draft = edit("a.txt")
        val taken = app.saver.saveAs(draft.id, "mine", path("b.txt")) as SaveResult.Conflict
        assertEquals(
            SaveResult.NeedsGuardedReplace(path("b.txt"), versionOf("other")),
            app.saver.overwrite(draft.id, "mine", taken),
        )
        val stored = requireNotNull(app.storedDraft(draft.id))
        assertEquals(draft.path to null, stored.path to stored.activeSave)
        assertEquals(mapOf("a.txt" to "original", "b.txt" to "other"), nas.files.toMap())
    }

    @Test
    fun `a file that appears during the save is not replaced without asking`() = runInTime {
        nas.duplicates = Duplicates.ERROR
        val draft = app.createNew(path("a.txt"))
        once("upload a.txt") { nas.files["a.txt"] = "theirs" }
        assertEquals(SaveResult.NameTaken(draft.path, versionOf("theirs")), app.saver.save(draft.id, "mine"))
        assertEquals("theirs", nas.files["a.txt"])
    }

    @Test
    fun `a folder with the same name is never replaced`() = runInTime {
        nas.duplicates = Duplicates.ERROR
        nas.folders += "docs"
        val draft = app.createNew(path("docs"))
        assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.FOLDER), app.saver.save(draft.id, "new"))
        assertEquals(emptyList<String>(), nas.uploads)
    }

    // Symlinks and permissions

    @Test
    fun `a known symlink offers only Save As`() = runInTime {
        nas.files["link.txt"] = "old"
        nas.symlinks += "link.txt"
        val draft = edit("link.txt")
        assertTrue(draft.isSymlink)
        val expected = SaveResult.SaveAsOnly(draft.path, Reason.SYMLINK)
        assertEquals(expected, app.saver.save(draft.id, "new"))

        // Also after a question, and if the server has stopped marking links.
        nas.files["link.txt"] = "theirs"
        assertEquals(expected, app.saver.overwrite(draft.id, "new", SaveResult.RemoteChanged(draft.path, versionOf("theirs"))))
        nas.symlinks.clear()
        assertEquals(expected, app.saver.save(draft.id, "new"))
        assertEquals(emptyList<String>(), nas.uploads)

        val saved = app.saver.saveAs(draft.id, "new", path("b.txt")).draft()
        assertFalse(saved.isSymlink)
        app.saver.save(draft.id, "newer").draft()
        assertEquals(mapOf("b.txt" to "newer", "link.txt" to "theirs"), nas.files.toMap())
    }

    @Test
    fun `without delete permission a refused save offers only Save As`() = runInTime {
        nas.duplicates = Duplicates.ERROR
        nas.canDelete = false
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.CANNOT_DELETE), app.saver.save(draft.id, "new"))
        nas.canDelete = true
        assertEquals(SaveResult.NeedsGuardedReplace(draft.path, versionOf("old")), app.saver.save(draft.id, "new"))
        assertEquals("old", nas.files["a.txt"])
        assertTrue(requireNotNull(app.storedDraft(draft.id)).isDirty)
    }

    // Renamed copies (EDIT-02)

    @Test
    fun `an unrelated file is never mistaken for the renamed copy`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["report.txt"] = "old"
        // It has a fitting name and the same content, but it was there before.
        nas.files["report-1.txt"] = "new"
        val draft = edit("report.txt")
        once("upload report.txt") {
            // These appear during the save, and even have the same content.
            for (name in listOf("report-final.txt", "report-01.txt", "report-2.txt.bak", "my report-3.txt")) nas.files[name] = "new"
            // This one has a fitting name.
            nas.files["report-7.txt"] = "something else"
        }
        val result = app.saver.save(draft.id, "new")
        assertEquals(SaveResult.StoredAsRenamedCopy(draft.path, versionOf("old"), path("report-2.txt"), canDelete = true), result)
        assertFalse("Its name alone rules it out", "read report-final.txt" in nas.log)
        assertEquals("old", nas.files["report.txt"])

        val stored = requireNotNull(app.storedDraft(draft.id))
        assertEquals(draft.path, stored.path)
        assertTrue(stored.isDirty)
        assertEquals(
            ActiveSave(SaveStep.RENAMED, draft.path, sha256Of("new".toByteArray()), draft.baselineSha256, path("report-2.txt")),
            stored.activeSave,
        )
        assertEquals(
            SaveResult.NeedsGuardedReplace(draft.path, versionOf("old"), copy = path("report-2.txt")),
            (result as SaveResult.StoredAsRenamedCopy).replaceOriginal(),
        )
    }

    @Test
    fun `if several files could be the copy, the user is told that nobody knows`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["report.txt"] = "old"
        val draft = edit("report.txt")
        once("upload report.txt") { nas.files["report-1.txt"] = "new" }
        assertEquals(SaveResult.StoredUnderUnknownName(draft.path), app.saver.save(draft.id, "new"))
        assertEquals(setOf("report.txt", "report-1.txt", "report-2.txt"), nas.files.keys.toSet())
        val stored = requireNotNull(app.storedDraft(draft.id))
        assertTrue(stored.isDirty)
        assertNull(stored.activeSave)
    }

    @Test
    fun `if no file can be the copy, the user is told that nobody knows`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["report.txt"] = "old"
        val draft = edit("report.txt")
        nas.answer = { action, response ->
            // Somebody moves the copy away at once, and adds a file of their own.
            if (action.startsWith("upload")) nas.files["report-final.txt"] = requireNotNull(nas.files.remove("report-1.txt"))
            response
        }
        assertEquals(SaveResult.StoredUnderUnknownName(draft.path), app.saver.save(draft.id, "new"))
    }

    @Test
    fun `an unanswered question about a copy comes back without another upload`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        val question = app.saver.save(draft.id, "new")
        assertEquals(question, app.saver.save(draft.id, "new"))
        assertEquals(1, nas.uploads.size)

        // Somebody changes the original in the meantime, and the user agrees to replace that too.
        nas.files["a.txt"] = "theirs"
        val changed = app.saver.save(draft.id, "new")
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf("theirs")), changed)
        assertEquals(
            SaveResult.StoredAsRenamedCopy(draft.path, versionOf("theirs"), path("a-1.txt"), canDelete = true),
            app.saver.overwrite(draft.id, "new", changed as SaveResult.Conflict),
        )
        assertEquals(sha256Of("theirs".toByteArray()), app.storedDraft(draft.id)?.activeSave?.originalSha256)
        assertEquals(mapOf("a.txt" to "theirs", "a-1.txt" to "new"), nas.files.toMap())
    }

    @Test
    fun `a copy that does not hold the text any more is not offered again`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        fun copyOf(result: SaveResult) = (result as SaveResult.StoredAsRenamedCopy).copyPath.name
        assertEquals("a-1.txt", copyOf(app.saver.save(draft.id, "new")))
        assertEquals("a-2.txt", copyOf(app.saver.save(draft.id, "newer")))
        nas.files["a-2.txt"] = "theirs"
        assertEquals("a-3.txt", copyOf(app.saver.save(draft.id, "newer")))
        nas.files.remove("a-3.txt")
        assertEquals("a-3.txt", copyOf(app.saver.save(draft.id, "newer")))
        assertEquals(
            mapOf("a.txt" to "old", "a-1.txt" to "new", "a-2.txt" to "theirs", "a-3.txt" to "newer"), nas.files.toMap(),
        )
    }

    @Test
    fun `keeping both continues with the copy`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        app.saver.save(draft.id, "new")
        app.drafts.updateText(draft.id, "newer")

        val kept = requireNotNull(app.saver.keepCopy(draft.id))
        assertEquals(path("a-1.txt"), kept.path)
        assertEquals(sha256Of("new".toByteArray()), kept.baselineSha256)
        assertNull(kept.activeSave)
        assertTrue("The text was changed after the save", kept.isDirty)

        nas.duplicates = Duplicates.OVERWRITE
        app.saver.save(draft.id, "newer").draft()
        assertEquals(mapOf("a.txt" to "old", "a-1.txt" to "newer"), nas.files.toMap())
    }

    /** The question can stay open for hours. When the editor closes, only a draft with changes stays on the phone. */
    @Test
    fun `a copy that is gone or changed is not called saved`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        for (change in listOf(null, "theirs")) {
            nas.clear()
            nas.files["a.txt"] = "old"
            val draft = edit("a.txt")
            app.saver.save(draft.id, "new")
            nas.change("a-1.txt", change)
            val kept = requireNotNull(app.saver.keepCopy(draft.id))
            assertEquals(path("a-1.txt") to true, kept.path to kept.isDirty)
            val result = app.saver.save(draft.id, "new")
            if (change == null) {
                assertEquals("new", nas.files["a-1.txt"])
            } else {
                assertEquals(SaveResult.NameTaken(kept.path, versionOf(change)), result)
            }
        }
    }

    @Test
    fun `deleting the copy keeps the original and the draft`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        nas.files["a-1.txt"] = "unrelated"
        val draft = edit("a.txt")
        app.saver.save(draft.id, "new")
        nas.log.clear()

        assertTrue(app.saver.deleteCopy(draft.id))
        assertEquals(mapOf("a.txt" to "old", "a-1.txt" to "unrelated"), nas.files.toMap())
        val stored = requireNotNull(app.storedDraft(draft.id))
        assertEquals(draft.path to "new", stored.path to stored.document.text)
        assertTrue(stored.isDirty)
        assertNull(stored.activeSave)

        // There is no copy any more, so nothing else can be deleted (INV-12).
        assertTrue(app.saver.deleteCopy(draft.id))
        assertEquals(listOf("list", "read a-2.txt", "delete a-2.txt"), nas.log)
    }

    @Test
    fun `the copy stays if somebody has deleted the original`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        app.saver.save(draft.id, "new")
        nas.files.remove("a.txt")
        assertFalse(app.saver.deleteCopy(draft.id))
        assertEquals("It is the only complete file", mapOf("a-1.txt" to "new"), nas.files.toMap())
        // The draft has not forgotten it.
        val missing = app.saver.save(draft.id, "new") as SaveResult.MissingOnServer
        app.saver.overwrite(draft.id, "new", missing)
        assertEquals(mapOf("a.txt" to "new"), nas.files.toMap())
    }

    @Test
    fun `a copy that has become a link is not deleted`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        app.saver.save(draft.id, "new")
        // miniserve would delete the file behind it.
        nas.symlinks += "a-1.txt"
        assertFalse(app.saver.deleteCopy(draft.id))
        assertEquals(mapOf("a.txt" to "old", "a-1.txt" to "new"), nas.files.toMap())
    }

    @Test
    fun `copies that nobody has decided about are named after the next successful save`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        fun leftoversOf(result: SaveResult) = (result as SaveResult.Saved).leftovers.map { it.name }

        // The user goes on typing instead of answering, and somebody deletes one of the copies.
        for (text in listOf("1", "2", "3")) app.saver.save(draft.id, text)
        nas.files.remove("a-1.txt")
        assertEquals(listOf("a-1.txt", "a-2.txt"), app.storedDraft(draft.id)?.leftovers?.map { it.name })

        assertEquals(listOf("a-2.txt", "a-3.txt"), leftoversOf(app.saver.saveAs(draft.id, "3", path("b.txt"))))
        assertEquals(setOf("a.txt", "a-2.txt", "a-3.txt", "b.txt"), nas.files.keys.toSet())
        // Nobody knows whether the user has seen this, until the editor says so.
        val saved = app.saver.saveAs(draft.id, "4", path("c.txt")) as SaveResult.Saved
        assertEquals(listOf("a-2.txt", "a-3.txt"), leftoversOf(saved))
        app.saver.forgetLeftovers(draft.id, saved.leftovers)
        assertEquals(emptyList<String>(), leftoversOf(app.saver.saveAs(draft.id, "5", path("d.txt"))))

        // A copy that has become the document is not left behind.
        val other = edit("a.txt")
        for (text in listOf("6", "7")) app.saver.save(other.id, text)
        val copy = requireNotNull(app.storedDraft(other.id)).leftovers.single()
        assertEquals(listOf("a-4.txt"), leftoversOf(app.saver.saveAs(other.id, "6", copy)))
    }

    @Test
    fun `a copy that the user has decided about is not named`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val kept = edit("a.txt")
        app.saver.save(kept.id, "new")
        app.saver.keepCopy(kept.id)
        val saved = app.saver.saveAs(kept.id, "newer", path("b.txt")) as SaveResult.Saved
        assertEquals("The user wanted to keep it", emptyList<RemotePath>(), saved.leftovers)

        val deleted = edit("a.txt")
        app.saver.save(deleted.id, "new")
        app.saver.deleteCopy(deleted.id)
        assertEquals(emptyList<RemotePath>(), (app.saver.save(deleted.id, "old") as SaveResult.Saved).leftovers)
    }

    @Test
    fun `a copy takes the place of a file that was deleted, if the user agrees`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        app.saver.save(draft.id, "new")
        nas.files.remove("a.txt")
        val missing = app.saver.save(draft.id, "new")
        assertEquals(SaveResult.MissingOnServer(draft.path), missing)
        assertEquals(mapOf("a-1.txt" to "new"), nas.files.toMap())

        // Nothing has to be deleted for that, so there is no second question.
        val saved = app.saver.overwrite(draft.id, "new", missing as SaveResult.Conflict) as SaveResult.Saved
        assertEquals(emptyList<RemotePath>(), saved.leftovers)
        assertEquals(mapOf("a.txt" to "new"), nas.files.toMap())
    }

    @Test
    fun `a copy that somebody changed or deleted is left alone`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        app.saver.save(draft.id, "new")
        nas.files["a-1.txt"] = "theirs"
        assertFalse(app.saver.deleteCopy(draft.id))
        assertEquals("theirs", nas.files["a-1.txt"])

        app.saver.save(draft.id, "new")
        nas.files.remove("a-2.txt")
        assertTrue(app.saver.deleteCopy(draft.id))
        assertFalse(nas.log.any { it.startsWith("delete") })
    }

    @Test
    fun `only the copy of a renamed upload can be kept or deleted`() = runInTime {
        nas.files["a.txt"] = "old"
        nas.files["b.txt"] = "new"
        val draft = edit("a.txt")
        val upload = ActiveSave(SaveStep.UPLOAD, draft.path, sha256Of("new".toByteArray()), draft.baselineSha256, path("b.txt"))
        app.drafts.update(draft.id) { it.copy(activeSave = upload) }
        app.saver.deleteCopy(draft.id)
        assertEquals(draft.path, app.saver.keepCopy(draft.id)?.path)
        assertEquals(emptyList<String>(), nas.log)
    }

    // Lost and false answers (INV-14)

    @Test
    fun `an answer that is not from miniserve is never taken for success`() {
        nas.files["a.txt"] = "old"
        val draft = runInTime { edit("a.txt") }
        // A login page takes the place of the upload, and nothing is stored.
        for (answer in listOf(redirect("/login"), redirect("/", code = 303), MockResponse(body = "Welcome"))) {
            nas.answer = { action, response ->
                if (action.startsWith("upload")) answer.also { nas.files["a.txt"] = "old" } else response
            }
            assertEquals(ServerError.NotConfirmed, serverErrorOf { app.saver.save(draft.id, "new") })
        }
        assertTrue(runInTime { requireNotNull(app.storedDraft(draft.id)) }.isDirty)
    }

    @Test
    fun `a save whose answer is lost succeeds if the file has the text`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        nas.answer = { action, response -> if (action.startsWith("upload")) lostAnswer() else response }
        assertFalse(app.saver.save(draft.id, "new").draft().isDirty)
        assertEquals(1, nas.uploads.size)
    }

    @Test
    fun `a renamed copy is found although the answer was lost`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        nas.answer = { action, response -> if (action.startsWith("upload")) lostAnswer() else response }
        assertEquals(
            SaveResult.StoredAsRenamedCopy(draft.path, versionOf("old"), path("a-1.txt"), canDelete = true),
            app.saver.save(draft.id, "new"),
        )
    }

    @Test
    fun `a renamed copy is found although the app was killed before the answer`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        nas.files["a-1.txt"] = "unrelated"
        val draft = edit("a.txt")
        suspend fun killDuringUpload() {
            nas.files["a-2.txt"] = "new"
            val upload = ActiveSave(
                SaveStep.UPLOAD, draft.path, sha256Of("new".toByteArray()), draft.baselineSha256,
                expectedCopy = path("a-2.txt"),
            )
            app.drafts.update(draft.id) { it.copy(activeSave = upload) }
        }
        killDuringUpload()
        val question = SaveResult.StoredAsRenamedCopy(draft.path, versionOf("old"), path("a-2.txt"), canDelete = true)
        assertEquals(question, app.saver.save(draft.id, "new"))
        assertEquals("A second copy is not needed", emptyList<String>(), nas.uploads)

        // After any other save, the user hears of it.
        killDuringUpload()
        val saved = app.saver.saveAs(draft.id, "newer", path("b.txt")) as SaveResult.Saved
        assertEquals(listOf(path("a-2.txt")), saved.leftovers)

        // But this name says nothing if the file holds something else.
        killDuringUpload()
        app.saver.forgetLeftovers(draft.id, saved.leftovers)
        nas.files["a-2.txt"] = "theirs"
        assertEquals(emptyList<RemotePath>(), (app.saver.save(draft.id, "newer") as SaveResult.Saved).leftovers)
    }

    @Test
    fun `a renamed copy is not forgotten if the next save has no connection either`() {
        nas.duplicates = Duplicates.RENAME
        nas.files["a.txt"] = "old"
        val draft = runInTime { edit("a.txt") }
        nas.answer = { _, response -> if (nas.uploads.isEmpty()) response else lostAnswer() }
        assertEquals(ServerError.ConnectionLost, serverErrorOf { app.saver.save(draft.id, "first") })
        nas.answer = { action, response -> if (action == "read a-1.txt") lostAnswer() else response }
        assertEquals(ServerError.ConnectionLost, serverErrorOf { app.saver.save(draft.id, "second") })
        assertEquals(1, nas.uploads.size)

        nas.answer = { _, response -> response }
        val saved = runInTime { app.saver.saveAs(draft.id, "second", path("b.txt")) } as SaveResult.Saved
        assertEquals(listOf(path("a-1.txt")), saved.leftovers)
    }

    @Test
    fun `an own upload whose answer was lost is not a change by somebody else`() {
        nas.files["a.txt"] = "old"
        val draft = runInTime { edit("a.txt") }
        // The connection breaks after the server has stored the text, and stays broken.
        nas.answer = { _, response -> if (nas.uploads.isEmpty()) response else lostAnswer() }
        serverErrorOf { app.saver.save(draft.id, "first") }
        assertEquals("first", nas.files["a.txt"])
        val interrupted = runInTime { requireNotNull(app.storedDraft(draft.id)) }
        assertTrue(interrupted.isDirty)
        assertEquals(SaveStep.UPLOAD, interrupted.activeSave?.step)

        nas.answer = { _, response -> response }
        runInTime {
            // The user has typed on, and the app may have been killed in between.
            app.saver.save(draft.id, "second").draft()
            assertEquals("second", nas.files["a.txt"])

            nas.files["a.txt"] = "first"
            assertEquals(SaveResult.RemoteChanged(draft.path, versionOf("first")), app.saver.save(draft.id, "third"))
        }
    }

    @Test
    fun `a Save As whose answer was lost does not ask about its own upload`() {
        nas.files["a.txt"] = "old"
        val draft = runInTime { edit("a.txt") }
        nas.answer = { _, response -> if (nas.uploads.isEmpty()) response else lostAnswer() }
        serverErrorOf { app.saver.saveAs(draft.id, "first", path("b.txt")) }
        assertEquals("first", nas.files["b.txt"])
        assertEquals("Not known to have succeeded", draft.path, runInTime { app.storedDraft(draft.id) }?.path)

        nas.answer = { _, response -> response }
        val saved = runInTime { app.saver.saveAs(draft.id, "second", path("b.txt")).draft() }
        assertEquals(path("b.txt"), saved.path)
        assertEquals(mapOf("a.txt" to "old", "b.txt" to "second"), nas.files.toMap())
    }

    @Test
    fun `a refused upload is reported with the server's reason`() {
        nas.files["a.txt"] = "old"
        val draft = runInTime { edit("a.txt") }
        nas.answer = { action, response ->
            if (action.startsWith("upload")) {
                nas.files["a.txt"] = "old"
                MockResponse.Builder().code(403).setHeader("Content-Type", "text/plain")
                    .body("Upload not allowed to this directory").build()
            } else {
                response
            }
        }
        val error = serverErrorOf { app.saver.save(draft.id, "new") }
        assertEquals(ServerError.Http(403, "Upload not allowed to this directory"), error)
    }

    // Independence from screens and from each other (INV-16, EDIT-08)

    @Test
    fun `two overlapping saves never affect each other`() = runInTime {
        nas.files["apple.txt"] = "apple"
        nas.files["banana.txt"] = "banana"
        val apple = app.edit(path("apple.txt"))
        val banana = app.edit(path("banana.txt"))
        // Every request waits until the other save has sent the same one, so the saves overlap all the time.
        val barrier = CyclicBarrier(2)
        nas.before = { barrier.await(10, TimeUnit.SECONDS) }

        val (first, second) = awaitAll(
            async(Dispatchers.Default) { app.saver.save(apple.id, "apple 2") },
            async(Dispatchers.Default) { app.saver.save(banana.id, "banana 2") },
        )
        assertEquals(mapOf("apple.txt" to "apple 2", "banana.txt" to "banana 2"), nas.files.toMap())
        for ((draft, result, text) in listOf(Triple(apple, first, "apple 2"), Triple(banana, second, "banana 2"))) {
            val saved = result.draft()
            assertEquals(draft.id to draft.path, saved.id to saved.path)
            assertEquals(sha256Of(text.toByteArray()), saved.baselineSha256)
            assertEquals(saved, app.storedDraft(draft.id))
        }
    }

    @Test
    fun `another file can be saved and the text changed while a slow save is running`() = runInTime {
        nas.files["apple.txt"] = "apple"
        nas.files["banana.txt"] = "banana"
        val apple = app.edit(path("apple.txt"))
        val upload = Pause("upload apple.txt")
        val slow = async(Dispatchers.Default) { app.saver.save(apple.id, "apple 2") }
        upload.awaitRequest()
        val banana = app.edit(path("banana.txt"))
        app.saver.save(banana.id, "banana 2").draft()
        app.drafts.updateText(apple.id, "apple 3")
        upload.goOn()

        val saved = slow.await().draft()
        assertEquals(mapOf("apple.txt" to "apple 2", "banana.txt" to "banana 2"), nas.files.toMap())
        assertEquals("apple 3", saved.document.text)
        assertEquals(sha256Of("apple 2".toByteArray()), saved.baselineSha256)
        assertTrue("The newer text is not on the server", saved.isDirty)
        assertFalse(requireNotNull(app.storedDraft(banana.id)).isDirty)
    }

    @Test
    fun `closing the editor does not stop its save`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        // Before the upload, which the server would finish by itself.
        val read = Pause("read a.txt")
        val editor = launch(Dispatchers.Default) { app.saver.save(draft.id, "new") }
        read.awaitRequest()
        editor.cancelAndJoin()
        read.goOn()
        // Nobody asks for the result, but the draft shows it.
        while (requireNotNull(app.storedDraft(draft.id)).isDirty) delay(10)
        assertEquals("new", nas.files["a.txt"])
        assertEquals(listOf("list", "read a.txt", "upload a.txt", "read a.txt"), nas.log)
    }

    @Test
    fun `saves of one draft run one after the other, and the last one wins`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        // The calls come from one thread, as they do from a screen, and none waits for the one before.
        List(5) { async(start = CoroutineStart.UNDISPATCHED) { app.saver.save(draft.id, "text $it").draft() } }.awaitAll()
        assertEquals("text 4", nas.files["a.txt"])
        val stored = requireNotNull(app.storedDraft(draft.id))
        assertEquals("text 4", stored.document.text)
        assertFalse(stored.isDirty)
        assertEquals(List(5) { listOf("list", "read a.txt", "upload a.txt", "read a.txt") }.flatten(), nas.log)
    }

    @Test
    fun `text that is typed while a save waits for another one is not lost`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        val upload = Pause("upload a.txt")
        val first = async(Dispatchers.Default) { app.saver.save(draft.id, "1") }
        upload.awaitRequest()
        val second = async(start = CoroutineStart.UNDISPATCHED) { app.saver.save(draft.id, "2") }
        // Its text is safe at once, and not only when its turn comes.
        while (app.storedDraft(draft.id)?.document?.text != "2") delay(10)
        app.drafts.updateText(draft.id, "3")
        upload.goOn()

        first.await()
        val saved = second.await().draft()
        assertEquals("Exactly what the user saved", "2", nas.files["a.txt"])
        assertEquals("3", saved.document.text)
        assertTrue(saved.isDirty)
        assertEquals(saved, app.storedDraft(draft.id))
    }

    @Test
    fun `a draft that is deleted during its save is not uploaded and does not come back`() = runInTime {
        nas.files["a.txt"] = "old"
        val draft = edit("a.txt")
        once("read a.txt") { runBlocking { app.drafts.delete(draft.id) } }
        assertEquals(SaveResult.DraftDeleted, app.saver.save(draft.id, "new"))
        assertEquals(emptyList<String>(), nas.uploads)
        assertEquals(SaveResult.DraftDeleted, app.saver.save(draft.id, "new"))
        assertNull(app.saver.keepCopy(draft.id))
        assertNull(app.storedDraft(draft.id))
    }

    @Test
    fun `a running save brings nothing of a deleted server back`() = runInTime {
        nas.files["a.txt"] = "old"
        // At every request of the save.
        for (step in 0..3) {
            app.addServer(web.address())
            nas.files["a.txt"] = "old"
            val draft = edit("a.txt")
            val client = app.clients.clientFor(ServerAccess(web.address()))
            nas.before = { if (nas.log.size == step + 1) runBlocking { app.remover.remove("a") } }
            assertEquals(SaveResult.DraftDeleted, app.saver.save(draft.id, "new"))
            nas.before = {}
            assertEquals(step + 1, nas.log.size)
            assertEquals(emptyList<File>(), folder.root.resolve(DraftStore.PATH).listFiles()?.toList())
            assertNotSame(client, app.clients.clientFor(ServerAccess(web.address())))
        }
    }
}
