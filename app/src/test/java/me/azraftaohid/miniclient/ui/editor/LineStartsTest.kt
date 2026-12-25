package me.azraftaohid.miniclient.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LineStartsTest {

    @Test
    fun `every line has its number and wrapped parts have none`() {
        val lines = LineStarts("ab\n\ncd\n")
        assertEquals(4, lines.count)
        assertEquals(listOf(1, 2, 3, 4), listOf(0, 3, 4, 7).map(lines::numberAt))
        listOf(1, 2, 5, 6, 8).forEach { assertNull(lines.numberAt(it)) }
    }

    @Test
    fun `long and empty texts are counted`() {
        assertEquals(1, LineStarts("").count)
        val lines = LineStarts("x\n".repeat(20_000))
        assertEquals(20_001, lines.count)
        assertEquals(20_001, lines.numberAt(40_000))
    }
}
