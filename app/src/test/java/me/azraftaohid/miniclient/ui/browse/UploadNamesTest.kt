package me.azraftaohid.miniclient.ui.browse

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.editing.FakeMiniserve
import me.azraftaohid.miniclient.editing.quickWebServer
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.TransferItem
import me.azraftaohid.miniclient.transfers.TransferState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Choosing files for an upload: what the pickers offer, and what happens to existing names (`R-18`, `INV-22`). */
@OptIn(ExperimentalCoroutinesApi::class)
class UploadNamesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val nas = FakeMiniserve()
    private val server = quickWebServer(nas)
    private lateinit var app: BrowseSetup

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        server.start()
        app = BrowseSetup(folder.root)
        app.save(server.address())
    }

    @After
    fun stop() {
        app.close()
        server.close()
        Dispatchers.resetMain()
    }

    // The pickers

    /** What Android 10 knows. */
    private val androidTypes = mapOf(
        "md" to "text/markdown", "jpg" to "image/jpeg", "png" to "image/png", "mp4" to "video/mp4",
        "pdf" to "application/pdf",
    )

    private fun assertOffers(documents: List<String>, media: MediaChoice?, vararg accepted: String) =
        assertEquals(accepted.toList().toString(), UploadTypes(documents, media), UploadTypes.of(accepted.toList(), androidTypes::get))

    @Test
    fun `without a limit, everything is offered`() {
        assertOffers(listOf("*/*"), MediaChoice.BOTH)
        assertOffers(listOf("*/*"), MediaChoice.BOTH, "*/*")
    }

    @Test
    fun `the types of the option -m are offered as they are`() {
        assertOffers(listOf("image/*"), MediaChoice.IMAGES, "image/*")
        assertOffers(listOf("video/*"), MediaChoice.VIDEOS, "video/*")
        assertOffers(listOf("image/*", "video/*"), MediaChoice.BOTH, "image/*", "video/*")
        assertOffers(listOf("audio/*"), null, "audio/*")
        assertOffers(listOf("audio/*", "image/*"), MediaChoice.IMAGES, "audio/*", "image/*")
        assertOffers(listOf("application/pdf"), null, "application/pdf")
    }

    @Test
    fun `extensions become types`() {
        assertOffers(listOf("text/markdown"), null, ".md")
        assertOffers(listOf("image/jpeg"), MediaChoice.IMAGES, ".JPG")
        assertOffers(listOf("image/jpeg", "video/mp4"), MediaChoice.BOTH, ".jpg", ".mp4", "image/jpeg")
        assertOffers(listOf("application/pdf"), null, "pdf")
    }

    @Test
    fun `one unknown extension shows all files, because the picker would hide its files`() {
        assertOffers(listOf("*/*"), null, ".kt")
        assertOffers(listOf("*/*"), null, ".md", ".yaml")
        assertOffers(listOf("*/*"), MediaChoice.IMAGES, ".kt", ".jpg")
    }

    // Existing names

    private fun choose(vararg names: String): List<String> = names.map { app.sources.add(it, "new $it".toByteArray()) }

    /** Waits until [count] transfers have ended or wait, and returns all of them. */
    private fun awaitUploads(count: Int): List<TransferItem> = runBlocking {
        withTimeout(10_000) {
            app.transfers.items.first { all ->
                all.count { !it.state.isUnfinished || it.state == TransferState.NEEDS_DECISION } == count && all.size == count
            }
        }
    }

    /** Opens a folder that has the first three of ten files, chooses all ten, and answers once. */
    private fun uploadTen(choice: ExistingName): List<TransferItem> {
        val names = List(10) { "f$it.txt" }
        for (name in names.take(3)) nas.files[name] = "old $name"
        val screen = app.open()
        screen.awaitLoaded()
        screen.upload(choose(*names.toTypedArray()))
        val question = runBlocking { withTimeout(10_000) { screen.uploads.question.first { it != null } } }
        assertEquals(names.take(3), question?.files?.map { it.name })
        // Whatever the answer is, the others do not have to wait for it.
        awaitUploads(7)

        screen.uploads.answer(choice, isForAll = true)
        assertNull("There is only one question", screen.uploads.question.value)
        return awaitUploads(if (choice == ExistingName.SKIP) 7 else 10)
            .onEach { assertEquals("$it", TransferState.COMPLETED to null, it.state to it.message) }
    }

    private fun contents(prefix: String, numbers: IntRange) = numbers.associate { "f$it.txt" to "$prefix f$it.txt" }

    @Test
    fun `keeping both answers for all three of ten files`() {
        uploadTen(ExistingName.KEEP_BOTH)
        val copies = (0..2).associate { "f$it-1.txt" to "new f$it.txt" }
        assertEquals(contents("old", 0..2) + copies + contents("new", 3..9), nas.files.toMap())
    }

    @Test
    fun `replacing answers for all three of ten files`() {
        uploadTen(ExistingName.REPLACE)
        assertEquals(contents("new", 0..9), nas.files.toMap())
    }

    @Test
    fun `skipping answers for all three of ten files`() {
        uploadTen(ExistingName.SKIP)
        assertEquals(contents("old", 0..2) + contents("new", 3..9), nas.files.toMap())
    }

    @Test
    fun `every file can have its own answer`() {
        for (name in listOf("a", "b", "c", "d")) nas.files[name] = "old $name"
        val screen = app.open()
        screen.awaitLoaded()
        screen.upload(choose("a", "b", "c", "d"))
        fun shown() = screen.uploads.question.value?.files?.map { it.name }
        runBlocking { withTimeout(10_000) { screen.uploads.question.first { it != null } } }

        screen.uploads.answer(ExistingName.REPLACE, isForAll = false)
        assertEquals(listOf("b", "c", "d"), shown())
        screen.uploads.answer(ExistingName.SKIP, isForAll = false)
        screen.uploads.answer(ExistingName.KEEP_BOTH, isForAll = false)
        assertEquals(listOf("d"), shown())
        screen.uploads.dismiss()
        assertNull(shown())
        awaitUploads(2)
        assertEquals(
            mapOf("a" to "new a", "b" to "old b", "c" to "old c", "c-1" to "new c", "d" to "old d"), nas.files.toMap(),
        )
    }

    @Test
    fun `chosen files with the same name never replace each other`() {
        nas.files["a.txt"] = "old"
        val screen = app.open()
        screen.awaitLoaded()
        screen.upload(choose("b.txt", "b.txt", "a.txt", "a.txt"))
        runBlocking { withTimeout(10_000) { screen.uploads.question.first { it != null } } }
        screen.uploads.answer(ExistingName.REPLACE, isForAll = true)
        awaitUploads(4)
        assertEquals(setOf("a.txt", "a-1.txt", "b.txt", "b-1.txt"), nas.files.keys.toSet())
        assertEquals("new a.txt", nas.files["a.txt"])
    }

    // Afterwards (`INV-26`)

    @Test
    fun `only the folder that was uploaded to loads again`() {
        nas.folders += "sub"
        val target = app.open()
        target.awaitLoaded()
        val other = app.open(RemotePath(listOf("sub")))
        val before = other.awaitLoaded().page
        target.upload(choose("a.txt"))
        awaitUploads(1)
        target.await { "a.txt" in it.names() && !it.isLoading }
        assertSame(before, other.state.value.page)
        assertEquals(false, other.state.value.isLoading)
    }
}
