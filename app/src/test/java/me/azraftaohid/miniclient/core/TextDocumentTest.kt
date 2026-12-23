package me.azraftaohid.miniclient.core

import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDocumentTest {

    private val mark = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun decode(bytes: ByteArray) = requireNotNull(TextDocument.decodeOrNull(bytes)) { "Not editable" }

    private fun decode(content: String) = decode(content.toByteArray())

    @Test
    fun `random bytes round-trip exactly or are not editable`() {
        val random = Random(20261223)
        val pieces = listOf(
            "\r\n", "\r\n", "\n", "\r", "a", "line", " ", "é", "漢", "😀", "﻿", " ", "\u0085",
        ).map { it.toByteArray() }
        var editable = 0
        var converted = 0
        repeat(10_000) { round ->
            val bytes = when (round % 4) {
                // Almost never valid.
                0 -> random.nextBytes(random.nextInt(0, 64))
                // Often valid.
                1 -> random.nextBytes(random.nextInt(0, 6))
                else -> ByteArrayOutputStream().apply {
                    if (random.nextInt(4) == 0) write(mark)
                    // The first two pieces alone give files that use only CRLF.
                    val choices = if (round % 4 == 2) pieces else listOf(pieces[0], pieces[4], pieces[7])
                    repeat(random.nextInt(0, 20)) { write(choices.random(random)) }
                    if (random.nextInt(8) == 0) write(random.nextInt(256))
                }.toByteArray()
            }
            // Written differently from the code under test: Java replaces invalid bytes, which changes them.
            val isPlainUtf8 = 0 !in bytes && String(bytes, Charsets.UTF_8).toByteArray().contentEquals(bytes)

            val document = TextDocument.decodeOrNull(bytes)
            assertEquals("Round $round: ${bytes.toList()}", isPlainUtf8, document != null)
            if (document != null) {
                assertArrayEquals("Round $round", bytes, document.encode())
                editable++
                if (document.usesCrLf) converted++
            }
        }
        // Otherwise this test would prove little.
        assertTrue("$editable editable", editable in 4_000..9_000)
        assertTrue("$converted with CRLF", converted > 1_000)
    }

    @Test
    fun `a byte order mark is kept but not shown`() {
        val document = decode(mark + "a\n".toByteArray())
        assertEquals(TextDocument("a\n", hasByteOrderMark = true), document)
        assertArrayEquals(mark + "b".toByteArray(), document.copy(text = "b").encode())
    }

    @Test
    fun `only the first byte order mark is special`() {
        val document = decode(mark + mark + "a".toByteArray())
        assertEquals("﻿a", document.text)
        assertArrayEquals(mark + mark + "a".toByteArray(), document.encode())
        assertEquals(false, decode("a﻿").hasByteOrderMark)
    }

    @Test
    fun `empty files are editable`() {
        assertEquals(TextDocument(""), decode(ByteArray(0)))
        assertEquals(TextDocument("", hasByteOrderMark = true), decode(mark))
        assertArrayEquals(mark, decode(mark).encode())
    }

    @Test
    fun `CRLF is converted when every line uses it`() {
        val document = decode("a\r\n\r\nb\r\n")
        assertEquals(TextDocument("a\n\nb\n", usesCrLf = true), document)
        assertEquals("a\r\nnew\r\n", String(document.copy(text = "a\nnew\n").encode()))
        assertTrue(decode("a\r\nno line ending at the end").usesCrLf)
    }

    @Test
    fun `text pasted into a CRLF file does not get double line endings`() {
        val document = decode("a\r\n")
        assertEquals("a\r\nb\r\nc", String(document.copy(text = "a\nb\r\nc").encode()))
    }

    @Test
    fun `other line endings stay as they are`() {
        for (content in listOf("a\nb\n", "a\rb\r", "a\r\nb\n", "a\nb\r\n", "a\r\r\n", "\r\n\r", "\n\r", "no lines")) {
            assertEquals(TextDocument(content), decode(content))
            assertEquals(content, String(decode(content).encode()))
        }
    }

    @Test
    fun `other encodings are not editable`() {
        assertNull("Latin-1", TextDocument.decodeOrNull("café".toByteArray(Charsets.ISO_8859_1)))
        assertNull("Latin-1 u umlaut", TextDocument.decodeOrNull(bytes(0xFC)))
        assertNull("UTF-16", TextDocument.decodeOrNull("hello".toByteArray(Charsets.UTF_16)))
        assertNull("UTF-16 without mark", TextDocument.decodeOrNull("hello".toByteArray(Charsets.UTF_16LE)))
    }

    @Test
    fun `invalid UTF-8 is not editable`() {
        assertNull("NUL", TextDocument.decodeOrNull(bytes(0x61, 0x00, 0x62)))
        assertNull("lone continuation", TextDocument.decodeOrNull(bytes(0x80)))
        assertNull("cut off", TextDocument.decodeOrNull(bytes(0x61, 0xE2, 0x82)))
        assertNull("overlong slash", TextDocument.decodeOrNull(bytes(0xC0, 0xAF)))
        assertNull("overlong NUL", TextDocument.decodeOrNull(bytes(0xC0, 0x80)))
        assertNull("surrogate", TextDocument.decodeOrNull(bytes(0xED, 0xA0, 0x80)))
        assertNull("above U+10FFFF", TextDocument.decodeOrNull(bytes(0xF4, 0x90, 0x80, 0x80)))
        assertNull("invalid after mark", TextDocument.decodeOrNull(mark + bytes(0xFF)))
        assertNotNull("U+10FFFF", TextDocument.decodeOrNull(bytes(0xF4, 0x8F, 0xBF, 0xBF)))
        assertNotNull("U+FFFD itself", TextDocument.decodeOrNull(bytes(0xEF, 0xBF, 0xBD)))
    }
}
