package me.azraftaohid.miniclient.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePathTest {

    // The names in INV-18, and those in N-6 that the old app changed.
    private val difficultNames = listOf(
        "notes.md", "a b.txt", "a  b.txt", " leading and trailing ", "q\"x.txt", "it's.txt", "back\\slash.txt",
        "100%.txt", "%22.txt", "%2F", "a+b.txt", "#1.txt", "a&b=c.txt", "what?.txt", "semi;colon:at@.txt",
        "[x]{y}|z^`.txt", "日本語.txt", "বাংলা.md", "Ünïcödé.txt", "é.txt", "😀.png", "...", "..a", ".env",
        "tab\tnew\nline",
    )

    @Test
    fun `every name survives a round trip`() {
        for (name in difficultNames) {
            val path = RemotePath(listOf("folder", name))
            assertEquals(path, RemotePath.decodeOrNull(path.encode()))
        }
        val deep = RemotePath(difficultNames)
        assertEquals(deep, RemotePath.decodeOrNull("/${deep.encode()}/"))
        assertEquals(deep, Json.decodeFromString<RemotePath>(Json.encodeToString(deep)))
    }

    @Test
    fun `only unreserved characters are not escaped`() {
        assertEquals("aZ09-._~", RemotePath(listOf("aZ09-._~")).encode())
        assertEquals(
            "a%20%20b/%22%5C%25%2B%23%26%3F/%C3%A9%F0%9F%98%80",
            RemotePath(listOf("a  b", "\"\\%+#&?", "é😀")).encode(),
        )
    }

    @Test
    fun `decoding keeps plus signs and accepts unescaped text`() {
        assertEquals(listOf("a+b", "c d", "é"), RemotePath.decodeOrNull("a+b/c d/é")?.segments)
        assertEquals(listOf("é"), RemotePath.decodeOrNull("%c3%A9")?.segments)
    }

    @Test
    fun `invalid names are rejected`() {
        for (name in listOf("", ".", "..", "/", "a/b", "\u0000", "a\u0000b", "\uD83D")) {
            assertFalse(RemotePath.isValidName(name))
            assertThrows(IllegalArgumentException::class.java) { RemotePath(listOf("a", name)) }
            assertThrows(IllegalArgumentException::class.java) { RemotePath.ROOT.child(name) }
        }
    }

    @Test
    fun `invalid encoded paths are rejected`() {
        for (encoded in listOf(
            "a//b", "//", "a/./b", "../a", "%2e%2E", "a%2Fb", "a%00b", "%", "%4", "%zz", "%+1", "%E9", "%ED%A0%80", "\uD83D",
        )) {
            assertNull(encoded, RemotePath.decodeOrNull(encoded))
        }
    }

    @Test
    fun `reading JSON checks the names too`() {
        val error = assertThrows(Exception::class.java) {
            Json.decodeFromString<RemotePath>("""{"segments":["a",".."]}""")
        }
        assertTrue(error is IllegalArgumentException || error is SerializationException)
    }

    @Test
    fun `the root has no name and no parent`() {
        assertTrue(RemotePath.ROOT.isRoot)
        assertNull(RemotePath.ROOT.name)
        assertNull(RemotePath.ROOT.parent)
        assertEquals("", RemotePath.ROOT.encode())
        assertEquals(RemotePath.ROOT, RemotePath.decodeOrNull(""))
        assertEquals(RemotePath.ROOT, RemotePath.decodeOrNull("/"))
    }

    @Test
    fun `parent and child are opposites`() {
        val folder = RemotePath.ROOT.child("sub")
        val file = folder.child("a.txt")
        assertEquals(listOf("sub", "a.txt"), file.segments)
        assertEquals("a.txt", file.name)
        assertEquals(folder, file.parent)
        assertEquals(RemotePath.ROOT, folder.parent)
        assertFalse(file.isRoot)
    }

    @Test
    fun `the same path on two servers is two items`() {
        val path = RemotePath(listOf("a"))
        assertFalse(RemoteRef("one", path) == RemoteRef("two", path))
        val ref = RemoteRef("one", path)
        assertEquals(ref, Json.decodeFromString<RemoteRef>(Json.encodeToString(ref)))
    }

    @Test
    fun `renamed uploads are numbered like miniserve does`() {
        val expected = mapOf(
            "notes.md" to "notes-1.md",
            "a.tar.gz" to "a.tar-1.gz",
            ".env.local" to ".env-1.local",
            "Makefile" to "Makefile-1",
            ".gitignore" to ".gitignore-1",
            "ends with dot." to "ends with dot-1.",
            "..a" to ".-1.a",
        )
        assertEquals(expected, expected.keys.associateWith { renamedUploadName(it, 1) })
        assertEquals("notes-12.md", renamedUploadName("notes.md", 12))
    }

    @Test
    fun `an extension begins at the last dot, but not at the start of the name`() {
        val expected = mapOf(
            "notes.md" to ".md", "a.tar.gz" to ".gz", ".env.local" to ".local", "ends with dot." to ".",
            "Makefile" to "", ".gitignore" to "",
        )
        assertEquals(expected, expected.keys.associateWith(::extensionOf))
    }

    @Test
    fun `only names that miniserve gives are recognized as renamed uploads`() {
        for (name in difficultNames + listOf("a.tar.gz", ".env.local", "Makefile", ".gitignore", "ends with dot.", "a-1.txt")) {
            for (number in listOf(1, 2, 10, 123)) {
                assertTrue(name, isRenamedUploadName(renamedUploadName(name, number), name))
            }
            assertFalse(name, isRenamedUploadName(name, name))
        }
        val others = listOf(
            "report-final.txt", "report-1-2.txt", "report-1.txt.txt", "report-1.md", "report-1", "report-.txt", "report-0.txt",
            "report-01.txt", "report-+1.txt", "report--1.txt", "report-1 .txt", "report-٣.txt", "report-99999999999.txt",
            "report1.txt", "my report-1.txt", "Report-1.txt", "report-", "-1.txt", "",
        )
        for (other in others) assertFalse(other, isRenamedUploadName(other, "report.txt"))
        assertFalse(isRenamedUploadName("Makefile-1.txt", "Makefile"))
        assertFalse(isRenamedUploadName("-1.gitignore", ".gitignore"))
        assertFalse(isRenamedUploadName("a-1.tar.gz", "a.tar.gz"))
    }
}
