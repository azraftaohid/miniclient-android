package me.azraftaohid.miniclient.storage

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JsonStoreTest {

    @Serializable
    private data class Note(val text: String = "", val count: Int = 0)

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var noBackup: File
    private val damaged get() = noBackup.resolve("damaged")

    @Before
    fun setUp() {
        file = folder.root.resolve("files/datastore/notes.json")
        noBackup = folder.root.resolve("no_backup")
    }

    private fun <T> withStore(block: suspend (JsonStore<Note>) -> T): T =
        withStores { block(JsonStore(file, noBackup, Note.serializer(), Note(), it)) }

    private fun writeRaw(bytes: ByteArray) {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    @Test
    fun `without a file there is the default, and nothing is reported as damaged`() {
        assertEquals(Note(), withStore { it.data.first() })
        assertFalse(damaged.exists())
    }

    @Test
    fun `content survives a restart`() {
        withStore { it.update { Note("ä \"日本\"\n", 1) } }
        assertEquals(Note("ä \"日本\"\n", 1), withStore { it.data.first() })
        assertEquals(listOf(file), folder.root.allFiles())
    }

    @Test
    fun `simultaneous updates are all kept`() {
        withStore { store ->
            coroutineScope { List(50) { async { store.update { it.copy(count = it.count + 1) } } }.awaitAll() }
        }
        assertEquals(50, withStore { it.data.first() }.count)
    }

    @Test
    fun `an update that fails changes nothing`() {
        withStore { it.update { Note("kept") } }
        val before = file.readBytes()
        assertThrows(IllegalStateException::class.java) { withStore { it.update { error("failed") } } }
        assertArrayEquals(before, file.readBytes())
        assertEquals(Note("kept"), withStore { it.data.first() })
    }

    @Test
    fun `a damaged file is copied before it is replaced`() {
        val contents = listOf(
            """{"text":"cut o""".toByteArray(),
            "[]".toByteArray(),
            """{"count":"many"}""".toByteArray(),
            ByteArray(0),
            ByteArray(100),
            """{"text":"""".toByteArray() + 0xFF.toByte() + "\"}".toByteArray(),
        )
        for (content in contents) {
            damaged.deleteRecursively()
            writeRaw(content)

            assertEquals(Note(), withStore { it.data.first() })

            val copy = damaged.listFiles().orEmpty().single()
            assertTrue(copy.name, Regex("""notes\.json-\d+""").matches(copy.name))
            assertArrayEquals(content, copy.readBytes())
        }
    }

    @Test
    fun `the store works after the file was damaged`() {
        writeRaw("broken".toByteArray())
        withStore { it.update { note -> note.copy(count = note.count + 1) } }
        assertEquals(Note(count = 1), withStore { it.data.first() })
        assertEquals(1, damaged.listFiles().orEmpty().size)
    }

    @Test
    fun `the app still starts if the damaged file cannot be copied`() {
        writeRaw("broken".toByteArray())
        // A file where the folder should be.
        noBackup.writeText("")
        assertEquals(Note(), withStore { it.data.first() })
    }

    @Test
    fun `values from another version of the app are not damage`() {
        writeRaw("""{"text":"a","new":{"x":1}}""".toByteArray())
        assertEquals(Note("a"), withStore { it.data.first() })
        assertFalse(damaged.exists())
    }
}
