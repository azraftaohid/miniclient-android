package me.azraftaohid.miniclient.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ErrorPageParserTest {

    private fun page(message: String, navigation: String = "") = """
        <!DOCTYPE html><html><head><meta charset="utf-8"><title>400 Bad Request</title>
        <script>const API_ROUTE = '/__miniserve_internal/api';</script></head>
        <body><div class="error"><p>400 Bad Request</p>$message$navigation<p class="footer"><div class="version">
        <a href="https://github.com/svenstaro/miniserve">miniserve</a>/0.35.0</div></p></div></body></html>
    """.trimIndent()

    private val html = "text/html"

    @Test
    fun `only the explanation is taken from a page`() {
        val message = "<p>Invalid path</p><p>caused by: No such file or directory (os error 2)</p>"
        val expected = "Invalid path\ncaused by: No such file or directory (os error 2)"
        assertEquals(expected, ErrorPageParser.parse(page(message), html))

        val navigation = """<div class="error-nav"><a class="error-back" href="/">Go back to file listing</a></div>"""
        assertEquals(expected, ErrorPageParser.parse(page(message, navigation), "text/html; charset=utf-8"))
    }

    @Test
    fun `escaped text is shown as it was meant`() {
        assertEquals(
            "Route /a&b<c> could not be found",
            ErrorPageParser.parse(page("<p>Route /a&amp;b&lt;c&gt; could not be found</p>"), html),
        )
    }

    @Test
    fun `plain text is used as it is`() {
        val text = "File already exists, and the on_duplicate_files option is set to error out"
        assertEquals(text, ErrorPageParser.parse("$text\n", "text/plain; charset=utf-8"))
        assertEquals("a < b", ErrorPageParser.parse("a < b", "Text/Plain"))
    }

    @Test
    fun `pages from others have no explanation`() {
        assertNull(ErrorPageParser.parse("<html><body><h1>502 Bad Gateway</h1><p>nginx</p></body></html>", html))
        assertNull(ErrorPageParser.parse("""{"error":"no"}""", "application/json"))
        assertNull(ErrorPageParser.parse("something", null))
    }

    @Test
    fun `an empty explanation is none`() {
        assertNull(ErrorPageParser.parse(page(""), html))
        assertNull(ErrorPageParser.parse("", html))
        assertNull(ErrorPageParser.parse(" \n", "text/plain"))
    }

    @Test
    fun `long explanations are cut off`() {
        assertEquals(500, ErrorPageParser.parse("x".repeat(10_000), "text/plain")?.length)
        assertEquals(500, ErrorPageParser.parse(page("<p>${"x".repeat(10_000)}</p>"), html)?.length)
    }
}
