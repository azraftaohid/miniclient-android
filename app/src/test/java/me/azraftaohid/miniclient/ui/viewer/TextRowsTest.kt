package me.azraftaohid.miniclient.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRowsTest {

    private fun rowsOf(text: String): List<Pair<Int?, String>> = TextRows(text).run {
        List(size) { lineNumber(it) to text.substring(start(it), end(it)) }
    }

    @Test
    fun `every kind of line break ends a row`() {
        assertEquals(listOf(1 to ""), rowsOf(""))
        assertEquals(listOf(1 to "a", 2 to ""), rowsOf("a\n"))
        assertEquals(listOf(1 to "a", 2 to "b", 3 to "", 4 to "c", 5 to "d"), rowsOf("a\nb\r\n\rc\rd"))
        assertEquals(listOf(1 to "", 2 to "", 3 to ""), rowsOf("\n\n"))
    }

    @Test
    fun `a long line continues in more rows, without a number`() {
        val limit = TextRows.MAX_ROW_LENGTH
        val long = "x".repeat(limit)
        assertEquals(listOf(1 to long, 2 to "y"), rowsOf("$long\ny"))
        assertEquals(listOf(1 to long, null to "x", 2 to "y"), rowsOf("${long}x\r\ny"))
        assertEquals(listOf(1 to long, null to long), rowsOf(long + long))
        // An emoji stays in one piece.
        val emoji = "😀"
        assertEquals(listOf(1 to "x".repeat(limit - 1) + emoji, null to "z"), rowsOf("x".repeat(limit - 1) + emoji + "z"))
    }

    @Test
    fun `an offset leads to its row`() {
        val rows = TextRows("ab\n\ncd\r\ne")
        assertEquals(listOf(0, 0, 0, 1, 2, 2, 2, 2, 3), (0..8).map(rows::rowAt))
        assertEquals(4, rows.lineCount)
    }

    @Test
    fun `wide characters and tabs count twice`() {
        assertEquals(5, TextRows("a\nb\t漢\n").maxColumns)
    }

    @Test
    fun `the longest text of empty lines is still possible`() {
        val rows = TextRows("\n".repeat(4 * 1024 * 1024))
        assertEquals(4 * 1024 * 1024 + 1, rows.size)
        assertTrue(rows.end(rows.size - 1) == rows.text.length)
    }
}
