package me.azraftaohid.miniclient.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntaxHighlighterTest {

    private fun colors(code: String, language: String): List<String> =
        SyntaxHighlighter.tokens(code, language).map { "${it.kind} ${code.substring(it.start, it.end)}" }

    @Test
    fun `source code has keywords, types, numbers, strings and comments`() {
        assertEquals(
            listOf("KEYWORD val", "TYPE Int", "NUMBER 0x1F", "STRING \"a \\\" // b\"", "COMMENT // it's 1"),
            colors("val x: Int = 0x1F + \"a \\\" // b\" // it's 1\n", "kotlin"),
        )
        assertEquals(listOf("COMMENT /* a\n b */", "NUMBER 1.5"), colors("/* a\n b */ 1.5", "js"))
        assertEquals(listOf("COMMENT # if", "KEYWORD if"), colors("# if\nif", "python"))
    }

    @Test
    fun `keys are found in data, and tags in markup`() {
        assertEquals(
            listOf("KEY name", "NUMBER 3", "KEY url", "COMMENT # x"),
            colors("name: 3\n  - url: http://a # x", "yaml"),
        )
        assertEquals(listOf("KEY \"a\"", "STRING \"b: c\""), colors("{\n \"a\": \"b: c\"", "json"))
        assertEquals(
            listOf("KEY <a", "STRING \"http://x\"", "KEY >", "COMMENT <!-- 1 -->", "KEY </a", "KEY >"),
            colors("<a href=\"http://x\">it's<!-- 1 --></a>", "xml"),
        )
    }

    @Test
    fun `prose and long texts have no colors`() {
        assertEquals(emptyList<String>(), colors("if 1 isn't 2", "txt"))
        assertTrue(colors("1 ".repeat(75_000), "js").isNotEmpty())
        assertEquals(emptyList<String>(), colors("1 ".repeat(75_001), "js"))
    }

    @Test(timeout = 20_000)
    fun `unusual files neither overflow the stack nor take forever`() {
        val length = SyntaxHighlighter.MAX_LENGTH
        for (part in listOf("\"a", "\\\"", "'", "/*", "<!--", "\n", " ", "- ", "a", "\"", "//", "{\"a\":1,")) {
            val code = part.repeat(length / part.length)
            for (language in listOf("js", "json", "yaml", "xml", "python")) SyntaxHighlighter.tokens(code, language)
        }
    }
}
