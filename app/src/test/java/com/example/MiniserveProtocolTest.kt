package com.example

import com.example.data.model.ViewerKind
import com.example.data.network.MiniserveClient
import com.example.data.network.MiniserveHtmlParser
import com.example.ui.components.MarkdownBlock
import com.example.ui.components.parseMarkdownBlocks
import com.example.util.FileTypeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniserveProtocolTest {

    @Test
    fun `parses miniserve directory html with capabilities symlinks and readme`() {
        val sampleHtml = """
            <!DOCTYPE html>
            <html>
            <head><title>127.0.0.1:8080/docs</title></head>
            <body>
              <h1 class="title">
                <a href="/">Root</a>
                <span>docs</span>
              </h1>
              <div class="toolbar">
                <div class="tool" data-tool="download">
                  <a href="?download=tar_gz">tar.gz</a>
                  <a href="?download=zip">zip</a>
                </div>
                <form id="file_submit" action="/upload?path=%2Fdocs" method="post" enctype="multipart/form-data">
                  <input id="file-input" type="file" name="file_to_upload" accept="text/*,.md" />
                </form>
                <form id="mkdir" action="/upload?path=%2Fdocs" method="post">
                  <input type="text" name="mkdir" />
                </form>
              </div>
              <table>
                <thead>
                  <tr>
                    <th class="name">Name</th>
                    <th class="size">Size</th>
                    <th class="date">Date</th>
                    <th class="actions">Actions</th>
                  </tr>
                </thead>
                <tbody>
                  <tr><td colspan="4"><a class="root" href="../">..</a></td></tr>
                  <tr class="entry-type-directory">
                    <td><a class="directory" href="/docs/notes/">notes/</a></td>
                    <td class="size-cell"></td>
                    <td class="date-cell"><span>2026-01-10 12:00</span><span class="history">2 days ago</span></td>
                    <td class="actions-cell"><form class="rm_form" action="/rm?path=%2Fdocs%2Fnotes" method="post"></form></td>
                  </tr>
                  <tr class="entry-type-file">
                    <td>
                      <a class="symlink" href="/docs/latest.md">latest.md<span class="symlink-symbol"></span></a>
                      <a class="file" href="/docs/v2.md">v2.md</a>
                    </td>
                    <td class="size-cell" data-size="4.2 KiB">4.2 KiB</td>
                    <td class="date-cell"><span>2026-01-11 09:30</span><span class="history">1 day ago</span></td>
                    <td class="actions-cell"><form class="rm_form" action="/rm?path=%2Fdocs%2Flatest.md" method="post"></form></td>
                  </tr>
                </tbody>
              </table>
              <div id="readme">
                <div id="readme-filename">README.md</div>
                <div id="readme-contents"><h2>Docs Folder</h2><p>Hello world</p></div>
              </div>
              <script>
                const API_ROUTE = '/__miniserve_internal/api';
              </script>
            </body>
            </html>
        """.trimIndent()

        assertTrue(MiniserveHtmlParser.isMiniserveDirectoryHtml(sampleHtml))

        val listing = MiniserveHtmlParser.parseDirectoryListing(
            html = sampleHtml,
            currentUrl = "http://127.0.0.1:8080/docs",
            baseUrl = "http://127.0.0.1:8080"
        )

        assertFalse(listing.isRoot)
        assertEquals(2, listing.breadcrumbs.size)
        assertEquals("Root", listing.breadcrumbs[0].name)
        assertEquals("http://127.0.0.1:8080/", listing.breadcrumbs[0].href)
        assertEquals("docs", listing.breadcrumbs[1].name)

        assertTrue(listing.capabilities.uploadEnabled)
        assertTrue(listing.capabilities.mkdirEnabled)
        assertTrue(listing.capabilities.rmEnabled)
        assertTrue(listing.capabilities.zipEnabled)
        assertTrue(listing.capabilities.tarGzEnabled)
        assertFalse(listing.capabilities.tarEnabled)
        assertEquals("text/*,.md", listing.capabilities.uploadAcceptMime)
        assertEquals("http://127.0.0.1:8080/upload?path=%2Fdocs", listing.capabilities.uploadAction)
        assertEquals("http://127.0.0.1:8080/__miniserve_internal/api", listing.capabilities.dirSizeApiRoute)

        assertEquals(2, listing.entries.size)
        val dirEntry = listing.entries[0]
        assertTrue(dirEntry.isDirectory)
        assertEquals("notes", dirEntry.displayName)
        assertTrue(dirEntry.canDelete)

        val symlinkEntry = listing.entries[1]
        assertFalse(symlinkEntry.isDirectory)
        assertTrue(symlinkEntry.isSymlink)
        assertEquals("latest.md", symlinkEntry.displayName)
        assertEquals("v2.md", symlinkEntry.symlinkTarget)
        assertEquals("4.2 KiB", symlinkEntry.sizeDisplay)

        assertEquals("README.md", listing.readmeFilename)
        assertNotNull(listing.readmeHtml)
        assertTrue(listing.readmeHtml!!.contains("Docs Folder"))
    }

    @Test
    fun `file type classification and endpoint normalization`() {
        assertEquals("http://192.168.1.20:8080", MiniserveClient.normalizeEndpointUrl("192.168.1.20:8080"))
        assertEquals("http://192.168.1.20:8080", MiniserveClient.normalizeEndpointUrl("http://192.168.1.20:8080/"))
        assertEquals("https://files.local", MiniserveClient.normalizeEndpointUrl("https://files.local"))

        assertEquals(ViewerKind.MARKDOWN, FileTypeUtils.classifyFile("README.md"))
        assertEquals(ViewerKind.CODE, FileTypeUtils.classifyFile("main.rs"))
        assertEquals(ViewerKind.CODE, FileTypeUtils.classifyFile("Dockerfile"))
        assertEquals(ViewerKind.IMAGE, FileTypeUtils.classifyFile("banner.webp"))
        assertEquals(ViewerKind.PDF, FileTypeUtils.classifyFile("manual.pdf"))
        assertEquals(ViewerKind.MEDIA, FileTypeUtils.classifyFile("track.mp3"))
        assertEquals(ViewerKind.BINARY, FileTypeUtils.classifyFile("archive.bin"))

        assertEquals("rust", FileTypeUtils.detectLanguage("src/main.rs"))
        assertEquals("dockerfile", FileTypeUtils.detectLanguage("Dockerfile"))
        assertTrue(FileTypeUtils.isEditableText("Cargo.toml"))
        assertFalse(FileTypeUtils.isEditableText("photo.png"))
        assertEquals("1.0 KiB", FileTypeUtils.formatBytes(1024))
        assertEquals("1.0 KiB/s", FileTypeUtils.formatSpeed(1024))
    }

    @Test
    fun `preserves literal plus signs in relative paths and computes sha256 with size`() {
        val sampleHtml = """
            <!DOCTYPE html>
            <html>
            <body>
              <table>
                <tbody>
                  <tr class="entry-type-file">
                    <td><a class="file" href="/src/c++_utils%20v1.cpp">c++_utils v1.cpp</a></td>
                    <td class="size-cell">1.0 KiB</td>
                    <td class="date-cell"><span>2026-01-11 09:30</span></td>
                    <td class="actions-cell"></td>
                  </tr>
                </tbody>
              </table>
            </body>
            </html>
        """.trimIndent()

        val listing = MiniserveHtmlParser.parseDirectoryListing(
            html = sampleHtml,
            currentUrl = "http://127.0.0.1:8080/src",
            baseUrl = "http://127.0.0.1:8080"
        )
        assertEquals(1, listing.entries.size)
        assertEquals("/src/c++_utils v1.cpp", listing.entries[0].relativePath)

        val payload = "hello miniserve".toByteArray()
        val (sha, size) = MiniserveClient.sha256AndSize(payload.inputStream())
        assertEquals(payload.size.toLong(), size)
        assertEquals(64, sha.length)
    }

    @Test
    fun `markdown parser handles headings code math tasks and tables`() {
        val md = """
            # Title
            
            - [x] Done task
            - [ ] Open task
            
            ```kotlin
            val x = 42
            ```
            
            ${"$$"}
            E = mc^2
            ${"$$"}
            
            | ColA | ColB |
            | --- | --- |
            | 1 | 2 |
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertTrue(blocks[0] is MarkdownBlock.Heading)
        assertTrue(blocks[1] is MarkdownBlock.TaskItem && (blocks[1] as MarkdownBlock.TaskItem).checked)
        assertTrue(blocks[2] is MarkdownBlock.TaskItem && !(blocks[2] as MarkdownBlock.TaskItem).checked)
        assertTrue(blocks[3] is MarkdownBlock.CodeBlock && (blocks[3] as MarkdownBlock.CodeBlock).language == "kotlin")
        assertTrue(blocks[4] is MarkdownBlock.MathBlock)
        assertTrue(blocks[5] is MarkdownBlock.Table)
    }

    @Test
    fun `user settings defaults to last opened endpoint startup behavior`() {
        val defaults = com.example.data.local.UserSettings()
        assertEquals(com.example.data.local.StartupBehavior.LAST_OPENED, defaults.startupBehavior)
        assertEquals(0L, defaults.startupEndpointId)
    }
}
