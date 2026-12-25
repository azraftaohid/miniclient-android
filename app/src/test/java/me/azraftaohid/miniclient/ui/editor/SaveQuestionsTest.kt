package me.azraftaohid.miniclient.ui.editor

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.editing.FakeMiniserve.Duplicates
import me.azraftaohid.miniclient.editing.RANDOM_NAME
import me.azraftaohid.miniclient.editing.SaveResult
import me.azraftaohid.miniclient.editing.SaveResult.SaveAsOnly.Reason
import me.azraftaohid.miniclient.files.PreviewFolder
import me.azraftaohid.miniclient.ui.viewer.TextContent
import me.azraftaohid.miniclient.ui.viewer.ViewerViewModel
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the editor asks after a save, and what each answer does (Blueprint section 3.6). */
class SaveQuestionsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var setup: EditorSetup
    private val nas get() = setup.nas

    @Before
    fun start() {
        setup = EditorSetup(folder.root)
        nas.files["a.txt"] = "old"
    }

    @After
    fun stop() = setup.close()

    private fun EditorViewModel.typed(text: String): EditorViewModel = also { with(setup) { it.type(text) } }

    /** Does [action], and waits for the end of the work that it starts. */
    private fun EditorViewModel.after(action: EditorViewModel.() -> Unit): EditorState = with(setup) {
        onMain { action() }
        await { !it.isSaving }
    }

    private fun <T : SaveResult> EditorState.asks(type: KClass<T>): T {
        val result = (question as? SaveQuestion.About)?.result
        assertTrue("$question, $notice", type.isInstance(result))
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun EditorState.isSaved(name: String = "a.txt") {
        assertNull(question)
        assertNull(notice)
        assertFalse(hasChanges)
        assertEquals(name, this.name)
    }

    private fun choices(state: EditorState) =
        checkNotNull(dialogFor((state.question as SaveQuestion.About).result)).choices

    private fun path(name: String) = RemotePath(listOf(name))

    // Changed on the server

    @Test
    fun `a file that was changed on the server is overwritten only after a question`() {
        for (duplicates in Duplicates.entries) {
            nas.clear()
            nas.duplicates = duplicates
            nas.files["a.txt"] = "old"
            val editor = setup.edit("a.txt").typed("mine")
            nas.files["a.txt"] = "theirs"
            val asked = editor.after { save() }
            assertEquals(path("a.txt"), asked.asks(SaveResult.RemoteChanged::class).target)
            assertEquals(listOf(SaveChoice.OVERWRITE, SaveChoice.SAVE_AS, SaveChoice.VIEW_SERVER_VERSION), choices(asked))
            assertEquals("theirs", nas.files["a.txt"])

            editor.after { overwrite() }.isSaved()
            assertEquals("$duplicates", mapOf("a.txt" to "mine"), nas.files.toMap())
        }
    }

    @Test
    fun `agreeing to one version does not cover the next one`() {
        nas.duplicates = Duplicates.ERROR
        val editor = setup.edit("a.txt").typed("mine")
        nas.files["a.txt"] = "theirs"
        editor.after { save() }
        nas.files["a.txt"] = "newer"
        editor.after { overwrite() }.asks(SaveResult.RemoteChanged::class)
        assertEquals("newer", nas.files["a.txt"])
    }

    @Test
    fun `viewing the server version keeps the draft and the editor`() {
        val editor = setup.edit("a.txt").typed("mine")
        nas.files["a.txt"] = "theirs"
        editor.after { save() }
        assertEquals(path("a.txt"), editor.questionTarget())
        setup.onMain { editor.dismissQuestion() }
        assertFalse(editor.state.value.isClosed)
        assertEquals("mine", setup.draft().document.text)
        editor.after { save() }.asks(SaveResult.RemoteChanged::class)
    }

    @Test
    fun `a file that was deleted on the server is created again`() {
        val editor = setup.edit("a.txt").typed("mine")
        nas.files.clear()
        val asked = editor.after { save() }
        asked.asks(SaveResult.MissingOnServer::class)
        assertEquals(listOf(SaveChoice.CREATE_AGAIN, SaveChoice.SAVE_AS), choices(asked))
        editor.after { overwrite() }.isSaved()
        assertEquals("mine", nas.files["a.txt"])
    }

    // The server does not overwrite

    @Test
    fun `the guarded replace is confirmed once, unless the file changes`() {
        nas.duplicates = Duplicates.ERROR
        val editor = setup.edit("a.txt").typed("one")
        val asked = editor.after { save() }
        asked.asks(SaveResult.NeedsGuardedReplace::class)
        assertEquals(listOf(SaveChoice.REPLACE, SaveChoice.SAVE_AS), choices(asked))
        assertEquals("old", nas.files["a.txt"])
        editor.after { replace() }.isSaved()

        editor.typed("two").after { save() }.isSaved()
        assertEquals(mapOf("a.txt" to "two"), nas.files.toMap())

        nas.files["a.txt"] = "theirs"
        editor.typed("three").after { save() }.asks(SaveResult.RemoteChanged::class)
        assertEquals("theirs", nas.files["a.txt"])

        // Another editor asks again.
        setup.edit("a.txt").typed("four").after { save() }.asks(SaveResult.NeedsGuardedReplace::class)
    }

    @Test
    fun `without delete permission there is only Save As`() {
        nas.duplicates = Duplicates.ERROR
        nas.canDelete = false
        val editor = setup.edit("a.txt").typed("mine")
        val asked = editor.after { save() }
        assertEquals(Reason.CANNOT_DELETE, asked.asks(SaveResult.SaveAsOnly::class).reason)
        assertEquals(listOf(SaveChoice.SAVE_AS), choices(asked))
        setup.onMain { editor.askForName() }
        assertEquals(SaveQuestion.Name("a-1.txt"), editor.state.value.question)
        editor.after { saveAs("b.txt") }.isSaved("b.txt")
        assertEquals(mapOf("a.txt" to "old", "b.txt" to "mine"), nas.files.toMap())
    }

    @Test
    fun `a symlink offers only Save As`() {
        for (duplicates in Duplicates.entries) {
            nas.clear()
            nas.duplicates = duplicates
            nas.files["real.txt"] = "old"
            nas.links["link.txt"] = "real.txt"
            val asked = setup.edit("link.txt").typed("mine").after { save() }
            assertEquals(Reason.SYMLINK, asked.asks(SaveResult.SaveAsOnly::class).reason)
            assertEquals(listOf(SaveChoice.SAVE_AS), choices(asked))
            assertEquals(mapOf("real.txt" to "old"), nas.files.toMap())
            assertEquals("real.txt", nas.links["link.txt"])
        }
    }

    // Save As

    @Test
    fun `replacing after a Save As affects only the chosen file`() {
        for (duplicates in Duplicates.entries) {
            nas.clear()
            nas.duplicates = duplicates
            nas.files += mapOf("a.txt" to "old", "b.txt" to "other")
            val editor = setup.edit("a.txt").typed("mine")
            nas.log.clear()
            val asked = editor.after { saveAs("b.txt") }
            assertEquals(path("b.txt"), asked.asks(SaveResult.NameTaken::class).target)
            assertEquals("other", nas.files["b.txt"])

            editor.after { replace() }.isSaved("b.txt")
            assertEquals("$duplicates", mapOf("a.txt" to "old", "b.txt" to "mine"), nas.files.toMap())
            assertTrue(nas.log.none { it == "upload a.txt" || it == "delete a.txt" })

            // From now on, the editor belongs to the other file.
            editor.typed("again").after { save() }.isSaved("b.txt")
            assertEquals(mapOf("a.txt" to "old", "b.txt" to "again"), nas.files.toMap())
        }
    }

    @Test
    fun `a confirmed replace does not cover the name of another file`() {
        nas.duplicates = Duplicates.ERROR
        nas.files["b.txt"] = "other"
        val editor = setup.edit("a.txt").typed("one")
        editor.after { save() }
        editor.after { replace() }.isSaved()
        editor.typed("two").after { saveAs("b.txt") }.asks(SaveResult.NameTaken::class)
        assertEquals("other", nas.files["b.txt"])
    }

    // Stored under another name

    private fun renamed(): EditorViewModel {
        nas.duplicates = Duplicates.RENAME
        val editor = setup.edit("a.txt").typed("mine")
        val asked = editor.after { save() }
        assertEquals(path("a-1.txt"), asked.asks(SaveResult.StoredAsRenamedCopy::class).copyPath)
        assertEquals(mapOf("a.txt" to "old", "a-1.txt" to "mine"), nas.files.toMap())
        return editor
    }

    @Test
    fun `the original is replaced by the renamed copy`() {
        val editor = renamed()
        assertEquals(
            listOf(SaveChoice.REPLACE_ORIGINAL, SaveChoice.KEEP_BOTH, SaveChoice.DELETE_COPY), choices(editor.state.value),
        )
        nas.log.clear()
        editor.after { replace() }.isSaved()
        assertEquals(mapOf("a.txt" to "mine"), nas.files.toMap())
        assertEquals("The copy is used as it is", listOf("upload a.txt"), nas.uploads)

        editor.typed("more").after { save() }.isSaved()
        assertEquals(mapOf("a.txt" to "more"), nas.files.toMap())
    }

    @Test
    fun `the editor goes on with the copy if both are kept`() {
        val editor = renamed()
        editor.after { keepCopy() }.isSaved("a-1.txt")
        assertEquals(path("a-1.txt"), setup.draft().path)
        nas.duplicates = Duplicates.OVERWRITE
        editor.typed("more").after { save() }.isSaved("a-1.txt")
        assertEquals(mapOf("a.txt" to "old", "a-1.txt" to "more"), nas.files.toMap())
    }

    @Test
    fun `the copy is deleted and the text stays a draft`() {
        val editor = renamed()
        val state = editor.after { deleteCopy() }
        assertNull(state.question)
        assertNotNull(state.notice)
        assertTrue(state.hasChanges)
        assertEquals(mapOf("a.txt" to "old"), nas.files.toMap())
        assertEquals("mine", setup.draft().document.text)
        assertFalse(state.isClosed)
    }

    @Test
    fun `without delete permission both files are kept`() {
        nas.canDelete = false
        val editor = renamed()
        assertEquals(listOf(SaveChoice.KEEP_BOTH), choices(editor.state.value))
        setup.onMain { editor.replace() }
        assertFalse(editor.state.value.isSaving)
        editor.after { keepCopy() }.isSaved("a-1.txt")
    }

    @Test
    fun `an open viewer reads the file again after a save`() = with(setup) {
        val viewer = onMain {
            ViewerViewModel(
                "a", path("a.txt"), app.files, PreviewFolder(folder.root.resolve("preview")), app.servers, app.settings,
                app.drafts, app.transfers, { _, _ -> error("Not a media file") },
            ) { null }
        }
        fun shown() = runBlocking {
            withTimeout(10_000) { viewer.state.first { it.content != null && !it.isLoading } }.content as TextContent
        }.rows.text
        assertEquals("old", shown())
        assertFalse(viewer.state.value.isOutdated)
        val editor = renamed()
        editor.after { replace() }.isSaved()
        runBlocking { withTimeout(10_000) { viewer.state.first { it.isOutdated } } }
        // The screen does this as soon as it is visible again.
        onMain { viewer.load() }
        assertEquals("mine", shown())
        assertFalse(viewer.state.value.isOutdated)
    }

    // Interrupted

    @Test
    fun `a failed fourth step says where the text is and can be repeated`() {
        nas.duplicates = Duplicates.ERROR
        val editor = setup.edit("a.txt").typed("mine")
        editor.after { save() }
        nas.instead = { MockResponse(code = 500).takeIf { _ -> it == "upload a.txt" } }
        val state = editor.after { replace() }
        val copy = checkNotNull(state.asks(SaveResult.ReplaceInterrupted::class).copyPath)
        assertEquals("mine", nas.files[copy.name])
        assertNull(nas.files["a.txt"])
        val dialog = checkNotNull(dialogFor((state.question as SaveQuestion.About).result))
        val expected = "Your text is safe on the server as \"${copy.name}\" and on this phone."
        assertTrue(dialog.text, expected in dialog.text)
        assertEquals(SaveChoice.RETRY, dialog.choices.first())

        setup.onMain {
            editor.dismissQuestion()
            editor.leave()
        }
        val leaving = runBlocking { editor.state.first { it.leaving != null }.leaving }
        assertEquals("The draft is still needed", LeaveQuestion(canKeep = true, canDiscard = false), leaving)
        setup.onMain { editor.stay() }

        nas.instead = { null }
        editor.after { continueReplace() }.isSaved()
        assertEquals(mapOf("a.txt" to "mine"), nas.files.toMap())
    }

    @Test
    fun `a temporary file that stays is named once`() {
        nas.duplicates = Duplicates.ERROR
        val editor = setup.edit("a.txt").typed("mine")
        editor.after { save() }
        val deleteCopy = Regex("delete $RANDOM_NAME\\.txt")
        nas.instead = { MockResponse(code = 500).takeIf { _ -> deleteCopy.matches(it) } }
        val state = editor.after { replace() }
        assertNull(state.question)
        val copy = nas.files.keys.single { it != "a.txt" }
        assertTrue("${state.notice}", copy in state.notice.orEmpty())
        assertEquals("mine", nas.files["a.txt"])
        setup.onMain { editor.dismissNotice() }
        setup.eventually("Nothing is remembered") { setup.draft().takeIf { !it.hasWork } }
    }

    /** The app is killed while the original is already deleted. Returns the draft's ID. */
    private fun killedDuringReplace(): String = with(setup) {
        nas.duplicates = Duplicates.ERROR
        val editor = edit("a.txt").typed("mine")
        editor.after { save() }
        // The new text never arrives under the real name.
        nas.instead = { MockResponse(code = 500).takeIf { _ -> it == "upload a.txt" } }
        editor.after { replace() }
        kill(editor)
        nas.instead = { null }
        assertNull(nas.files["a.txt"])
        checkNotNull(draft().unfinishedReplace)
        draft().id
    }

    private fun recovery() = setup.onMain {
        RecoveryViewModel(setup.app.drafts, setup.app.saver, setup.app.servers).also { it.check() }
    }

    private fun RecoveryViewModel.await(condition: (RecoveryState?) -> Boolean) =
        runBlocking { withTimeout(10_000) { state.first(condition) } }

    @Test
    fun `the next start offers to finish an interrupted replace`() {
        val id = killedDuringReplace()
        val recovery = recovery()
        val found = checkNotNull(recovery.await { it != null })
        assertEquals(Triple(id, "a.txt", "NAS"), Triple(found.draftId, found.name, found.serverName))
        assertTrue(found.canContinue)

        setup.onMain { recovery.finishSave() }
        val done = checkNotNull(recovery.await { it?.message != null })
        assertEquals("The file is saved.", done.message)
        assertFalse(done.canContinue || done.needsEditor)
        assertEquals(mapOf("a.txt" to "mine"), nas.files.toMap())
        setup.onMain { recovery.close() }
        assertNull(recovery.await { it == null })
        assertFalse(setup.draft().hasWork)
    }

    @Test
    fun `finishing can fail, and can lead to a question for the editor`() {
        val id = killedDuringReplace()
        val recovery = recovery()
        recovery.await { it != null }
        nas.instead = { MockResponse(code = 500) }
        setup.onMain { recovery.finishSave() }
        assertTrue(checkNotNull(recovery.await { it?.message != null }).canContinue)

        nas.instead = { null }
        nas.files["a.txt"] = "somebody's"
        setup.onMain { recovery.finishSave() }
        assertEquals(id, checkNotNull(recovery.await { it?.needsEditor == true }).draftId)
        assertEquals("somebody's", nas.files["a.txt"])
    }

    @Test
    fun `an interrupted replace is offered later again, but not while it runs`() = with(setup) {
        killedDuringReplace()
        val recovery = recovery()
        recovery.await { it != null }
        onMain { recovery.close() }
        assertNull(recovery.await { it == null })
        onMain { recovery.check() }
        assertNull("Not again before the next start", recovery.state.value)

        val mayAnswer = CountDownLatch(1)
        nas.before = { mayAnswer.await(10, TimeUnit.SECONDS) }
        val editor = open(draft().id)
        editor.await { it.question != null }
        onMain { editor.continueReplace() }
        // The editor writes its text to the draft first.
        eventually("The save has not begun") { true.takeIf { app.saver.isBusy(draft().id) } }
        val other = recovery()
        Thread.sleep(200)
        assertNull(other.state.value)
        mayAnswer.countDown()
        editor.await { !it.isSaving }.isSaved()
    }

    @Test
    fun `the editor of an interrupted replace asks and finishes it`() = with(setup) {
        val id = killedDuringReplace()
        val editor = open(id)
        assertEquals(SaveQuestion.Interrupted("a.txt"), editor.await { it.question != null }.question)
        editor.after { continueReplace() }.isSaved()
        assertEquals(mapOf("a.txt" to "mine"), nas.files.toMap())

        val launcher = launcher()
        onMain { launcher.edit(ref("a.txt")) }
        assertTrue(runBlocking { launcher.state.first { it != null } } is EditorLaunch.Open)
    }

    // Leaving

    @Test
    fun `a save before leaving closes the editor after the questions`() {
        nas.duplicates = Duplicates.ERROR
        val editor = setup.edit("a.txt").typed("mine")
        val asked = editor.after { save(thenLeave = true) }
        asked.asks(SaveResult.NeedsGuardedReplace::class)
        assertFalse(asked.isClosed)
        editor.after { replace() }
        runBlocking { withTimeout(10_000) { editor.state.first { it.isClosed } } }
        assertTrue(setup.drafts().isEmpty())
        assertEquals("mine", nas.files["a.txt"])
    }
}
