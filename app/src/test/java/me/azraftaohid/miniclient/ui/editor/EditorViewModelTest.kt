package me.azraftaohid.miniclient.ui.editor

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.FakeMiniserve.Duplicates
import mockwebserver3.MockResponse
import okio.Buffer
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

class EditorViewModelTest {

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

    private fun file(bytes: ByteArray) = MockResponse.Builder()
        .setHeader("Content-Disposition", "inline; filename=\"a.txt\"")
        .body(Buffer().write(bytes))
        .build()

    // Loading

    @Test
    fun `nothing can be saved while the file loads`() = with(setup) {
        val mayAnswer = CountDownLatch(1)
        nas.before = { if (it == "read a.txt") mayAnswer.await(10, TimeUnit.SECONDS) }
        val editor = edit("a.txt")
        editor.await { it.name == "a.txt" }
        onMain { editor.save() }
        assertFalse(editor.state.value.isSaving)
        mayAnswer.countDown()
        assertEquals("old", editor.awaitText().text.text.toString())
        assertEquals(emptyList<String>(), nas.uploads)
        assertEquals("One request for the content", 1, nas.log.count { it == "read a.txt" })
    }

    @Test
    fun `nothing can be saved after a failed load`() = with(setup) {
        nas.instead = { MockResponse(code = 500).takeIf { _ -> it == "read a.txt" } }
        val editor = edit("a.txt")
        val failure = editor.await { it.content is EditorContent.Failed }.content as EditorContent.Failed
        assertEquals(500, (failure.error as ServerError.Http).status)
        onMain { editor.save() }
        onMain { editor.onHidden() }
        assertFalse(editor.state.value.isSaving)
        assertFalse(draft().isLoaded)

        nas.instead = { null }
        onMain { editor.load() }
        assertEquals("old", editor.awaitText().text.text.toString())
        assertEquals(emptyList<String>(), nas.uploads)
        assertEquals("old", nas.files["a.txt"])
    }

    @Test
    fun `files that cannot be written back or are too large are not edited`() = with(setup) {
        val limit = Limits.EDIT_TEXT.toInt()
        for (bytes in listOf(byteArrayOf(0x63, 0xE9.toByte()), byteArrayOf(0x61, 0), ByteArray(limit + 1) { 0x61 })) {
            nas.instead = { file(bytes).takeIf { _ -> it == "read a.txt" } }
            val editor = edit("a.txt")
            val content = editor.await { it.content is EditorContent.ReadOnly }.content as EditorContent.ReadOnly
            assertEquals(ref("a.txt"), content.file)
            onMain { editor.save() }
            assertFalse(editor.state.value.isSaving)
            onMain { editor.leave() }
            editor.await { it.isClosed }
            assertTrue(drafts().isEmpty())
        }
        nas.instead = { file(ByteArray(limit) { 0x61 }).takeIf { _ -> it == "read a.txt" } }
        assertEquals(limit, edit("a.txt").awaitText().text.text.length)
        assertEquals(emptyList<String>(), nas.uploads)
    }

    // The draft

    @Test
    fun `constant typing reaches the draft within a second`() = with(setup) {
        val editor = edit("a.txt")
        editor.awaitText()
        val typed = mutableListOf<Pair<Long, Int>>()
        for (length in 1..60) {
            editor.type("x".repeat(length))
            typed += System.nanoTime() to length
            Thread.sleep(40)
            val stored = draft().document.text.takeIf { it != "old" }?.length ?: 0
            val lost = typed.firstOrNull { it.second > stored } ?: continue
            val age = (System.nanoTime() - lost.first) / 1_000_000
            assertTrue("$age ms old text is not stored", age < 1_000)
        }
        eventually("The rest") { draft().takeIf { it.document.text.length == 60 } }
        assertTrue(editor.await { it.hasChanges }.hasChanges)
    }

    @Test
    fun `hiding the screen stores the text at once`() = with(setup) {
        val editor = edit("a.txt")
        editor.type("new")
        onMain { editor.onHidden() }
        kill(editor)
        eventually("The draft") { draft().takeIf { it.document.text == "new" } }
        Unit
    }

    @Test
    fun `after a restart the text returns without a question or a request`() = with(setup) {
        val first = edit("a.txt")
        first.type("new")
        onMain { first.onHidden() }
        eventually("The draft") { draft().takeIf { it.isDirty } }
        kill(first)
        nas.log.clear()

        val second = open(draft().id)
        assertEquals("new", second.awaitText().text.text.toString())
        assertTrue(second.state.value.hasChanges)
        assertNull(second.state.value.leaving)
        assertEquals(emptyList<String>(), nas.log)
        assertNull(second.saveNow().notice)
        assertEquals("new", nas.files["a.txt"])
    }

    @Test
    fun `an editor closes when its server is deleted`() = with(setup) {
        val editor = edit("a.txt")
        editor.type("new")
        runBlocking { app.remover.remove("a") }
        onMain { editor.onShown() }
        editor.await { it.isClosed }
        assertTrue(drafts().isEmpty())
        assertTrue(open("gone").await { it.isClosed }.isClosed)
    }

    // New files

    @Test
    fun `a new file is renamed, saved and edited further`() = with(setup) {
        val launcher = launcher()
        onMain { launcher.createFile(ref("x").copy(path = RemotePath.ROOT), setOf("a.txt", "notes.md")) }
        val editor = open(launcher.awaitOpen())
        assertEquals("notes-2.md", editor.awaitText().name.text.toString())
        editor.type("one")
        editor.rename("b.md")
        eventually("The name") { draft().takeIf { it.path == RemotePath(listOf("b.md")) } }

        for (bad in listOf("", "x/y", "..")) {
            editor.rename(bad)
            onMain { editor.save() }
            assertFalse(bad, editor.state.value.isSaving)
        }
        editor.rename("c.md")
        val saved = editor.saveNow()
        assertNull(saved.notice)
        assertFalse(saved.canRename || saved.hasChanges)
        assertEquals("c.md", saved.name)
        assertEquals(listOf("upload c.md"), nas.uploads)

        editor.type("two")
        onMain { editor.onHidden() }
        editor.await { it.hasChanges }
        val again = open(draft().id)
        assertEquals("two", again.awaitText().text.text.toString())
        assertFalse(again.state.value.canRename)
        assertNull(again.saveNow().notice)
        assertEquals("two", nas.files["c.md"])
    }

    // Saving

    @Test
    fun `text typed during a save stays unsaved`() = with(setup) {
        val mayAnswer = CountDownLatch(1)
        nas.before = { if (it.startsWith("upload")) mayAnswer.await(10, TimeUnit.SECONDS) }
        val editor = edit("a.txt")
        editor.type("one")
        onMain { editor.save() }
        eventually("The upload") { nas.uploads.firstOrNull() }
        editor.type("two")
        onMain { editor.save() }
        mayAnswer.countDown()
        editor.await { !it.isSaving }
        assertTrue(editor.state.value.isSaving.not())
        eventually("The newer text") { draft().takeIf { it.document.text == "two" && it.isDirty } }
        assertEquals("one", nas.files["a.txt"])
        assertNull(editor.saveNow().notice)
        assertEquals("two", nas.files["a.txt"])
        assertFalse(draft().hasWork)
    }

    @Test
    fun `a save that needs an answer keeps the text as a draft`() = with(setup) {
        val editor = edit("a.txt")
        editor.type("mine")
        nas.files["a.txt"] = "theirs"
        assertNotNull(editor.saveNow().question)
        nas.files["a.txt"] = "old"
        nas.duplicates = Duplicates.ERROR
        assertNotNull(editor.saveNow().question)
        nas.instead = { MockResponse(code = 500) }
        assertNotNull(editor.saveNow().notice)
        assertEquals("old", nas.files["a.txt"])
        assertEquals("mine", draft().document.text)
        assertTrue(draft().isDirty)
    }

    // Leaving

    @Test
    fun `leaving without changes removes the draft`() = with(setup) {
        val editor = edit("a.txt")
        editor.type("new")
        editor.type("old")
        onMain { editor.leave() }
        assertNull(editor.await { it.isClosed }.leaving)
        assertTrue(drafts().isEmpty())
    }

    @Test
    fun `leaving with changes offers to keep, discard or save them`() = with(setup) {
        fun leaving(): EditorViewModel = edit("a.txt").also {
            it.type("new")
            onMain { it.leave() }
            assertEquals(LeaveQuestion(canKeep = true, canDiscard = true), it.await { state -> state.leaving != null }.leaving)
            assertFalse(it.state.value.isClosed)
        }

        val kept = leaving()
        onMain { kept.stay() }
        assertNull(kept.state.value.leaving)
        onMain { kept.leave() }
        kept.await { it.leaving != null }
        onMain { kept.keepDraft() }
        kept.await { it.isClosed }
        assertEquals("new", draft().document.text)
        runBlocking { app.drafts.delete(draft().id) }

        val discarded = leaving()
        onMain { discarded.discard() }
        discarded.await { it.isClosed }
        assertTrue(drafts().isEmpty())
        assertEquals("old", nas.files["a.txt"])

        val saved = leaving()
        onMain { saved.save(thenLeave = true) }
        saved.await { it.isClosed }
        assertTrue(drafts().isEmpty())
        assertEquals("new", nas.files["a.txt"])
    }

    @Test
    fun `leaving stays open if the save fails`() = with(setup) {
        val editor = edit("a.txt")
        editor.type("new")
        onMain { editor.leave() }
        editor.await { it.leaving != null }
        nas.instead = { MockResponse(code = 500) }
        onMain { editor.save(thenLeave = true) }
        assertNotNull(editor.await { !it.isSaving }.notice)
        assertFalse(editor.state.value.isClosed)
        assertEquals("new", draft().document.text)
    }

    // The earlier draft

    private fun EditorLauncher.await(condition: (EditorLaunch?) -> Boolean): EditorLaunch? =
        runBlocking { withTimeout(10_000) { state.first(condition) } }

    private fun EditorLauncher.awaitOpen(): String = (await { it is EditorLaunch.Open } as EditorLaunch.Open).draftId

    private fun keepDraft(name: String, text: String): String = with(setup) {
        val editor = edit(name)
        editor.type(text)
        onMain { editor.onHidden() }
        val id = eventually("The draft") { drafts().find { it.document.text == text } }.id
        kill(editor)
        id
    }

    @Test
    fun `an earlier draft is resumed`() = with(setup) {
        val id = keepDraft("a.txt", "new")
        val launcher = launcher()
        onMain { launcher.edit(ref("a.txt")) }
        val question = launcher.await { it != null }
        assertEquals(EditorLaunch.AskAboutDraft(id, "a.txt", isInterrupted = false), question)
        onMain { launcher.resume() }
        assertEquals(id, launcher.awaitOpen())
        assertEquals("new", open(id).awaitText().text.text.toString())
    }

    @Test
    fun `an earlier draft is discarded`() = with(setup) {
        val id = keepDraft("a.txt", "new")
        val launcher = launcher()
        onMain { launcher.edit(ref("a.txt")) }
        launcher.await { it is EditorLaunch.AskAboutDraft }
        onMain { launcher.dismiss() }
        assertEquals("Cancelling decides nothing", id, draft().id)
        onMain { launcher.edit(ref("a.txt")) }
        launcher.await { it is EditorLaunch.AskAboutDraft }
        onMain { launcher.discard() }
        val fresh = launcher.awaitOpen()
        assertEquals(listOf(fresh), drafts().map { it.id })
        assertEquals("old", open(fresh).awaitText().text.text.toString())
    }

    @Test
    fun `other files and unchanged drafts lead to no question`() = with(setup) {
        nas.files["b.txt"] = "b"
        val id = keepDraft("a.txt", "new")
        val unused = edit("b.txt")
        unused.awaitText()
        kill(unused)
        val launcher = launcher()
        onMain { launcher.edit(ref("b.txt")) }
        val fresh = launcher.awaitOpen()
        assertEquals(setOf(id, fresh), drafts().map { it.id }.toSet())
    }

    @Test
    fun `an open editor without changes keeps its draft when another one opens`() = with(setup) {
        nas.files["b.txt"] = "b"
        val editor = edit("a.txt")
        editor.awaitText()
        val launcher = launcher()
        onMain { launcher.edit(ref("b.txt")) }
        launcher.awaitOpen()
        assertEquals(setOf("a.txt", "b.txt"), drafts().map { it.path.name }.toSet())
        onMain { editor.onShown() }
        Thread.sleep(100)
        assertFalse(editor.state.value.isClosed)
    }

    @Test
    fun `a new file that was never saved is found again`() = with(setup) {
        val root = ref("x").copy(path = RemotePath.ROOT)
        val launcher = launcher()
        onMain { launcher.createFile(root, setOf("a.txt")) }
        val editor = open(launcher.awaitOpen())
        editor.type("new")
        onMain { editor.onHidden() }
        eventually("The draft") { draft().takeIf { it.isDirty } }
        onMain { launcher.dismiss() }

        onMain { launcher.createFile(root, setOf("a.txt")) }
        val question = launcher.await { it != null } as EditorLaunch.AskAboutDraft
        assertEquals(draft().id to "notes.md", question.draftId to question.name)
    }
}
