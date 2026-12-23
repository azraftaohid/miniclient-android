package me.azraftaohid.miniclient.core

import org.junit.Assert.assertEquals
import org.junit.Test

class FileTypesTest {

    @Test
    fun `the name decides the viewer`() {
        val expected = mapOf(
            "README.md" to ViewerKind.MARKDOWN,
            "main.rs" to ViewerKind.TEXT,
            "Dockerfile" to ViewerKind.TEXT,
            "Makefile" to ViewerKind.TEXT,
            ".gitignore" to ViewerKind.TEXT,
            ".env.local" to ViewerKind.TEXT,
            "logo.svg" to ViewerKind.TEXT,
            "banner.WEBP" to ViewerKind.IMAGE,
            "manual.pdf" to ViewerKind.PDF,
            "track.mp3" to ViewerKind.MEDIA,
            "archive.bin" to ViewerKind.OTHER,
            "no extension" to ViewerKind.OTHER,
        )
        assertEquals(expected, expected.keys.associateWith { FileTypes.viewerKind(it) })
    }

    @Test
    fun `a recognized name wins over the content type`() {
        assertEquals(ViewerKind.PDF, FileTypes.viewerKind("a.pdf", "text/plain"))
        assertEquals(ViewerKind.TEXT, FileTypes.viewerKind("a.ts", "video/mp2t"))
        assertEquals("rust", FileTypes.language("a.rs", "application/json"))
        assertEquals("application/pdf", FileTypes.mimeType("a.pdf", "text/plain"))
    }

    @Test
    fun `the content type decides if the name says nothing`() {
        val expected = mapOf(
            "application/pdf" to ViewerKind.PDF,
            "Text/Markdown; charset=utf-8" to ViewerKind.MARKDOWN,
            "text/plain; charset=utf-8" to ViewerKind.TEXT,
            "application/json" to ViewerKind.TEXT,
            "application/ld+json" to ViewerKind.TEXT,
            "image/png" to ViewerKind.IMAGE,
            "image/svg+xml" to ViewerKind.TEXT,
            "audio/ogg" to ViewerKind.MEDIA,
            "video/mp4" to ViewerKind.MEDIA,
            "application/octet-stream" to ViewerKind.OTHER,
            // Contains "xml", but is a Word document.
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to ViewerKind.OTHER,
            "" to ViewerKind.OTHER,
        )
        for (name in listOf("192.168.1.10", "report", "v1.unknown")) {
            assertEquals(expected, expected.keys.associateWith { FileTypes.viewerKind(name, it) })
        }
    }

    @Test
    fun `languages are found by name, then by content type`() {
        assertEquals("rust", FileTypes.language("main.rs"))
        assertEquals("dockerfile", FileTypes.language("Dockerfile"))
        assertEquals("cmake", FileTypes.language("CMakeLists.txt"))
        assertEquals("ini", FileTypes.language(".env.local"))
        assertEquals("markdown", FileTypes.language("a.MD"))
        assertEquals("json", FileTypes.language("data", "application/json; charset=utf-8"))
        assertEquals("xml", FileTypes.language("feed", "application/rss+xml"))
        assertEquals("txt", FileTypes.language("data", "application/octet-stream"))
        assertEquals("txt", FileTypes.language("data"))
    }

    @Test
    fun `MIME types come from the name, then from the content type`() {
        assertEquals("text/markdown", FileTypes.mimeType("a.md"))
        assertEquals("image/jpeg", FileTypes.mimeType("a.b.JPG"))
        assertEquals("text/plain", FileTypes.mimeType("main.go"))
        assertEquals("text/plain", FileTypes.mimeType("Makefile"))
        assertEquals("image/png", FileTypes.mimeType("picture", "image/png; q=1"))
        assertEquals("application/octet-stream", FileTypes.mimeType("picture"))
        assertEquals("application/octet-stream", FileTypes.mimeType("picture", " "))
    }

    @Test
    fun `sizes are rounded`() {
        val mib = 1024L * 1024
        assertEquals("--", FileTypes.formatBytes(-1))
        assertEquals("0 B", FileTypes.formatBytes(0))
        assertEquals("1023 B", FileTypes.formatBytes(1023))
        assertEquals("1.0 KiB", FileTypes.formatBytes(1024))
        assertEquals("1.5 KiB", FileTypes.formatBytes(1536))
        assertEquals("100 KiB", FileTypes.formatBytes(100 * 1024))
        assertEquals("1.0 MiB", FileTypes.formatBytes(mib - 1))
        assertEquals("4.0 MiB", FileTypes.formatBytes(4 * mib))
        assertEquals("2048 TiB", FileTypes.formatBytes(2048 * mib * mib))
    }

    @Test
    fun `speeds are shown only while bytes are moving`() {
        assertEquals("1.0 KiB/s", FileTypes.formatRate(1024))
        assertEquals("", FileTypes.formatRate(0))
    }
}
