package me.azraftaohid.miniclient.editing

import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.protocol.serverErrorOf
import me.azraftaohid.miniclient.storage.allFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Killing the app loses at most what was not written yet (`INV-17`, `EDIT-03`). */
class DraftStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val store by lazy { DraftStore(folder.root) }
    private val root get() = folder.root.resolve(DraftStore.PATH)

    private fun ref(name: String, serverId: String = "a") = RemoteRef(serverId, RemotePath(listOf("docs", name)))

    private suspend fun create(name: String, text: String = "old", serverId: String = "a") =
        store.create(ref(name, serverId), TextDocument(text), sha256Of(text.toByteArray()))

    /** As after a restart. */
    private suspend fun reread(id: String) = DraftStore(folder.root).find(id)

    private fun fileOf(draft: Draft) = root.resolve(draft.id).resolve("draft.json")
    private fun unfinishedFileOf(draft: Draft) = root.resolve(draft.id).resolve("draft.json.tmp")

    @Test
    fun `a draft survives a restart with everything that a save needs`() = runBlocking {
        val copy = RemotePath(listOf("docs", "a-1.txt"))
        val created = store.create(ref("a.txt"), TextDocument("x\n", hasByteOrderMark = true, usesCrLf = true), "0a", isSymlink = true)
        val progress = ActiveSave(SaveStep.RENAMED, created.path, "0b", originalSha256 = "0a", copy = copy)
        val updated = store.update(created.id) { it.copy(activeSave = progress) }

        val draft = requireNotNull(reread(created.id))
        assertEquals(updated, draft)
        assertEquals("a", draft.serverId)
        assertEquals(ref("a.txt").path, draft.path)
        assertEquals("0a", draft.baselineSha256)
        assertEquals(progress, draft.activeSave)
        assertTrue(draft.isSymlink)
        assertFalse(draft.isNewFile)
        assertArrayEquals("\uFEFFx\r\n".toByteArray(), draft.document.encode())
        assertEquals(listOf("draft.json"), root.resolve(draft.id).list()?.toList())
    }

    @Test
    fun `text survives exactly`() = runBlocking {
        val draft = create("a.txt")
        for (text in listOf("", "a\r\nb\rc\n", "\"quotes\" \\ \t", "日本語 😀 é", "\u2028\u0001", "x".repeat(1_100_000))) {
            store.updateText(draft.id, text)
            assertEquals(text, reread(draft.id)?.document?.text)
        }
    }

    @Test
    fun `a write that was cut off changes nothing`() = runBlocking {
        val draft = create("a.txt")
        store.updateText(draft.id, "first")
        unfinishedFileOf(draft).writeText("""{"id":"${draft.id}","docu""")
        assertEquals("first", reread(draft.id)?.document?.text)

        // Neither the leftover nor its content gets into the next version.
        store.updateText(draft.id, "2")
        assertEquals("2", reread(draft.id)?.document?.text)
        assertEquals(listOf("draft.json"), root.resolve(draft.id).list()?.toList())
    }

    @Test
    fun `a write that fails is reported and keeps the last version`() = runBlocking {
        val draft = create("a.txt")
        store.updateText(draft.id, "first")
        // Takes the place of a full disk.
        unfinishedFileOf(draft).resolve("x").mkdirs()
        assertEquals(ServerError.CannotStore, serverErrorOf { store.updateText(draft.id, "second") })
        assertEquals("first", reread(draft.id)?.document?.text)
    }

    @Test
    fun `a draft that cannot be created leaves nothing behind`() {
        root.writeText("not a folder")
        assertEquals(ServerError.CannotStore, serverErrorOf { create("a.txt") })
        assertEquals(listOf(root), folder.root.allFiles())
    }

    @Test
    fun `a draft is dirty exactly while its text differs from the server`() = runBlocking {
        val draft = store.create(ref("a.txt"), TextDocument("a\n", usesCrLf = true), sha256Of("a\r\n".toByteArray()))
        assertFalse(draft.isDirty)
        assertEquals(true, store.updateText(draft.id, "b\n")?.isDirty)
        assertEquals(true, reread(draft.id)?.isDirty)
        assertEquals("Undone", false, store.updateText(draft.id, "a\n")?.isDirty)

        val new = store.create(ref("new.txt"), TextDocument(""))
        assertTrue(new.isNewFile)
        assertFalse(new.isDirty)
        assertEquals(true, store.updateText(new.id, "x")?.isDirty)
        assertEquals(false, store.update(new.id) { it.copy(baselineSha256 = sha256Of("x".toByteArray())) }?.isDirty)
    }

    @Test
    fun `changes are made in the order of the calls`() = runBlocking {
        val draft = create("a.txt")
        repeat(20) {
            // Like an editor, which does not wait for one write before it starts the next.
            List(10) { launch(start = CoroutineStart.UNDISPATCHED) { store.updateText(draft.id, "$it") } }.joinAll()
            assertEquals("9", reread(draft.id)?.document?.text)
        }
    }

    @Test
    fun `an editor and a save can change the same draft at the same time`() = runBlocking {
        val draft = create("a.txt")
        repeat(50) { round ->
            val typing = launch(Dispatchers.Default) { store.updateText(draft.id, "text $round") }
            val saving = launch(Dispatchers.Default) { store.update(draft.id) { it.copy(baselineSha256 = "$round") } }
            typing.join()
            saving.join()
            val stored = requireNotNull(reread(draft.id))
            assertEquals("text $round" to "$round", stored.document.text to stored.baselineSha256)
        }
    }

    @Test
    fun `a deleted draft stays deleted`() = runBlocking {
        val draft = create("a.txt")
        store.delete(draft.id)
        assertNull(store.updateText(draft.id, "late"))
        assertNull(store.update(draft.id) { it })
        assertNull(store.find(draft.id))
        assertEquals(emptyList<File>(), root.allFiles())
        store.delete(draft.id)
    }

    @Test
    fun `an ID can never stand for another folder`() {
        runBlocking { create("a.txt") }
        for (id in listOf("", ".", "..", "../drafts")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.delete(id) } }
        }
        assertEquals(1, root.allFiles().size)
    }

    @Test
    fun `only a draft with work is found and kept`() = runBlocking {
        suspend fun find(name: String, serverId: String = "a") =
            store.findWork(serverId) { it.path == ref(name).path }?.id

        val first = create("a.txt")
        val other = create("a.txt", serverId = "b")
        assertNull("Nothing was changed yet", find("a.txt"))
        store.updateText(first.id, "new")
        store.updateText(other.id, "new")
        assertEquals(first.id, find("a.txt"))
        assertEquals(other.id, find("a.txt", serverId = "b"))
        assertNull(find("A.txt"))

        // A Save As can lead to a file that already has a draft.
        Thread.sleep(5)
        val second = create("a.txt")
        store.updateText(second.id, "newest")
        assertEquals(second.id, find("a.txt"))

        // A finished text can still have a file on the server that only the draft knows.
        val replaced = create("b.txt")
        val progress = ActiveSave(SaveStep.DELETE_ORIGINAL, replaced.path, "0b", "0a", copy = ref("copy").path)
        store.update(replaced.id) { it.withJournals(replace = progress) }
        assertEquals(replaced.id, find("b.txt"))

        create("c.txt")
        store.createUnloaded(ref("d.txt"), isSymlink = false)
        store.deleteUnused()
        assertEquals(setOf(first.id, second.id, replaced.id), store.listFor("a").map { it.id }.toSet())
    }

    @Test
    fun `a file that was not read yet has no text to store`() = runBlocking {
        val draft = store.createUnloaded(ref("a.txt"), isSymlink = true)
        assertFalse(draft.isLoaded || draft.hasWork || draft.isNewFile)
        assertThrows(IllegalStateException::class.java) { runBlocking { store.updateText(draft.id, "") } }

        val loaded = requireNotNull(store.loaded(draft.id, TextDocument("old"), sha256Of("old".toByteArray())))
        assertTrue(loaded.isLoaded && loaded.isSymlink)
        assertFalse(loaded.hasWork || loaded.isNewFile)
        assertTrue(requireNotNull(store.updateText(draft.id, "new")).hasWork)
    }

    @Test
    fun `only the drafts of one server are listed and deleted`() = runBlocking {
        val drafts = listOf(create("a.txt"), create("b.txt"))
        val other = create("a.txt", serverId = "b")
        assertEquals(drafts.toSet(), store.listFor("a").toSet())

        store.deleteForServer("a")
        assertEquals(emptyList<Draft>(), store.listFor("a"))
        assertEquals(listOf(other), store.listFor("b"))
        assertEquals(listOf(fileOf(other)), root.allFiles())
    }

    @Test
    fun `interrupted replaces are found on all servers`() = runBlocking {
        val drafts = SaveStep.entries.associateWith { create("$it.txt", serverId = "server ${it.ordinal % 2}") }
        create("untouched.txt")
        for ((step, draft) in drafts) {
            val progress = ActiveSave(step, draft.path, "0b", originalSha256 = null, copy = draft.path)
            val isReplace = step >= SaveStep.UPLOAD_COPY
            store.update(draft.id) { if (isReplace) it.withJournals(replace = progress) else it.withJournals(progress) }
        }
        val expected = drafts - setOf(SaveStep.UPLOAD, SaveStep.RENAMED)
        assertEquals(5, expected.size)
        val found = DraftStore(folder.root).listUnfinishedReplaces()
        assertEquals(expected.values.map { it.id }.toSet(), found.map { it.id }.toSet())
    }

    @Test
    fun `no copy on the server is forgotten by accident`() = runBlocking {
        val (first, second, third) = List(3) { RemotePath(listOf("copy $it")) }
        fun save(copy: RemotePath, step: SaveStep = SaveStep.RENAMED) =
            ActiveSave(step, ref("a.txt").path, "0b", originalSha256 = null, copy = copy)

        val draft = create("a.txt").withJournals(save(first), save(second, SaveStep.CHECK_ORIGINAL))
        assertEquals(emptyList<RemotePath>(), draft.leftovers)
        // Another save takes the place of the first one, and the replace goes on.
        val next = draft.withJournals(save = save(third))
        assertEquals(listOf(first), next.leftovers)
        assertEquals(draft.unfinishedReplace, next.unfinishedReplace)
        // A copy that is in use is not left over.
        assertEquals(listOf(third), next.withJournals(save = save(first)).leftovers)
        assertEquals(listOf(first, third, second), next.withJournals(save = null, replace = null).leftovers)

        val decided = next.without(second)
        assertNull(decided.unfinishedReplace)
        assertEquals(next.activeSave to listOf(first), decided.activeSave to decided.leftovers)
        assertEquals(emptyList<RemotePath>(), decided.without(first).leftovers)
    }

    @Test
    fun `a storage error does not make a draft look deleted`() {
        val draft = runBlocking { create("a.txt") }
        // Opening a folder as a file fails, like any file on a disk with problems.
        assertTrue(fileOf(draft).delete() && fileOf(draft).mkdir())
        val calls = listOf<suspend () -> Unit>(
            { store.find(draft.id) },
            { store.updateText(draft.id, "x") },
            // It could be a draft of another server.
            { store.deleteForServer("b") },
        )
        for (call in calls) assertEquals(ServerError.CannotStore, serverErrorOf(call))
        assertTrue(fileOf(draft).exists())
    }

    @Test
    fun `a damaged draft disturbs no other and goes with the next server`() = runBlocking {
        val good = create("a.txt")
        val damaged = listOf("", "{", """{"id":"x"}""", "null").map { content ->
            create("b.txt").also { fileOf(it).writeText(content) }
        }
        // The app was killed while it created this one.
        val unfinished = create("c.txt").also { assertTrue(fileOf(it).renameTo(unfinishedFileOf(it))) }
        for (draft in damaged + unfinished) {
            assertNull(store.find(draft.id))
            assertNull(store.updateText(draft.id, "x"))
        }
        assertEquals(listOf(good), store.listFor("a"))

        // Nobody can tell that its text did not belong to this server (INV-8).
        store.deleteForServer("b")
        assertNotNull(store.find(good.id))
        assertEquals(listOf(fileOf(good)), root.allFiles())
    }
}
