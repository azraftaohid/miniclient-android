package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SymbolBarTest {

    /** `|` marks the cursor. Two of them mark a selection. */
    private fun state(marked: String): TextFieldState {
        val first = marked.indexOf('|')
        val last = marked.lastIndexOf('|')
        return TextFieldState(marked.replace("|", ""), TextRange(first, if (last > first) last - 1 else first))
    }

    private fun TextFieldState.marked(): String = StringBuilder(text).apply {
        insert(selection.max, "|")
        if (!selection.collapsed) insert(selection.min, "|")
    }.toString()

    private fun typed(before: String, symbol: Char) = state(before).apply { insertSymbol(symbol) }.marked()

    private fun indented(before: String, indent: String = "  ") = state(before).apply { insertIndent(indent) }.marked()

    @Test
    fun `an opening symbol encloses the selection and keeps it`() {
        for ((opening, closing) in listOf("{}", "()", "[]", "\"\"", "``").map { it[0] to it[1] }) {
            assertEquals("a $opening|bc|$closing d", typed("a |bc| d", opening))
        }
        assertEquals("[(|x|)]", state("|x|").apply { insertSymbol('['); insertSymbol('(') }.marked())
    }

    @Test
    fun `other symbols replace the selection`() {
        for (symbol in "})]#*-/=<>$\\") assertEquals("a $symbol| d", typed("a |bc| d", symbol))
    }

    @Test
    fun `without a selection the cursor goes between a pair`() {
        for (pair in listOf("{}", "()", "[]", "\"\"", "``")) {
            assertEquals("${pair[0]}|${pair[1]}", typed("|", pair[0]))
            assertEquals("a ${pair[0]}|${pair[1]}\nb", typed("a |\nb", pair[0]))
        }
        assertEquals("f(|)", typed("f|", '('))
        assertEquals("(|word", typed("|word", '('))
        assertEquals("say \"hi\"|", typed("say \"hi|", '"'))
        assertEquals("#|", typed("|", '#'))
    }

    @Test
    fun `a closing symbol that is there already is skipped`() {
        assertEquals("f(x)|", typed("f(x|)", ')'))
        assertEquals("\"x\"|", typed("\"x|\"", '"'))
        assertEquals("a}|b", typed("a|b", '}'))
        assertEquals("```|", state("|").apply { repeat(3) { insertSymbol('`') } }.marked())
    }

    @Test
    fun `one undo takes back a symbol with its pair`() {
        val state = state("a |bc| d")
        state.insertSymbol('(')
        state.undoState.undo()
        assertEquals("a bc d", state.text.toString())
        assertTrue(!state.undoState.canUndo)
    }

    @Test
    fun `the tab key indents the cursor or all selected lines`() {
        assertEquals("a  |b", indented("a|b"))
        assertEquals("a  |d", indented("a|bc|d"))
        assertEquals("x\n|  ab\n\n  cd|e", indented("x\na|b\n\ncd|e"))
        assertEquals("|  a\n|b", indented("|a\n|b"))
        assertEquals("\t|", indented("|", indentFor("Makefile", "")))
        assertEquals("\t", indentFor("a.txt", "x:\n\ty"))
        assertEquals("    ", indentFor("a.kt", "x\n    y"))
    }

    @Test
    fun `the bar has every symbol once`() {
        assertEquals("{}()[]\"`#*-/=<>$\\".toSet(), symbols.toSet())
        assertEquals(symbols.size, symbols.toSet().size)
    }
}
