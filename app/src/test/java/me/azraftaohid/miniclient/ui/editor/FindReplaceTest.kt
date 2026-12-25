package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Find and replace (`EDIT-04`), and the other settings of the editor. */
class FindReplaceTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val anyCase = FindQuery("cat")
    private val exact = FindQuery("cat", matchCase = true)
    private val text = "Cat cat concat CAT"

    private fun matches(query: FindQuery) = query.matchesIn(text).toList()

    private fun state(text: String = this.text, cursor: Int = 0) = TextFieldState(text, TextRange(cursor))

    @Test
    fun `matches are counted with and without case`() {
        assertEquals(listOf(0, 4, 11, 15), matches(anyCase))
        assertEquals(listOf(4, 11), matches(exact))
        assertEquals(emptyList<Int>(), matches(FindQuery("dog")))
        assertEquals(emptyList<Int>(), matches(FindQuery("")))
        assertEquals("They do not overlap", listOf(0, 2), FindQuery("aa").matchesIn("aaaaa").toList())
    }

    @Test
    fun `next and previous wrap around`() {
        val state = state()
        fun after(move: TextFieldState.(FindQuery) -> Boolean): Int {
            assertTrue(state.move(anyCase))
            assertEquals(3, state.selection.length)
            return state.selection.min
        }
        assertEquals(0, after { selectNearest(it) })
        assertEquals(listOf(4, 11, 15, 0), List(4) { after { selectNext(it) } })
        assertEquals(listOf(15, 11, 4, 0, 15), List(5) { after { selectPrevious(it) } })
        assertFalse(state.selectNext(FindQuery("dog")) || state.selectPrevious(FindQuery("dog")))
        assertEquals(15, state.selection.min)
    }

    @Test
    fun `replace changes the current match and goes on to the next`() {
        val state = state()
        state.selectNearest(anyCase)
        assertEquals(1, state.replaceCurrent(anyCase, "catalog"))
        assertEquals("catalog cat concat CAT", state.text.toString())
        assertEquals("The new text is not a match to go on with", TextRange(8, 11), state.selection)
        assertEquals(1, state.replaceCurrent(anyCase, ""))
        assertEquals("catalog  concat CAT", state.text.toString())
        assertEquals(0, state.replaceCurrent(FindQuery("dog"), "x"))
        state.undoState.undo()
        assertEquals("catalog cat concat CAT", state.text.toString())
    }

    @Test
    fun `replace all counts exactly and is undone in one step`() {
        for ((query, count, result) in listOf(
            Triple(anyCase, 4, "dogs dogs condogs dogs"), Triple(exact, 2, "Cat dogs condogs CAT"),
        )) {
            val state = state(cursor = 8)
            assertEquals(count, state.replaceAll(query, "dogs"))
            assertEquals(result, state.text.toString())
            assertEquals("The cursor stays at its word", "con", result.substring(state.selection.min).take(3))
            state.undoState.undo()
            assertEquals(text, state.text.toString())
            assertFalse(state.undoState.canUndo)
            state.undoState.redo()
            assertEquals(result, state.text.toString())
        }
        val state = state()
        assertEquals(0, state.replaceAll(FindQuery("dog"), "x"))
        assertFalse(state.undoState.canUndo)
        assertEquals("a replacement can contain the query", 3, TextFieldState("aaa").replaceAll(FindQuery("a"), "aa"))
    }

    @Test
    fun `replacing in the largest text is quick`() {
        val state = state("x = 1\n".repeat(170_000))
        val start = System.nanoTime()
        assertEquals(170_000, state.replaceAll(FindQuery("x"), "long name"))
        assertEquals("long name = 1\n".repeat(170_000), state.text.toString())
        assertTrue("${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 2_000_000_000)
    }

    @Test
    fun `reports name the number of replacements`() {
        assertEquals(
            listOf("No matches found", "Replaced 1 occurrence", "Replaced 12 occurrences"),
            listOf(0, 1, 12).map(::replacedReport),
        )
    }

    // The bar

    private fun EditorFind?.count() = this?.countText

    @Test
    fun `the bar shows the live count and what was replaced`() = EditorSetup(folder.root).use { setup ->
        with(setup) {
            nas.files["a.txt"] = text
            val editor = edit("a.txt")
            val field = editor.awaitText().text
            onMain {
                editor.openFind()
                editor.find("cat")
            }
            editor.await { it.find.count() == "1 / 4" }
            onMain { editor.findNext() }
            editor.await { it.find.count() == "2 / 4" }
            onMain { editor.toggleMatchCase() }
            editor.await { it.find.count() == "1 / 2" }
            editor.type("$text cat")
            editor.await { it.find.count() == "3 matches" }

            onMain { editor.setReplacement("dog") }
            onMain { editor.replaceAllMatches() }
            assertEquals("Replaced 3 occurrences", editor.await { it.find?.report != null }.find?.report)
            editor.await { it.find.count() == "0 matches" }
            assertEquals("Cat dog condog CAT dog", field.text.toString())
            onMain { editor.replaceMatch() }
            assertEquals("No matches found", editor.state.value.find?.report)
            onMain { field.undoState.undo() }
            assertEquals("$text cat", field.text.toString())
            editor.await { it.find?.matches?.size == 3 }

            onMain { editor.toggleMatchCase() }
            editor.await { it.find?.matches?.size == 5 }
            onMain { editor.find("") }
            assertEquals("", editor.state.value.find.count())
            onMain { editor.closeFind() }
            assertNull(editor.state.value.find)
        }
    }

    // Other settings

    @Test
    fun `word wrap starts with the setting and changes only this editor`() = EditorSetup(folder.root).use { setup ->
        with(setup) {
            nas.files["a.txt"] = text
            for (wraps in listOf(false, true)) {
                runBlocking { app.settings.update { it.copy(wordWrap = wraps) } }
                val editor = edit("a.txt")
                assertEquals(wraps, editor.await { it.wordWrap != null }.wordWrap)
                onMain { editor.toggleWordWrap() }
                assertEquals(!wraps, editor.state.value.wordWrap)
                runBlocking { app.settings.update { it.copy(lineNumbers = !it.lineNumbers) } }
                Thread.sleep(100)
                assertEquals(!wraps, editor.state.value.wordWrap)
            }
        }
    }

    @Test
    fun `only Markdown has a preview`() = EditorSetup(folder.root).use { setup ->
        with(setup) {
            nas.files += mapOf("a.txt" to "x", "b.md" to "x", "c.markdown" to "x")
            assertNull(edit("a.txt").apply { awaitText() }.state.value.preview)
            for (name in listOf("b.md", "c.markdown")) {
                assertEquals("a/$name", assertPreview(edit(name).apply { awaitText() }))
            }
        }
    }

    private fun assertPreview(editor: EditorViewModel): String {
        assertNotNull(editor.state.value.preview)
        return checkNotNull(editor.state.value.preview).key
    }
}
