package me.azraftaohid.miniclient.editing

import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.FakeMiniserve.Duplicates
import me.azraftaohid.miniclient.editing.SaveResult.SaveAsOnly.Reason
import me.azraftaohid.miniclient.editing.SaveStep.CHECK_ORIGINAL
import me.azraftaohid.miniclient.editing.SaveStep.DELETE_COPY
import me.azraftaohid.miniclient.editing.SaveStep.DELETE_ORIGINAL
import me.azraftaohid.miniclient.editing.SaveStep.RENAMED
import me.azraftaohid.miniclient.editing.SaveStep.UPLOAD_COPY
import me.azraftaohid.miniclient.editing.SaveStep.UPLOAD_REPLACEMENT
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.serverErrorOf
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The guarded replace in Blueprint section 3.6 (`EDIT-01`): every step, every reason to stop, and every state in which
 * a kill can leave the server and the draft.
 */
class GuardedReplaceTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val nas = FakeMiniserve()
    private val web = quickWebServer(nas)
    private lateinit var app: SaveSetup

    /** Deletes that no test may ever see (`INV-12`, `INV-13`). */
    private val losses: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val hooks: MutableList<Pair<String, () -> Unit>> = Collections.synchronizedList(mutableListOf())

    @Before
    fun start() {
        nas.duplicates = Duplicates.ERROR
        nas.before = { action ->
            if (action.startsWith("delete ")) watchDelete(action.removePrefix("delete "))
            hooks.find { it.first == action.plain() }?.let {
                hooks -= it
                it.second()
            }
        }
        web.start()
        app = SaveSetup(folder.root)
        runBlocking { app.addServer(web.address()) }
    }

    @After
    fun stop() {
        app.close()
        web.close()
        assertEquals(emptyList<String>(), losses)
    }

    private fun watchDelete(name: String) {
        val isAlone = nas.files.none { it.key != name && it.value == NEW }
        when (nas.files[name]) {
            THEIRS -> losses += "deleted somebody else's $name"
            OLD -> if (isAlone) losses += "deleted $name without a complete copy of the new text"
        }
    }

    /** Names a copy with a temporary name `copy`, because the name is random. */
    private fun String.plain() = replace(Regex("""$RANDOM_NAME(\.\w+)?"""), "copy")

    private fun requests() = nas.log.map { it.plain() }

    private fun contents() = nas.files.toMap().mapKeys { it.key.plain() }

    /** Runs [action] once, when the server has received [request] and before it acts on it. */
    private fun whenAsked(request: String, action: () -> Unit) {
        hooks += request to action
    }

    /** The server answers [request] with an error and does nothing. */
    private fun refuse(vararg requests: String, status: Int = 403) {
        nas.instead = { action -> if (action.plain() in requests) MockResponse(code = status) else null }
    }

    /** From now on, nothing reaches the server. */
    private fun disconnect() {
        nas.instead = { lostAnswer() }
    }

    private fun reconnect() {
        nas.instead = { null }
        nas.answer = { _, response -> response }
    }

    private fun path(name: String) = RemotePath(listOf(name))

    /** Opens a file that holds [OLD], and forgets the requests for that. */
    private suspend fun edit(name: String = "a.txt"): Draft {
        nas.files[name] = OLD
        return app.edit(path(name)).also { nas.log.clear() }
    }

    private fun question(draft: Draft, copy: RemotePath? = null) =
        SaveResult.NeedsGuardedReplace(draft.path, versionOf(OLD), copy)

    private suspend fun replace(draft: Draft, copy: RemotePath? = null): SaveResult =
        app.saver.replace(draft.id, NEW, question(draft, copy))

    private suspend fun stored(draft: Draft): Draft = requireNotNull(app.storedDraft(draft.id))

    /** The step that is on the disk, or null if the draft remembers nothing. */
    private suspend fun stepOf(draft: Draft): SaveStep? =
        stored(draft).let { it.unfinishedReplace ?: it.activeSave }?.step

    private suspend fun SaveResult.assertSaved(
        target: String = "a.txt",
        leftover: RemotePath? = null,
        checkStored: Boolean = true,
    ) {
        val saved = this as? SaveResult.Saved ?: throw AssertionError("$this")
        assertEquals(listOfNotNull(leftover), saved.leftovers)
        assertEquals(path(target), saved.draft.path)
        assertEquals(versionOf(NEW), RemoteVersion(saved.draft.baselineSha256))
        assertNull(saved.draft.activeSave)
        assertNull(saved.draft.unfinishedReplace)
        if (checkStored) assertEquals(saved.draft, stored(saved.draft))
    }

    /** @param copy the file on the server that the message may name, or null if none is known to have the text */
    private fun SaveResult?.assertInterrupted(error: ServerError? = null, copy: String? = "copy") {
        val interrupted = this as? SaveResult.ReplaceInterrupted ?: throw AssertionError("$this")
        assertEquals(path("a.txt"), interrupted.target)
        val name = interrupted.copyPath?.name
        assertEquals(copy, name?.plain())
        if (error != null) assertEquals(error, interrupted.error)
        val place = if (copy == null) "on this phone" else "on the server as \"$name\" and on this phone"
        assertEquals("Your text is safe $place.", interrupted.message)
    }

    /**
     * Leaves the draft and the server as if the app had been killed in the middle of a replace.
     *
     * @param target what `a.txt` holds, or null if it is missing. [copy] is the same for the copy.
     * @param text of the draft
     */
    private suspend fun killedAt(
        step: SaveStep,
        target: String?,
        copy: String?,
        text: String = NEW,
        copyName: String = TEMPORARY,
    ): Draft {
        nas.files.clear()
        val draft = edit()
        nas.files.clear()
        target?.let { nas.files["a.txt"] = it }
        copy?.let { nas.files[copyName] = it }
        val progress = ActiveSave(step, draft.path, hash(NEW), hash(OLD), path(copyName))
        app.drafts.update(draft.id) { it.copy(document = it.document.copy(text = text), unfinishedReplace = progress) }
        return draft
    }

    private fun hash(text: String) = sha256Of(text.toByteArray())

    // The five steps

    @Test
    fun `the server has a complete copy before the original is deleted`() = runInTime {
        for (mode in Duplicates.entries) for ((name, extension) in EXTENSIONS) {
            nas.duplicates = mode
            nas.files.clear()
            val draft = edit(name)
            replace(draft).assertSaved(name)

            val copy = nas.log[1].removePrefix("upload ")
            assertTrue(copy, Regex(RANDOM_NAME + Regex.escape(extension)).matches(copy))
            assertEquals(
                listOf(
                    "list", "upload $copy", "read $copy", "list", "read $name", "delete $name", "upload $name",
                    "read $name", "list", "check $name", "read $copy", "delete $copy",
                ),
                nas.log,
            )
            assertEquals(mapOf(name to NEW), nas.files.toMap())
            assertFalse(stored(draft).isDirty)
        }
    }

    @Test
    fun `a renamed copy of a normal save is used as it is`() = runInTime {
        val names = mapOf("notes.md" to "notes-1.md", "Makefile" to "Makefile-1", ".gitignore" to ".gitignore-1")
        for (mode in Duplicates.entries) for ((name, copy) in names) {
            nas.duplicates = Duplicates.RENAME
            nas.files.clear()
            val draft = edit(name)
            val question = app.saver.save(draft.id, NEW) as SaveResult.StoredAsRenamedCopy
            nas.log.clear()

            // The server can have been started again with another setting.
            nas.duplicates = mode
            app.saver.replace(draft.id, NEW, question.replaceOriginal()).assertSaved(name)
            assertEquals(
                listOf(
                    "read $copy", "list", "read $name", "delete $name", "upload $name", "read $name", "list",
                    "check $name", "read $copy", "delete $copy",
                ),
                nas.log,
            )
            assertEquals(mapOf(name to NEW), nas.files.toMap())
        }
    }

    @Test
    fun `each step is on the disk before its request`() = runInTime {
        val draft = edit()
        val journal = Collections.synchronizedList(mutableListOf<Triple<String, SaveStep?, Draft>>())
        val watch = nas.before
        nas.before = { action ->
            watch(action)
            val seen = runBlocking { stored(draft) }
            journal += Triple(action.plain(), seen.unfinishedReplace?.step, seen)
        }
        replace(draft).assertSaved()

        assertEquals(
            listOf(
                "list" to UPLOAD_COPY, "upload copy" to UPLOAD_COPY, "read copy" to UPLOAD_COPY,
                "list" to CHECK_ORIGINAL, "read a.txt" to CHECK_ORIGINAL, "delete a.txt" to DELETE_ORIGINAL,
                "upload a.txt" to UPLOAD_REPLACEMENT, "read a.txt" to UPLOAD_REPLACEMENT,
                "list" to DELETE_COPY, "check a.txt" to DELETE_COPY, "read copy" to DELETE_COPY,
                "delete copy" to DELETE_COPY,
            ),
            journal.map { it.first to it.second },
        )
        for ((_, _, seen) in journal) {
            assertEquals(NEW, seen.document.text)
            val progress = requireNotNull(seen.unfinishedReplace)
            assertEquals(draft.path, progress.target)
            assertEquals(hash(NEW), progress.sha256)
            assertEquals(hash(OLD), progress.originalSha256)
            assertEquals("copy", progress.copy?.name?.plain())
            // In case the server renames the upload.
            if (progress.step == UPLOAD_REPLACEMENT) assertEquals(path("a-1.txt"), progress.expectedCopy)
            assertTrue("The draft counts as saved only at the end", seen.isDirty)
        }
    }

    @Test
    fun `only the file of the question is replaced`() = runInTime {
        nas.files["b.txt"] = OLD
        val draft = edit()
        nas.files["a.txt"] = "a"
        val question = SaveResult.NeedsGuardedReplace(path("b.txt"), versionOf(OLD))
        app.saver.replace(draft.id, NEW, question).assertSaved("b.txt")
        assertEquals(mapOf("a.txt" to "a", "b.txt" to NEW), nas.files.toMap())
    }

    @Test
    fun `closing the editor does not stop a replace`() = runInTime {
        val draft = edit()
        val hasBegun = CompletableDeferred<Unit>()
        whenAsked("list") { hasBegun.complete(Unit) }
        val editor = launch(Dispatchers.Default) { replace(draft) }
        hasBegun.await()
        editor.cancelAndJoin()
        while (stored(draft).isDirty || stepOf(draft) != null) delay(10)
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    @Test
    fun `two answers to the same question replace the file once`() = runInTime {
        val draft = edit()
        val both = List(2) { async(start = CoroutineStart.UNDISPATCHED) { replace(draft) } }.awaitAll()
        both.forEach { it.assertSaved(checkStored = false) }
        val onDisk = stored(draft)
        val savedDrafts = both.map { (it as SaveResult.Saved).draft }
        assertTrue(savedDrafts.any { it == onDisk })
        savedDrafts.forEach { assertEquals(onDisk, it.copy(changedAt = onDisk.changedAt)) }
        assertEquals(1, requests().count { it == "delete a.txt" })
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    // Refusals

    @Test
    fun `links, folders and files that cannot be deleted are refused before anything is changed`() = runInTime {
        suspend fun assertRefused(reason: Reason, draft: Draft) {
            assertEquals(SaveResult.SaveAsOnly(draft.path, reason), replace(draft))
            assertEquals(emptyList<String>(), requests().filter { it.startsWith("upload") || it.startsWith("delete") })
            assertNull(stepOf(draft))
            assertTrue(stored(draft).isDirty)
        }
        val link = edit()
        nas.symlinks += "a.txt"
        assertRefused(Reason.SYMLINK, link)

        // The server has stopped marking links, but the draft knows it.
        val known = app.edit(path("a.txt")).also { nas.log.clear() }
        nas.symlinks.clear()
        assertRefused(Reason.SYMLINK, known)

        val locked = edit()
        nas.canDelete = false
        assertRefused(Reason.CANNOT_DELETE, locked)
        nas.canDelete = true

        val replacedByFolder = edit()
        nas.files.clear()
        nas.folders += "a.txt"
        assertRefused(Reason.FOLDER, replacedByFolder)
    }

    @Test
    fun `a copy that cannot be deleted leaves only keeping both`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        val draft = edit()
        val question = app.saver.save(draft.id, NEW) as SaveResult.StoredAsRenamedCopy
        nas.canDelete = false
        assertEquals(question.copy(canDelete = false), app.saver.replace(draft.id, NEW, question.replaceOriginal()))
        assertEquals(mapOf("a.txt" to OLD, "a-1.txt" to NEW), nas.files.toMap())
        assertEquals(RENAMED, stepOf(draft))
        assertEquals(path("a-1.txt"), app.saver.keepCopy(draft.id)?.path)
    }

    @Test
    fun `a copy of a file that turned out to be a link is removed`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        val draft = edit()
        val question = app.saver.save(draft.id, NEW) as SaveResult.StoredAsRenamedCopy
        nas.symlinks += "a.txt"
        assertEquals(
            SaveResult.SaveAsOnly(draft.path, Reason.SYMLINK),
            app.saver.replace(draft.id, NEW, question.replaceOriginal()),
        )
        assertEquals(mapOf("a.txt" to OLD), nas.files.toMap())
        assertNull(stepOf(draft))
    }

    /** For example, because somebody has sorted out the two files on the server. */
    @Test
    fun `a copy that the file leads to is not removed`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        val draft = edit()
        val question = app.saver.save(draft.id, NEW) as SaveResult.StoredAsRenamedCopy
        nas.changeToLink("a.txt", to = "a-1.txt")
        assertEquals(
            SaveResult.SaveAsOnly(draft.path, Reason.SYMLINK),
            app.saver.replace(draft.id, NEW, question.replaceOriginal()),
        )
        assertEquals("The link would lead nowhere", mapOf("a-1.txt" to NEW), nas.files.toMap())
        assertEquals("The user must not delete it either", emptyList<RemotePath>(), stored(draft).leftovers)
    }

    // Step 1

    @Test
    fun `a temporary name that is taken belongs to somebody else`() = runInTime {
        val draft = edit()
        nas.files[TEMPORARY] = THEIRS
        val names = listOf(COPY_NAME, COPY_NAME, "00000000-0000-4000-8000-000000000001").iterator()
        val replace = GuardedReplace(app.drafts, app.files, newCopyName = names::next)
        replace.start(draft, NEW.toByteArray(), question(draft)).assertSaved()
        assertEquals(mapOf("a.txt" to NEW, TEMPORARY to THEIRS), nas.files.toMap())
        assertTrue("$nas.log", "upload 00000000-0000-4000-8000-000000000001.txt" in nas.log)
    }

    /** Common file systems allow 255 bytes, and the random part takes 36 of them. */
    @Test
    fun `a temporary name leaves out an extension that makes it too long`() = runInTime {
        val longest = ".${"b".repeat(218)}"
        val longestInUmlauts = ".${"ä".repeat(109)}"
        val expected = mapOf(
            "a$longest" to longest,
            "a${longest}b" to "",
            "a$longestInUmlauts" to longestInUmlauts,
            // One character more, but two bytes.
            "a${longestInUmlauts}ä" to "",
            "a.${"b".repeat(253)}" to "",
            "x".repeat(252) + ".md" to ".md",
        )
        for ((name, extension) in expected) {
            nas.files.clear()
            val draft = edit(name)
            val replace = GuardedReplace(app.drafts, app.files, newCopyName = { COPY_NAME })
            replace.start(draft, NEW.toByteArray(), question(draft)).assertSaved(name)
            assertEquals("upload $COPY_NAME$extension", nas.log[1])
            assertEquals(mapOf(name to NEW), nas.files.toMap())
        }
    }

    @Test
    fun `a copy that the server refuses changes nothing`() {
        val draft = runInTime { edit() }
        refuse("upload copy", status = 507)
        assertEquals(ServerError.Http(507, null), serverErrorOf { replace(draft) })
        assertEquals(mapOf("a.txt" to OLD), contents())
        assertNull("Nothing is left to clean up", runInTime { stepOf(draft) })
    }

    @Test
    fun `a copy whose answer is lost is good if it is complete`() = runInTime {
        val draft = edit()
        nas.answer = { action, response -> if (action.plain() == "upload copy") lostAnswer() else response }
        replace(draft).assertSaved()
        assertEquals(1, requests().count { it == "upload copy" })
    }

    @Test
    fun `a copy that was cut off is never good enough`() {
        val draft = runInTime { edit() }
        // The server's disk is full.
        nas.answer = { action, response ->
            if (action.plain() == "upload copy") {
                nas.files[action.removePrefix("upload ")] = CUT_OFF
                MockResponse(code = 500)
            } else {
                response
            }
        }
        assertEquals(ServerError.Http(500, null), serverErrorOf { replace(draft) })
        assertEquals(mapOf("a.txt" to OLD, "copy" to CUT_OFF), contents())
        assertEquals(UPLOAD_COPY, runInTime { stepOf(draft) })

        // Later there is room again, and the rest of the first attempt is removed.
        reconnect()
        nas.log.clear()
        runInTime {
            app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
            assertEquals(mapOf("a.txt" to NEW), contents())
            assertEquals("The name is used again", 1, nas.log.filter { it.plain() == "upload copy" }.toSet().size)
        }
    }

    @Test
    fun `a copy that nobody can check stays in the journal`() {
        val draft = runInTime { edit() }
        whenAsked("read copy") { disconnect() }
        serverErrorOf { replace(draft) }
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())
        assertEquals(UPLOAD_COPY, runInTime { stepOf(draft) })
    }

    @Test
    fun `a renamed copy that somebody changed or deleted is replaced by another one`() = runInTime {
        for (change in listOf(THEIRS, null)) {
            nas.duplicates = Duplicates.RENAME
            nas.files.clear()
            val draft = edit()
            val question = app.saver.save(draft.id, NEW) as SaveResult.StoredAsRenamedCopy
            if (change != null) nas.files["a-1.txt"] = change else nas.files.remove("a-1.txt")
            nas.log.clear()
            app.saver.replace(draft.id, NEW, question.replaceOriginal()).assertSaved()
            assertTrue("upload copy" in requests())
            assertEquals(mapOf("a.txt" to NEW) + listOfNotNull(change?.let { "a-1.txt" to it }), nas.files.toMap())
        }
    }

    // Step 2

    @Test
    fun `an original that somebody changed stays, and so does the text in the draft`() = runInTime {
        val draft = edit()
        whenAsked("read a.txt") { nas.files["a.txt"] = THEIRS }
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf(THEIRS)), replace(draft))
        assertEquals(mapOf("a.txt" to THEIRS), contents())
        assertNull(stepOf(draft))
        assertEquals(NEW to true, stored(draft).let { it.document.text to it.isDirty })

        // The question can be answered like any other.
        val again = app.saver.save(draft.id, NEW) as SaveResult.Conflict
        assertEquals(
            SaveResult.NeedsGuardedReplace(draft.path, versionOf(THEIRS)),
            app.saver.overwrite(draft.id, NEW, again),
        )
    }

    @Test
    fun `a renamed copy is removed too if the original has changed`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        val draft = edit()
        val question = app.saver.save(draft.id, NEW) as SaveResult.StoredAsRenamedCopy
        nas.files["a.txt"] = THEIRS
        assertEquals(
            SaveResult.RemoteChanged(draft.path, versionOf(THEIRS)),
            app.saver.replace(draft.id, NEW, question.replaceOriginal()),
        )
        assertEquals(mapOf("a.txt" to THEIRS), nas.files.toMap())
        assertNull(stepOf(draft))
    }

    @Test
    fun `an original that somebody deleted is created again only after asking`() = runInTime {
        val draft = edit()
        whenAsked("read a.txt") { nas.files.remove("a.txt") }
        val missing = replace(draft)
        assertEquals(SaveResult.MissingOnServer(draft.path), missing)
        // The copy is the only complete file on the server now.
        assertEquals(mapOf("copy" to NEW), contents())
        assertEquals(RENAMED, stepOf(draft))

        nas.log.clear()
        app.saver.overwrite(draft.id, NEW, missing as SaveResult.Conflict).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
        assertEquals("The copy is used without another upload", listOf("upload a.txt"), nas.uploads)
    }

    @Test
    fun `an original that is too large to compare is never deleted`() = runInTime {
        val draft = edit()
        nas.files["a.txt"] = "x".repeat(4 * 1024 * 1024 + 1)
        assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.TOO_LARGE), replace(draft))
        assertEquals(setOf("a.txt"), nas.files.keys.toSet())
        assertNull(stepOf(draft))
    }

    @Test
    fun `a file that already holds the text is not deleted`() = runInTime {
        val draft = edit()
        nas.files["a.txt"] = NEW
        replace(draft).assertSaved()
        assertFalse("delete a.txt" in requests())
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    @Test
    fun `a target that never existed is only created`() = runInTime {
        val draft = app.createNew(path("a.txt"))
        nas.log.clear()
        val question = SaveResult.NeedsGuardedReplace(draft.path, RemoteVersion.MISSING)
        app.saver.replace(draft.id, NEW, question).assertSaved()
        assertFalse("delete a.txt" in requests())

        // If somebody has created it in the meantime, the user never agreed to replace it.
        nas.files["a.txt"] = THEIRS
        val other = app.createNew(path("a.txt"))
        assertEquals(
            SaveResult.RemoteChanged(other.path, versionOf(THEIRS)),
            app.saver.replace(other.id, NEW, SaveResult.NeedsGuardedReplace(other.path, RemoteVersion.MISSING)),
        )
        assertEquals(mapOf("a.txt" to THEIRS), contents())
    }

    // Step 3

    @Test
    fun `a delete whose answer is lost has happened if the file is gone`() = runInTime {
        val draft = edit()
        nas.answer = { action, response -> if (action == "delete a.txt") lostAnswer() else response }
        replace(draft).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    @Test
    fun `a delete that the list cannot confirm has happened if the file cannot be read any more`() = runInTime {
        val draft = edit()
        nas.answer = { action, response -> if (action == "delete a.txt") lostAnswer() else response }
        // After a failed delete, the app looks at the list first.
        whenAsked("delete a.txt") { nas.instead = { if (it == "list") MockResponse(code = 500) else null } }
        whenAsked("upload a.txt") { nas.instead = { null } }
        replace(draft).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    @Test
    fun `a refused delete leaves everything as it was, and blocks no other save`() = runInTime {
        val draft = edit()
        refuse("delete a.txt")
        replace(draft).assertInterrupted(ServerError.Http(403, null))
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())
        assertEquals(DELETE_ORIGINAL, stepOf(draft))
        app.saver.recoverInterruptedReplace(draft.id).assertInterrupted(ServerError.Http(403, null))
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())

        // For example in a folder where only the owner of a file can delete it.
        app.saver.saveAs(draft.id, NEW, path("b.txt")).assertSaved("b.txt")
        assertEquals(mapOf("a.txt" to OLD, "b.txt" to NEW), contents())
    }

    /** Android can freeze the app while it waits for the original, and the answer is still there hours later. */
    @Test
    fun `an original that was read long ago is not deleted`() = runInTime {
        val draft = edit()
        app.hoursUntilNow = 1
        whenAsked("read a.txt") { app.hoursUntilNow = 0 }
        replace(draft).assertInterrupted(ServerError.ConnectionLost)
        assertFalse("delete a.txt" in requests())
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())
        app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    @Test
    fun `somebody else's file is safe although the delete was sent`() = runInTime {
        val draft = edit()
        refuse("delete a.txt")
        whenAsked("delete a.txt") { nas.files["a.txt"] = THEIRS }
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf(THEIRS)), replace(draft))
        // Nobody can tell whether that file is complete, so the copy stays.
        assertEquals(mapOf("a.txt" to THEIRS, "copy" to NEW), contents())
        assertEquals(RENAMED, stepOf(draft))
    }

    @Test
    fun `a failed delete does not matter if the file holds the text`() = runInTime {
        val draft = edit()
        refuse("delete a.txt")
        whenAsked("delete a.txt") { nas.files["a.txt"] = NEW }
        replace(draft).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    // Step 4

    @Test
    fun `a replacement whose answer is lost is good if it is complete`() = runInTime {
        val draft = edit()
        nas.answer = { action, response -> if (action == "upload a.txt") lostAnswer() else response }
        replace(draft).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    @Test
    fun `if the replacement is refused, the text is safe under the copy's name`() = runInTime {
        val draft = edit()
        refuse("upload a.txt", status = 507)
        replace(draft).assertInterrupted(ServerError.Http(507, null))
        assertEquals(mapOf("copy" to NEW), contents())
        assertEquals(UPLOAD_REPLACEMENT, stepOf(draft))
        assertEquals(listOf(draft.id), app.drafts.listUnfinishedReplaces().map { it.id })

        app.saver.recoverInterruptedReplace(draft.id).assertInterrupted()
        assertEquals(mapOf("copy" to NEW), contents())
        reconnect()
        app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
        assertNull(app.saver.recoverInterruptedReplace(draft.id))
    }

    @Test
    fun `an answer that nobody confirms is an interruption`() = runInTime {
        val draft = edit()
        // A login page takes the place of the upload.
        nas.instead = { if (it == "upload a.txt") MockResponse(body = "Welcome") else null }
        replace(draft).assertInterrupted(ServerError.NotConfirmed)
        assertEquals(mapOf("copy" to NEW), contents())
    }

    @Test
    fun `a file that somebody creates in between is never replaced without asking`() = runInTime {
        val draft = edit()
        whenAsked("upload a.txt") { nas.files["a.txt"] = THEIRS }
        val changed = replace(draft)
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf(THEIRS)), changed)
        assertEquals(mapOf("a.txt" to THEIRS, "copy" to NEW), contents())
        assertEquals(RENAMED, stepOf(draft))

        // If the user agrees, the copy is still there.
        nas.log.clear()
        val question = app.saver.overwrite(draft.id, NEW, changed as SaveResult.Conflict)
        assertEquals(versionOf(THEIRS), (question as SaveResult.StoredAsRenamedCopy).original)
        nas.files["a.txt"] = OLD
        assertEquals(
            "But only that version",
            SaveResult.RemoteChanged(draft.path, versionOf(OLD)),
            app.saver.replace(draft.id, NEW, question.replaceOriginal()),
        )
        assertEquals(mapOf("a.txt" to OLD), contents())
        assertFalse("upload copy" in requests())
    }

    @Test
    fun `a replacement that was cut off keeps the copy, and is not deleted without asking`() = runInTime {
        val draft = edit()
        nas.answer = { action, response ->
            if (action == "upload a.txt") {
                nas.files["a.txt"] = CUT_OFF
                MockResponse(code = 500)
            } else {
                response
            }
        }
        replace(draft).assertInterrupted(ServerError.Http(500, null))
        assertEquals(mapOf("a.txt" to CUT_OFF, "copy" to NEW), contents())
        assertEquals(UPLOAD_REPLACEMENT, stepOf(draft))

        reconnect()
        val changed = app.saver.recoverInterruptedReplace(draft.id)
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf(CUT_OFF)), changed)
        assertEquals(mapOf("a.txt" to CUT_OFF, "copy" to NEW), contents())
        // The user agrees, and the copy is used without another upload.
        val question = app.saver.overwrite(draft.id, NEW, changed as SaveResult.Conflict)
        app.saver.replace(draft.id, NEW, (question as SaveResult.StoredAsRenamedCopy).replaceOriginal()).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    @Test
    fun `a replacement that somebody replaces at once is not taken for saved`() = runInTime {
        val draft = edit()
        nas.answer = { action, response -> response.also { if (action == "upload a.txt") nas.files["a.txt"] = THEIRS } }
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf(THEIRS)), replace(draft))
        assertEquals(mapOf("a.txt" to THEIRS, "copy" to NEW), contents())
        assertTrue(stored(draft).isDirty)
    }

    @Test
    fun `the copy also stays if there was no original`() = runInTime {
        val draft = app.createNew(path("a.txt"))
        nas.answer = { action, response ->
            if (action == "upload a.txt") nas.files["a.txt"] = CUT_OFF
            response
        }
        val question = SaveResult.NeedsGuardedReplace(draft.path, RemoteVersion.MISSING)
        val changed = app.saver.replace(draft.id, NEW, question)
        assertEquals(SaveResult.RemoteChanged(draft.path, versionOf(CUT_OFF)), changed)
        assertEquals(mapOf("a.txt" to CUT_OFF, "copy" to NEW), contents())
        assertEquals(RENAMED, stepOf(draft))
    }

    @Test
    fun `an original that comes back can be replaced once more`() = runInTime {
        val draft = edit()
        nas.answer = { action, response -> response.also { if (action == "upload a.txt") nas.files["a.txt"] = OLD } }
        replace(draft).assertInterrupted(ServerError.NotConfirmed)
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())
        reconnect()
        app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    // Step 5

    @Test
    fun `a copy that cannot be removed is named, and the save counts`() = runInTime {
        val draft = edit()
        refuse("delete copy")
        val saved = replace(draft)
        val copy = path(nas.files.keys.single { it != "a.txt" })
        saved.assertSaved(leftover = copy)
        assertEquals(mapOf("a.txt" to NEW, "copy" to NEW), contents())
        assertNull(app.saver.recoverInterruptedReplace(draft.id))
    }

    /** If the app called it a copy, the user could delete it. */
    @Test
    fun `a copy that somebody changed stays, and is not a copy any more`() = runInTime {
        val draft = edit()
        whenAsked("upload a.txt") { nas.files[nas.files.keys.single()] = THEIRS }
        replace(draft).assertSaved()
        assertEquals(mapOf("a.txt" to NEW, "copy" to THEIRS), contents())
    }

    @Test
    fun `a file that somebody changes during step 5 is not called saved`() = runInTime {
        for ((content, copy) in listOf(THEIRS to NEW, THEIRS to null, null to NEW)) {
            nas.files.clear()
            val draft = edit()
            whenAsked("check a.txt") {
                nas.change("a.txt", content)
                if (copy == null) nas.files.keys.removeAll { it != "a.txt" }
            }
            val found = content?.let { SaveResult.RemoteChanged(draft.path, versionOf(it)) }
            assertEquals(found ?: SaveResult.MissingOnServer(draft.path), replace(draft))
            val expected = listOfNotNull(content?.let { "a.txt" to it }, copy?.let { "copy" to it })
            assertEquals(expected.toMap(), contents())
            assertTrue("The draft still has the text", stored(draft).isDirty)
        }
    }

    @Test
    fun `the save counts if the connection breaks in step 5`() = runInTime {
        for (request in listOf("list", "check a.txt", "read copy", "delete copy")) {
            reconnect()
            nas.files.clear()
            val draft = edit()
            whenAsked("upload a.txt") { whenAsked(request) { disconnect() } }
            val saved = replace(draft)
            saved.assertSaved(leftover = path(nas.files.keys.single { it != "a.txt" }))
        }
    }

    /** Only the first of these requests gets an answer, and it shows that the file is not as the app has stored it. */
    @Test
    fun `the save does not count if the app sees a change before the connection breaks`() {
        val requests = listOf("list" to "check a.txt", "check a.txt" to "read a.txt", "read a.txt" to "read copy")
        for (content in listOf(THEIRS, OLD, null)) {
            for ((seenIn, lost) in requests) {
                // The list shows only whether there is a file.
                if (seenIn == "list" && content != null) continue
                reconnect()
                nas.files.clear()
                val draft = runInTime { edit() }
                whenAsked("upload a.txt") {
                    whenAsked("list") {
                        val change = { nas.change("a.txt", content) }
                        if (seenIn == "list") change() else whenAsked("check a.txt", change)
                        whenAsked(lost) { disconnect() }
                    }
                }
                val what = "$content seen in $seenIn"
                assertEquals(what, ServerError.ConnectionLost, serverErrorOf { replace(draft) })
                assertEquals(what, DELETE_COPY, runInTime { stepOf(draft) })
                assertTrue(what, runInTime { stored(draft) }.isDirty)

                reconnect()
                val found = content?.let { SaveResult.RemoteChanged(draft.path, versionOf(it)) }
                val result = runInTime { app.saver.recoverInterruptedReplace(draft.id) }
                assertEquals(what, found ?: SaveResult.MissingOnServer(draft.path), result)
            }
        }
    }

    @Test
    fun `a copy that somebody deleted needs no notice`() = runInTime {
        val draft = edit()
        whenAsked("upload a.txt") { nas.files.clear() }
        replace(draft).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    // Recovery

    @Test
    fun `recovery finishes a replace from every state that a kill can leave`() = runInTime {
        // The new text is under the real name.
        for (step in STEPS) for (copy in listOf(NEW, null)) {
            app.saver.recoverInterruptedReplace(killedAt(step, target = NEW, copy).id)?.assertSaved()
            assertEquals("$step $copy", mapOf("a.txt" to NEW), contents())
            assertFalse("$step $copy", "delete a.txt" in requests())
        }
        // The original is still there. The delete can have been sent or not. In step 1, the copy can be missing.
        for ((step, copy) in (STEPS - DELETE_COPY).map { it to NEW } + (UPLOAD_COPY to null)) {
            app.saver.recoverInterruptedReplace(killedAt(step, target = OLD, copy).id)?.assertSaved()
            assertEquals("$step $copy", mapOf("a.txt" to NEW), contents())
        }
        // The original is gone.
        for (step in listOf(DELETE_ORIGINAL, UPLOAD_REPLACEMENT)) {
            app.saver.recoverInterruptedReplace(killedAt(step, target = null, copy = NEW).id)?.assertSaved()
            assertEquals("$step", mapOf("a.txt" to NEW), contents())
            assertEquals("Nothing comes between the look and the upload", "read a.txt", requests()[2])
            assertEquals("upload a.txt", requests()[3])
        }
    }

    @Test
    fun `a missing file is brought back although the server shows no list any more`() = runInTime {
        val draft = killedAt(DELETE_ORIGINAL, target = null, copy = NEW)
        refuse("list", status = 404)
        app.saver.recoverInterruptedReplace(draft.id)?.assertSaved(leftover = path(TEMPORARY))
        assertEquals(mapOf("a.txt" to NEW, "copy" to NEW), contents())
    }

    @Test
    fun `without the file and its copy, the user is asked, and the replace is not forgotten`() = runInTime {
        for (step in listOf(DELETE_ORIGINAL, UPLOAD_REPLACEMENT)) {
            // For example, the server shows another folder today.
            val draft = killedAt(step, target = null, copy = null)
            val missing = app.saver.recoverInterruptedReplace(draft.id)
            assertEquals(SaveResult.MissingOnServer(draft.path), missing)
            assertEquals(emptyMap<String, String>(), contents())
            assertEquals(step, stepOf(draft))
            assertEquals(missing, app.saver.save(draft.id, NEW))
            assertEquals(step, stepOf(draft))

            // Tomorrow, it is the right one again.
            nas.files[TEMPORARY] = NEW
            app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
            assertEquals(mapOf("a.txt" to NEW), contents())

            val other = killedAt(step, target = null, copy = null)
            app.saver.overwrite(other.id, NEW, missing as SaveResult.Conflict).assertSaved()
            assertEquals(mapOf("a.txt" to NEW), contents())
        }
    }

    /** The folder is empty, or a file there has the same name. Perhaps it even has the same content, as in a backup. */
    @Test
    fun `another folder at the same address changes nothing, and the replace is not forgotten`() = runInTime {
        for (step in listOf(DELETE_ORIGINAL, UPLOAD_REPLACEMENT)) for (other in listOf(null, THEIRS, OLD)) {
            val draft = killedAt(step, target = other, copy = null)
            val question = when (other) {
                null -> SaveResult.MissingOnServer(draft.path)
                OLD -> question(draft)
                else -> SaveResult.RemoteChanged(draft.path, versionOf(other))
            }
            assertEquals(question, app.saver.recoverInterruptedReplace(draft.id))
            assertEquals(question, app.saver.save(draft.id, NEW))
            assertEquals(listOfNotNull(other?.let { "a.txt" to it }).toMap(), contents())
            assertEquals(step, stepOf(draft))

            // Tomorrow, it is the right one again.
            nas.files.clear()
            nas.files[TEMPORARY] = NEW
            app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
            assertEquals(mapOf("a.txt" to NEW), contents())
        }
    }

    /** Somebody has deleted the copy. The app cannot tell this from another folder, so the user agrees once more. */
    @Test
    fun `an original whose copy is gone is replaced only after asking`() = runInTime {
        for (step in STEPS - UPLOAD_COPY - DELETE_COPY) {
            val draft = killedAt(step, OLD, copy = null)
            assertEquals(question(draft), app.saver.recoverInterruptedReplace(draft.id))
            assertEquals("$step", mapOf("a.txt" to OLD), contents())
            replace(draft).assertSaved()
            assertEquals("$step", mapOf("a.txt" to NEW), contents())
        }
    }

    @Test
    fun `the phone brings the file back if somebody has changed the copy`() = runInTime {
        for (step in listOf(DELETE_ORIGINAL, UPLOAD_REPLACEMENT)) {
            app.saver.recoverInterruptedReplace(killedAt(step, target = null, copy = THEIRS).id)?.assertSaved()
            assertEquals("$step", mapOf("a.txt" to NEW, "copy" to THEIRS), contents())
        }
    }

    /** Somebody had created the file again before step 4, and the app was killed before the answer (`B-6`). */
    @Test
    fun `a third name is found after a kill too`() = runInTime {
        val draft = killedAt(UPLOAD_REPLACEMENT, THEIRS, NEW)
        app.drafts.update(draft.id) {
            it.copy(unfinishedReplace = it.unfinishedReplace?.copy(expectedCopy = path("a-1.txt")))
        }
        nas.files["a-1.txt"] = NEW
        val changed = SaveResult.RemoteChanged(draft.path, versionOf(THEIRS))
        assertEquals(changed, app.saver.recoverInterruptedReplace(draft.id))
        assertEquals(listOf(path("a-1.txt")), stored(draft).leftovers)
        assertEquals(RENAMED, stepOf(draft))
    }

    @Test
    fun `what happens to the file after it was replaced is not undone`() = runInTime {
        // Somebody has restored the original, or deleted the file, before the copy was removed.
        val restored = killedAt(DELETE_COPY, target = OLD, copy = NEW)
        assertEquals(
            SaveResult.RemoteChanged(restored.path, versionOf(OLD)),
            app.saver.recoverInterruptedReplace(restored.id),
        )
        assertEquals(mapOf("a.txt" to OLD), contents())
        assertNull(stepOf(restored))
        assertTrue("Only the draft has the text", stored(restored).isDirty)

        // The app had already deleted the copy, so nothing is left to remember.
        val changed = killedAt(DELETE_COPY, target = THEIRS, copy = null)
        assertEquals(
            SaveResult.RemoteChanged(changed.path, versionOf(THEIRS)),
            app.saver.recoverInterruptedReplace(changed.id),
        )
        assertNull(stepOf(changed))

        val deleted = killedAt(DELETE_COPY, target = null, copy = NEW)
        assertEquals(SaveResult.MissingOnServer(deleted.path), app.saver.recoverInterruptedReplace(deleted.id))
        assertEquals(mapOf("copy" to NEW), contents())
        assertEquals(RENAMED, stepOf(deleted))
        assertFalse(requests().any { it.startsWith("upload") || it == "delete a.txt" })
    }

    @Test
    fun `an upload that was cut off is removed, and somebody else's text is not`() = runInTime {
        for (target in listOf(OLD, NEW)) {
            app.saver.recoverInterruptedReplace(killedAt(UPLOAD_COPY, target, CUT_OFF).id)?.assertSaved()
            assertEquals(mapOf("a.txt" to NEW), contents())
        }
        for (step in STEPS) for (target in listOf(OLD, NEW)) {
            if (step == DELETE_COPY && target == OLD) continue
            app.saver.recoverInterruptedReplace(killedAt(step, target, THEIRS).id)?.assertSaved()
            assertEquals("$step $target", mapOf("a.txt" to NEW, TEMPORARY to THEIRS), nas.files.toMap())
        }
        // After step 1, the copy was complete, so somebody else has cut this off.
        app.saver.recoverInterruptedReplace(killedAt(CHECK_ORIGINAL, OLD, CUT_OFF).id)?.assertSaved()
        assertEquals(mapOf("a.txt" to NEW, TEMPORARY to CUT_OFF), nas.files.toMap())
    }

    /**
     * A tool that saves space has replaced one of the two equal files by a link to the other. By default, the server
     * does not mark links (`B-16`), and only the tags tell that both names stand for the same file.
     */
    @Test
    fun `nothing is deleted through a link, neither by the app nor by the user`() = runInTime {
        for (isMarked in listOf(true, false)) for (step in STEPS) {
            nas.marksLinks = isMarked
            for ((link, file) in listOf("a.txt" to TEMPORARY, TEMPORARY to "a.txt")) {
                val draft = killedAt(step, NEW, NEW)
                nas.changeToLink(link, to = file)
                app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
                nas.links.clear()
                assertEquals("$link $step $isMarked", mapOf(file to NEW), nas.files.toMap())
                assertFalse(requests().any { it.startsWith("delete") })
            }
        }
    }

    /** Somebody has moved the copy to another place, and has left a link that the list marks. */
    @Test
    fun `a copy that was moved away is not deleted through its link`() = runInTime {
        for (step in STEPS) {
            val draft = killedAt(step, NEW, NEW)
            nas.files["moved.txt"] = NEW
            nas.changeToLink(TEMPORARY, to = "moved.txt")
            app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
            nas.links.clear()
            assertEquals("$step", mapOf("a.txt" to NEW, "moved.txt" to NEW), nas.files.toMap())
        }
    }

    @Test
    fun `a file that was moved away during step 1 and left a link is not deleted`() = runInTime {
        for (request in listOf("list", "upload copy", "read copy")) {
            nas.files.clear()
            val draft = edit()
            whenAsked(request) { nas.symlinks += "a.txt" }
            assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.SYMLINK), replace(draft))
            nas.symlinks.clear()
            assertEquals(request, mapOf("a.txt" to OLD), contents())
            assertNull(stepOf(draft))
        }
    }

    @Test
    fun `the original stays if the folder accepts no uploads any more`() = runInTime {
        // Without step 4, the file would be gone for good.
        for (step in STEPS - UPLOAD_COPY - DELETE_COPY) {
            val draft = killedAt(step, OLD, NEW)
            nas.canUpload = false
            assertEquals(
                SaveResult.StoredAsRenamedCopy(draft.path, versionOf(OLD), path(TEMPORARY), canDelete = false),
                app.saver.recoverInterruptedReplace(draft.id),
            )
            nas.canUpload = true
            assertEquals("$step", mapOf("a.txt" to OLD, "copy" to NEW), contents())
            assertEquals(RENAMED, stepOf(draft))
        }
    }

    @Test
    fun `recovery never deletes a file that the user did not agree to replace`() = runInTime {
        for (step in STEPS) for (target in listOf(THEIRS, "", CUT_OFF)) {
            val draft = killedAt(step, target, NEW)
            val result = app.saver.recoverInterruptedReplace(draft.id)
            assertEquals(SaveResult.RemoteChanged(draft.path, versionOf(target)), result)
            if (step < DELETE_ORIGINAL) {
                // The original was never touched, so this is somebody else's complete file.
                assertEquals("$step", mapOf("a.txt" to target), contents())
                assertNull(stepOf(draft))
            } else {
                assertEquals("$step", mapOf("a.txt" to target, "copy" to NEW), contents())
                assertEquals(RENAMED, stepOf(draft))
            }
        }
    }

    @Test
    fun `a file that somebody deleted before the replace did is created only after asking`() = runInTime {
        for (step in listOf(UPLOAD_COPY, CHECK_ORIGINAL)) {
            val draft = killedAt(step, target = null, copy = NEW)
            val missing = app.saver.recoverInterruptedReplace(draft.id)
            assertEquals(SaveResult.MissingOnServer(draft.path), missing)
            assertEquals(mapOf("copy" to NEW), contents())
            assertEquals(RENAMED, stepOf(draft))
            app.saver.overwrite(draft.id, NEW, missing as SaveResult.Conflict).assertSaved()
            assertEquals(mapOf("a.txt" to NEW), contents())
        }
    }

    @Test
    fun `recovery saves the text that was confirmed, and the draft keeps its newer one`() = runInTime {
        for ((step, target) in listOf(CHECK_ORIGINAL to OLD, DELETE_ORIGINAL to OLD, UPLOAD_REPLACEMENT to null)) {
            val draft = killedAt(step, target, NEW, text = NEWER)
            app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
            assertEquals(mapOf("a.txt" to NEW), contents())
            assertEquals(NEWER to true, stored(draft).let { it.document.text to it.isDirty })
        }
    }

    @Test
    fun `without the confirmed text, the user is asked again`() = runInTime {
        // The original is still there.
        for (copy in listOf(null, CUT_OFF)) {
            val draft = killedAt(UPLOAD_COPY, OLD, copy, text = NEWER)
            assertEquals(question(draft), app.saver.recoverInterruptedReplace(draft.id))
            // Nobody knows any more whether this is a part of the older text. So it stays, and will be named.
            val expected = mapOf("a.txt" to OLD) + listOfNotNull(copy?.let { "copy" to it })
            assertEquals(expected, contents())
            assertEquals(listOfNotNull(copy?.let { path(TEMPORARY) }), stored(draft).leftovers)
            assertNull(stepOf(draft))
        }
        // It is gone, and somebody has changed the copy.
        val draft = killedAt(UPLOAD_REPLACEMENT, target = null, copy = THEIRS, text = NEWER)
        val missing = app.saver.recoverInterruptedReplace(draft.id)
        assertEquals(SaveResult.MissingOnServer(draft.path), missing)
        assertTrue(app.saver.overwrite(draft.id, NEWER, missing as SaveResult.Conflict) is SaveResult.Saved)
        assertEquals(mapOf("a.txt" to NEWER, "copy" to THEIRS), contents())
    }

    @Test
    fun `the draft never forgets that the original can be missing`() = runInTime {
        for (step in listOf(DELETE_ORIGINAL, UPLOAD_REPLACEMENT)) {
            val draft = killedAt(step, OLD, NEW)
            val seen = Collections.synchronizedList(mutableListOf<SaveStep?>())
            val watch = nas.before
            nas.before = { action ->
                watch(action)
                seen += runBlocking { stepOf(draft) }
            }
            // A delete from before the kill arrives late.
            whenAsked("list") { whenAsked("read a.txt") { nas.files.remove("a.txt") } }
            app.saver.recoverInterruptedReplace(draft.id)?.assertSaved()
            nas.before = watch
            assertTrue("$step: $seen", seen.all { it != null && it >= step })
            assertEquals(mapOf("a.txt" to NEW), contents())
        }
    }

    @Test
    fun `without a connection, recovery changes nothing and can be repeated`() {
        for (step in STEPS) {
            val draft = runInTime { killedAt(step, target = null, copy = NEW) }
            disconnect()
            val result = runCatching { runInTime { app.saver.recoverInterruptedReplace(draft.id) } }
            // The copy's name is told only if the copy is known to be complete.
            if (step == UPLOAD_COPY || step == DELETE_COPY) {
                assertTrue("$step: $result", result.isFailure)
            } else {
                result.getOrThrow().assertInterrupted()
            }
            reconnect()
            assertEquals(step, runInTime { stepOf(draft) })
            assertEquals(mapOf("copy" to NEW), contents())
        }
    }

    @Test
    fun `recovery respects links and permissions`() = runInTime {
        for (step in STEPS - DELETE_COPY) {
            val link = killedAt(step, OLD, NEW)
            nas.symlinks += "a.txt"
            assertEquals(SaveResult.SaveAsOnly(link.path, Reason.SYMLINK), app.saver.recoverInterruptedReplace(link.id))
            nas.symlinks.clear()
            assertEquals("$step", mapOf("a.txt" to OLD), contents())
            assertNull(stepOf(link))

            val locked = killedAt(step, OLD, NEW)
            nas.canDelete = false
            assertEquals(
                SaveResult.StoredAsRenamedCopy(locked.path, versionOf(OLD), path(TEMPORARY), canDelete = false),
                app.saver.recoverInterruptedReplace(locked.id),
            )
            nas.canDelete = true
            assertEquals("$step", mapOf("a.txt" to OLD, "copy" to NEW), contents())
            assertEquals(RENAMED, stepOf(locked))
        }
    }

    @Test
    fun `a copy that the app may not delete is left to the user`() = runInTime {
        val draft = killedAt(CHECK_ORIGINAL, THEIRS, NEW)
        nas.canDelete = false
        val changed = SaveResult.RemoteChanged(draft.path, versionOf(THEIRS))
        assertEquals(changed, app.saver.recoverInterruptedReplace(draft.id))
        assertFalse(requests().any { it.startsWith("delete") })
        assertEquals(listOf(path(TEMPORARY)), stored(draft).leftovers)
        assertNull(stepOf(draft))
    }

    @Test
    fun `the copy stays if something unknown has the original's name`() = runInTime {
        val large = "x".repeat(4 * 1024 * 1024 + 1)
        for (step in STEPS) {
            val draft = killedAt(step, large, NEW)
            assertEquals(
                SaveResult.SaveAsOnly(draft.path, Reason.TOO_LARGE),
                app.saver.recoverInterruptedReplace(draft.id),
            )
            // Before step 3, it cannot be the rest of this replace.
            val expected = if (step < DELETE_ORIGINAL) setOf("a.txt") else setOf("a.txt", "copy")
            assertEquals("$step", expected, contents().keys)
        }
        // A folder takes the original's place while the recovery looks.
        val draft = killedAt(DELETE_ORIGINAL, OLD, NEW)
        whenAsked("list") {
            nas.files.remove("a.txt")
            nas.folders += "a.txt"
        }
        assertEquals(SaveResult.SaveAsOnly(draft.path, Reason.FOLDER), app.saver.recoverInterruptedReplace(draft.id))
        assertEquals(mapOf("copy" to NEW), contents())
        assertEquals(RENAMED, stepOf(draft))
    }

    @Test
    fun `there is nothing to recover after a normal save`() = runInTime {
        val draft = edit()
        assertNull(app.saver.recoverInterruptedReplace(draft.id))
        app.drafts.delete(draft.id)
        assertNull(app.saver.recoverInterruptedReplace(draft.id))
        assertEquals(emptyList<String>(), nas.log)
    }

    // Another save while a replace is unfinished

    @Test
    fun `another save gives up a replace that has not touched the original`() = runInTime {
        for (step in listOf(UPLOAD_COPY, CHECK_ORIGINAL)) for (target in listOf(OLD, THEIRS, null)) {
            val draft = killedAt(step, target, NEW)
            val saved = app.saver.saveAs(draft.id, NEW, path("b.txt"))
            if (target != null) {
                saved.assertSaved("b.txt")
                assertEquals("$step", mapOf("a.txt" to target, "b.txt" to NEW), contents())
            } else {
                // Somebody has deleted the file, so its copy was the only complete one.
                saved.assertSaved("b.txt", leftover = path(TEMPORARY))
                assertEquals("$step", mapOf("b.txt" to NEW, "copy" to NEW), contents())
            }
        }
    }

    @Test
    fun `another save first brings back a file that is missing because of the replace`() = runInTime {
        for (step in listOf(DELETE_ORIGINAL, UPLOAD_REPLACEMENT)) for (target in listOf(null, NEW)) {
            val draft = killedAt(step, target, NEW, text = NEWER)
            val saved = app.saver.saveAs(draft.id, NEWER, path("b.txt")) as SaveResult.Saved
            assertEquals(path("b.txt"), saved.draft.path)
            assertEquals("$step", mapOf("a.txt" to NEW, "b.txt" to NEWER), contents())
        }
    }

    /** The replace was a Save As. The draft moves only if that is the last thing the user wanted. */
    @Test
    fun `another save brings back the file, but does not move the draft to it`() = runInTime {
        val question = SaveResult.NeedsGuardedReplace(path("b.txt"), versionOf(OLD))
        suspend fun interruptedSaveAs(): Draft {
            nas.files["b.txt"] = OLD
            val draft = edit()
            refuse("upload b.txt", status = 507)
            app.saver.replace(draft.id, NEW, question)
            assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())
            reconnect()
            return draft
        }
        nas.duplicates = Duplicates.OVERWRITE
        val other = interruptedSaveAs()
        val saved = app.saver.save(other.id, NEWER) as SaveResult.Saved
        assertEquals(path("a.txt") to emptyList<RemotePath>(), saved.draft.path to saved.leftovers)
        assertEquals(mapOf("a.txt" to NEWER, "b.txt" to NEW), contents())

        app.saver.recoverInterruptedReplace(interruptedSaveAs().id)?.assertSaved("b.txt")
        assertEquals(mapOf("a.txt" to OLD, "b.txt" to NEW), contents())
    }

    @Test
    fun `another save must wait as long as the file cannot be brought back`() = runInTime {
        val draft = killedAt(DELETE_ORIGINAL, target = null, copy = NEW)
        nas.instead = { if (it == "upload a.txt") lostAnswer() else null }
        app.saver.saveAs(draft.id, NEW, path("b.txt")).assertInterrupted(ServerError.ConnectionLost)
        refuse("upload a.txt", status = 507)
        app.saver.save(draft.id, NEW).assertInterrupted(ServerError.Http(507, null))
        replace(draft).assertInterrupted()
        assertEquals(mapOf("copy" to NEW), contents())
        assertEquals(UPLOAD_REPLACEMENT, stepOf(draft))

        // The same text needs no second save.
        reconnect()
        nas.log.clear()
        app.saver.save(draft.id, NEW).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
        assertEquals(1, nas.uploads.size)
    }

    /** For example, if the folder accepts no uploads any more. Otherwise the text could never leave the phone. */
    @Test
    fun `if the server refuses to take the file back, the text can be saved as another one`() = runInTime {
        val draft = killedAt(UPLOAD_REPLACEMENT, target = null, copy = NEW)
        refuse("upload a.txt")
        app.saver.save(draft.id, NEW).assertInterrupted(ServerError.Http(403, null))
        app.saver.saveAs(draft.id, NEW, path("b.txt")).assertSaved("b.txt", leftover = path(TEMPORARY))
        assertEquals(mapOf("b.txt" to NEW, "copy" to NEW), contents())
    }

    /** The draft can remember only one missing file. */
    @Test
    fun `another replace must wait as long as a file can be missing`() = runInTime {
        val draft = killedAt(UPLOAD_REPLACEMENT, target = null, copy = NEW)
        nas.files["b.txt"] = OLD
        val second = SaveResult.NeedsGuardedReplace(path("b.txt"), versionOf(OLD))
        refuse("upload a.txt", status = 507)
        app.saver.replace(draft.id, NEW, second).assertInterrupted(ServerError.Http(507, null))
        nas.files.remove(TEMPORARY)
        assertEquals(SaveResult.MissingOnServer(draft.path), app.saver.replace(draft.id, NEW, second))
        assertEquals(mapOf("b.txt" to OLD), contents())
        assertEquals(path("a.txt"), stored(draft).unfinishedReplace?.target)

        reconnect()
        nas.files[TEMPORARY] = NEW
        app.saver.replace(draft.id, NEW, second).assertSaved("b.txt")
        assertEquals(mapOf("a.txt" to NEW, "b.txt" to NEW), contents())
    }

    /** The text also has a renamed copy for another file, which could take that file's place by a replace. */
    @Test
    fun `a Save As that fails does not make the draft forget a missing file`() {
        val draft = runInTime { killedAt(UPLOAD_REPLACEMENT, target = null, copy = NEW) }
        nas.files["b-1.txt"] = NEW
        val renamed = ActiveSave(RENAMED, path("b.txt"), hash(NEW), hash(OLD), path("b-1.txt"))
        runInTime { app.drafts.update(draft.id) { it.copy(activeSave = renamed) } }
        refuse("upload a.txt", "upload b.txt")
        val error = serverErrorOf { app.saver.saveAs(draft.id, NEW, path("b.txt")) }
        assertEquals(ServerError.Http(403, null), error)
        assertEquals(path("a.txt"), runInTime { stored(draft) }.unfinishedReplace?.target)

        reconnect()
        runInTime { app.saver.recoverInterruptedReplace(draft.id)?.assertSaved(leftover = path("b-1.txt")) }
        assertEquals(mapOf("a.txt" to NEW, "b-1.txt" to NEW), contents())
    }

    /** The connection was too bad to give the replace up, but the next save has got through. */
    @Test
    fun `a replace that has not touched the original does not come back after another save`() = runInTime {
        nas.duplicates = Duplicates.RENAME
        val draft = killedAt(CHECK_ORIGINAL, OLD, NEW)
        nas.instead = { if (it == "read $TEMPORARY") lostAnswer() else null }
        assertTrue(app.saver.save(draft.id, NEWER) is SaveResult.StoredAsRenamedCopy)
        reconnect()
        assertTrue("The user keeps the original", app.saver.deleteCopy(draft.id))
        assertNull(app.saver.recoverInterruptedReplace(draft.id))
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())
        assertEquals(listOf(path(TEMPORARY)), stored(draft).leftovers)
    }

    @Test
    fun `another save leaves the original and somebody else's file alone`() = runInTime {
        for (step in STEPS.filter { it >= DELETE_ORIGINAL }) {
            val intact = killedAt(step, OLD, NEW)
            app.saver.saveAs(intact.id, NEW, path("b.txt")).assertSaved("b.txt")
            assertEquals("$step", mapOf("a.txt" to OLD, "b.txt" to NEW), contents())

            // This can be an upload that was cut off, so the copy stays, and the next save asks about it.
            val changed = killedAt(step, THEIRS, NEW)
            assertEquals(SaveResult.RemoteChanged(changed.path, versionOf(THEIRS)), app.saver.save(changed.id, NEW))
            assertEquals("$step", mapOf("a.txt" to THEIRS, "copy" to NEW), contents())
            assertEquals(RENAMED, stepOf(changed))
        }
    }

    @Test
    fun `a copy that cannot be removed now does not block another save`() = runInTime {
        val draft = killedAt(CHECK_ORIGINAL, OLD, NEW)
        refuse("delete copy")
        assertEquals(question(draft), app.saver.save(draft.id, NEW))
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())

        // Nobody will try to remove it again, so the user is told.
        val other = killedAt(CHECK_ORIGINAL, OLD, NEW)
        app.saver.saveAs(other.id, NEW, path("b.txt")).assertSaved("b.txt", leftover = path(TEMPORARY))
    }

    @Test
    fun `without a connection, another save forgets nothing`() {
        for (step in STEPS) {
            val draft = runInTime { killedAt(step, OLD, NEW) }
            disconnect()
            runCatching { runInTime { app.saver.save(draft.id, NEW) } }
            reconnect()
            assertEquals(step, runInTime { stepOf(draft) })
        }
    }

    @Test
    fun `the copy that an earlier replace left behind is named after the next save`() = runInTime {
        val draft = killedAt(UPLOAD_REPLACEMENT, target = null, copy = NEW)
        refuse("delete copy")
        app.saver.save(draft.id, NEW).assertSaved(leftover = path(TEMPORARY))
    }

    // The phone

    /** From now on, the draft cannot be written, as if the disk were full. */
    private fun fillStorage(draft: Draft) = check(blocker(draft).resolve("x").mkdirs())

    private fun freeStorage(draft: Draft) = check(blocker(draft).deleteRecursively())

    private fun blocker(draft: Draft) = folder.root.resolve("drafts/${draft.id}/draft.json.tmp")

    @Test
    fun `without storage, nothing is deleted that is still needed`() {
        fun failAfter(request: String): Draft = runInTime { edit() }.also { whenAsked(request) { fillStorage(it) } }

        val first = runInTime { edit() }.also(::fillStorage)
        assertEquals(ServerError.CannotStore, serverErrorOf { replace(first) })
        assertEquals(emptyList<String>(), nas.log)

        // Step 2 cannot be recorded.
        val second = failAfter("read copy")
        assertEquals(ServerError.CannotStore, serverErrorOf { replace(second) })
        assertEquals("read copy", requests().last())
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())
        freeStorage(second)
        runInTime { app.saver.recoverInterruptedReplace(second.id)?.assertSaved() }
        assertEquals(mapOf("a.txt" to NEW), contents())

        // Step 3 cannot be recorded.
        val third = failAfter("read a.txt")
        runInTime { replace(third) }.assertInterrupted(ServerError.CannotStore)
        assertEquals("read a.txt", requests().last())
        assertEquals(mapOf("a.txt" to OLD, "copy" to NEW), contents())
        freeStorage(third)
        runInTime { app.saver.recoverInterruptedReplace(third.id)?.assertSaved() }
        assertEquals(mapOf("a.txt" to NEW), contents())
    }

    @Test
    fun `once the original is deleted, a full phone does not keep the text from the server`() {
        for (request in listOf("delete a.txt", "upload a.txt", "delete copy")) {
            val draft = runInTime { edit() }
            whenAsked(request) { fillStorage(draft) }
            assertEquals(ServerError.CannotStore, serverErrorOf { replace(draft) })
            assertEquals(request, mapOf("a.txt" to NEW), contents())

            freeStorage(draft)
            runInTime { app.saver.recoverInterruptedReplace(draft.id)?.assertSaved() }
            assertEquals(request, mapOf("a.txt" to NEW), contents())
        }
    }

    @Test
    fun `text that is typed during the replace stays in the draft`() = runInTime {
        val draft = edit()
        whenAsked("delete a.txt") { runBlocking { app.drafts.updateText(draft.id, NEWER) } }
        replace(draft).assertSaved()
        assertEquals(mapOf("a.txt" to NEW), contents())
        assertEquals(NEWER to true, stored(draft).let { it.document.text to it.isDirty })
    }

    @Test
    fun `a draft that is deleted before the original leaves the server as it was`() = runInTime {
        for (request in listOf("list", "upload copy", "read copy", "read a.txt")) {
            val draft = edit()
            whenAsked(request) { runBlocking { app.drafts.delete(draft.id) } }
            assertEquals(request, SaveResult.DraftDeleted, replace(draft))
            assertEquals(request, mapOf("a.txt" to OLD), contents())
            assertNull(app.storedDraft(draft.id))
        }
    }

    @Test
    fun `a draft that is deleted after the original does not stop the replacement`() = runInTime {
        for (request in listOf("delete a.txt", "upload a.txt", "delete copy")) {
            val draft = edit()
            whenAsked(request) { runBlocking { app.drafts.delete(draft.id) } }
            assertEquals(request, SaveResult.DraftDeleted, replace(draft))
            assertEquals(request, mapOf("a.txt" to NEW), contents())
            assertNull(app.storedDraft(draft.id))
        }
    }

    @Test
    fun `temporary names are random`() = runInTime {
        val names = List(3) {
            replace(edit())
            nas.log[1]
        }
        assertEquals(names.size, names.toSet().size)
        assertNotEquals(names[0], names[1])
    }

    private companion object {
        const val OLD = "old"
        const val NEW = "new"
        const val NEWER = "newer"
        const val THEIRS = "theirs"

        /** What a full disk leaves of [NEW]. */
        const val CUT_OFF = "ne"
        const val COPY_NAME = "1f2e3d4c-5b6a-4978-8695-a4b3c2d1e0f9"
        const val TEMPORARY = "$COPY_NAME.txt"

        /** Files and what their copies keep of the name. */
        val EXTENSIONS = mapOf("notes.md" to ".md", "Makefile" to "", ".gitignore" to "")

        val STEPS = SaveStep.entries.filter { it >= UPLOAD_COPY }
    }
}
