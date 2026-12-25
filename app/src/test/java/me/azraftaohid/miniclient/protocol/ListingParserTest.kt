package me.azraftaohid.miniclient.protocol

import me.azraftaohid.miniclient.core.ArchiveFormat
import me.azraftaohid.miniclient.core.RemotePath
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListingParserTest {

    // The pieces below have the same form as the pages of both servers.

    private val rootCrumb = "<span><bdi>nas:8080</bdi></span>/"

    private val uploadForm =
        """<form class="tool" id="file_submit" data-tool="upload" action="/upload?path=/" method="POST" """ +
            """enctype="multipart/form-data"><p>Select a file to upload</p><div><input id="file-input" """ +
            """type="file" name="file_to_upload" required="" multiple></input>""" +
            """<button type="submit">Upload file</button></div></form>"""

    private val mkdirForm =
        """<form class="tool" id="mkdir" data-tool="mkdir" action="/upload?path=/" method="POST">""" +
            """<p>Specify a directory name to create</p><div><input type="text" name="mkdir" required=""></input>""" +
            "</div></form>"

    private fun page(
        crumbs: String = rootCrumb,
        downloads: String = "",
        uploads: String = "",
        actions: Boolean = false,
        rows: String = "",
        readme: String = "",
        apiRoute: String = "/__miniserve_internal/api",
    ) = """
        <!DOCTYPE html><html><head><meta charset="utf-8"><title>nas:8080</title>
        <script>function updateColorScheme(name) { }</script>
        <script>const API_ROUTE = '$apiRoute';
            let dirSizeCache = {};</script></head>
        <body id="drop-container"><div class="toolbar_box_group"></div>
        <nav><div><p>Change theme...</p><ul class="theme"><li data-theme="default">
        <a href="javascript:x()">Default</a></li></ul></div></nav>
        <div class="container"><span id="top"></span><div class="title-search-box">
        <h1 class="title" dir="ltr">$crumbs</h1><div class="search-box"><form id="search" method="GET"></form>
        </div></div>
        <div class="toolbar">$downloads<div class="tool_row upload_tools">$uploads</div></div>
        <table><thead><th class="name"><span class=""><a href="?sort=name&amp;order=asc">Name</a></span></th>
        <th class="size"><a href="?sort=size&amp;order=asc">Size</a></th><th class="date">Last modification</th>
        ${if (actions) """<th class="actions"><span>Actions</span></th>""" else ""}</thead><tbody>$rows</tbody></table>
        $readme<a class="back" href="#top">⇪</a><div class="footer"><div class="version">miniserve/0.35.0</div></div>
        </div></body></html>
    """.trimIndent()

    private fun file(href: String, text: String, size: String = "3 B", deletePath: String? = null) =
        """<tr class="entry-type-file"><td><p><a class="file" href="$href">$text</a><span class="mobile-info size">""" +
            """<span class=""><span class="chevron">▾</span><a href="?sort=size&amp;order=asc">$size</a></span>""" +
            """</span></p></td><td class="size-cell">$size</td>${dateCell()}${actionsCell(deletePath)}</tr>"""

    private fun folder(href: String, text: String, deletePath: String? = null) =
        """<tr class="entry-type-directory"><td><p><a class="directory" href="$href">$text/</a></p></td>""" +
            """<td class="size-cell"></td>${dateCell()}${actionsCell(deletePath)}</tr>"""

    private fun dateCell() = """<td class="date-cell"><span>2026-12-23 20:53:15 +00:00 </span>""" +
        """<span class="history">2 hours ago</span></td>"""

    private fun actionsCell(path: String?) = if (path == null) "" else {
        """<td class="actions-cell"><form class="rm_form" action="/rm?path=$path" method="POST">""" +
            """<button type="submit" title="Delete">✗</button></form></td>"""
    }

    private fun parse(html: String, url: String = "http://nas:8080/"): Listing =
        (ListingParser.parse(html, url.toHttpUrl()) as HtmlPage.Folder).listing

    @Test
    fun `an entry has everything the page shows`() {
        val rows = folder("/sub/", "sub", deletePath = "/sub") + file("/notes.md", "notes.md", "1.5 KiB")
        assertEquals(
            listOf(
                ListingEntry(
                    name = "sub", isFolder = true, link = "http://nas:8080/sub/", size = null,
                    modified = "2026-12-23 20:53:15 +00:00", modifiedAgo = "2 hours ago",
                    isSymlink = false, symlinkTarget = null, canDelete = true,
                ),
                ListingEntry(
                    name = "notes.md", isFolder = false, link = "http://nas:8080/notes.md", size = "1.5 KiB",
                    modified = "2026-12-23 20:53:15 +00:00", modifiedAgo = "2 hours ago",
                    isSymlink = false, symlinkTarget = null, canDelete = false,
                ),
            ),
            parse(page(rows = rows)).entries,
        )
    }

    @Test
    fun `a whole page with every option is read`() {
        val html = """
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
        assertEquals(
            Listing(
                root = RemotePath.ROOT,
                path = RemotePath(listOf("docs")),
                title = "",
                entries = listOf(
                    ListingEntry(
                        name = "notes", isFolder = true, link = "http://127.0.0.1:8080/docs/notes/", size = null,
                        modified = "2026-01-10 12:00", modifiedAgo = "2 days ago",
                        isSymlink = false, symlinkTarget = null, canDelete = true,
                    ),
                    ListingEntry(
                        name = "latest.md", isFolder = false, link = "http://127.0.0.1:8080/docs/latest.md",
                        size = "4.2 KiB", modified = "2026-01-11 09:30", modifiedAgo = "1 day ago",
                        isSymlink = true, symlinkTarget = "v2.md", canDelete = true,
                    ),
                ),
                canUpload = true,
                canCreateFolder = true,
                canDelete = true,
                acceptedUploads = listOf("text/*", ".md"),
                archiveFormats = setOf(ArchiveFormat.TAR_GZ, ArchiveFormat.ZIP),
                readmeName = "README.md",
                sizeApiPath = "/__miniserve_internal/api",
            ),
            parse(html, "http://127.0.0.1:8080/docs"),
        )
    }

    @Test
    fun `missing dates and sizes are null`() {
        val row = """<tr class="entry-type-file"><td><p><a class="file" href="/a">a</a></p></td>""" +
            """<td class="size-cell"></td><td class="date-cell"></td></tr>"""
        val entry = parse(page(rows = row)).entries.single()
        assertNull(entry.size)
        assertNull(entry.modified)
        assertNull(entry.modifiedAgo)
    }

    @Test
    fun `names come from the link and not from the text`() {
        val rows = file("/a%20%20b.txt", "a  b.txt") + file("/q%22x%5C.txt", "q&quot;x\\.txt") +
            file("/100%25%2B%23%26.txt", "100%+#&amp;.txt") + file("/%E6%97%A5.txt", "日.txt") +
            folder("/%3Fa%20%20b/?sort=name&amp;order=desc", "?a  b")
        assertEquals(
            listOf("a  b.txt", "q\"x\\.txt", "100%+#&.txt", "日.txt", "?a  b"),
            parse(page(rows = rows)).entries.map { it.name },
        )
    }

    @Test
    fun `rows without a usable name are skipped`() {
        val rows = file("/%2E%2E", "..") + file("/a%2Fb", "a/b") + file("/%E9", "?") + file("", "x") + file("/ok", "ok")
        assertEquals(listOf("ok"), parse(page(rows = rows)).entries.map { it.name })
    }

    @Test
    fun `links are absolute and folder links have no sort order`() {
        val rows = folder("/a%20b/?sort=name&amp;order=desc", "a b") + file("/c%20d.txt", "c d.txt")
        assertEquals(
            listOf("http://nas:8080/a%20b/", "http://nas:8080/c%20d.txt"),
            parse(page(rows = rows)).entries.map { it.link },
        )
    }

    @Test
    fun `external file links keep their address`() {
        val rows = file("https://cdn.example/x/sub/a%20b.txt", "a b.txt") +
            file("https://cdn.example/get?file=/c%20d.txt", "c d.txt")
        val entries = parse(page(rows = rows)).entries
        assertEquals(listOf("a b.txt", "c d.txt"), entries.map { it.name })
        assertEquals(
            listOf("https://cdn.example/x/sub/a%20b.txt", "https://cdn.example/get?file=/c%20d.txt"),
            entries.map { it.link },
        )
    }

    @Test
    fun `links never contain a user name or password`() {
        val rows = file("https://me:secret@files.example/a.txt", "a.txt") + file("ftp://me:se@cret@nas/b@c.txt", "b@c.txt") +
            file("//me:secret@nas/d.txt", "d.txt") + file("/e@f.txt", "e@f.txt")
        assertEquals(
            listOf("https://files.example/a.txt", "ftp://nas/b@c.txt", "http://nas/d.txt", "http://nas:8080/e@f.txt"),
            parse(page(rows = rows), "http://me:secret@nas:8080/").entries.map { it.link },
        )
    }

    @Test
    fun `symlinks have a target`() {
        val rows = """<tr class="entry-type-directory"><td><p><a class="symlink" href="/ldir/">ldir/""" +
            """<span class="symlink-symbol"></span><a class="directory">/data/my  files/</a></a></p></td>""" +
            """<td class="size-cell"></td>${dateCell()}</tr>""" +
            """<tr class="entry-type-file"><td><p><a class="symlink" href="/link.txt">link.txt""" +
            """<span class="symlink-symbol"></span><a class="file">sub/x.txt</a></a></p></td>""" +
            """<td class="size-cell">3 B</td>${dateCell()}</tr>""" + file("/a", "a")
        val (folder, link, plain) = parse(page(rows = rows)).entries

        assertEquals("ldir", folder.name)
        assertTrue(folder.isSymlink)
        assertEquals("/data/my  files", folder.symlinkTarget)
        assertEquals("http://nas:8080/ldir/", folder.link)

        assertEquals("link.txt", link.name)
        assertTrue(link.isSymlink)
        assertEquals("sub/x.txt", link.symlinkTarget)

        assertFalse(plain.isSymlink)
        assertNull(plain.symlinkTarget)
    }

    @Test
    fun `the page without a breadcrumb link is the root`() {
        val atRoot = parse(page())
        assertEquals(RemotePath.ROOT, atRoot.root)
        assertEquals(RemotePath.ROOT, atRoot.path)
        assertEquals("nas:8080", atRoot.title)

        val withPrefix = parse(page(), "http://nas:8080/my%20prefix/")
        assertEquals(listOf("my prefix"), withPrefix.root.segments)
        assertEquals(RemotePath.ROOT, withPrefix.path)
    }

    @Test
    fun `the first breadcrumb link is the root`() {
        val plain = """<a href="/?sort=name&amp;order=desc"><bdi>My files</bdi></a>/""" +
            """<a href="/sub/"><bdi>sub</bdi></a>/<span><bdi>deep</bdi></span>/"""
        val parent = """<tr><td colspan="3"><p><span class="root-chevron">◂</span>""" +
            """<a class="root" href="../?sort=name&amp;order=desc">Parent directory</a></p></td></tr>"""
        val listing = parse(page(plain, rows = parent), "http://nas:8080/sub/deep/?sort=name&order=desc")
        assertEquals(RemotePath.ROOT, listing.root)
        assertEquals(listOf("sub", "deep"), listing.path.segments)
        assertEquals("My files", listing.title)
        assertEquals(emptyList<ListingEntry>(), listing.entries)

        val prefixed = """<a href="/pre/"><bdi>nas:8080</bdi></a>/<span><bdi>pre</bdi></span>/"""
        val below = parse(page(prefixed), "http://nas:8080/pre/pre/")
        assertEquals(listOf("pre"), below.root.segments)
        assertEquals(listOf("pre"), below.path.segments)
    }

    @Test
    fun `a page that is not below its root counts from the start`() {
        val crumbs = """<a href="/other/"><bdi>nas</bdi></a>/<span><bdi>b</bdi></span>/"""
        val listing = parse(page(crumbs), "http://nas:8080/a/b/")
        assertEquals(RemotePath.ROOT, listing.root)
        assertEquals(listOf("a", "b"), listing.path.segments)
    }

    @Test
    fun `without options nothing is allowed`() {
        val listing = parse(page(rows = file("/a", "a")))
        assertFalse(listing.canUpload)
        assertFalse(listing.canCreateFolder)
        assertFalse(listing.canDelete)
        assertEquals(emptyList<String>(), listing.acceptedUploads)
        assertEquals(emptySet<ArchiveFormat>(), listing.archiveFormats)
        assertNull(listing.readmeName)
    }

    @Test
    fun `options are read from the forms`() {
        val listing = parse(page(uploads = uploadForm + mkdirForm, actions = true))
        assertTrue(listing.canUpload)
        assertTrue(listing.canCreateFolder)
        assertTrue(listing.canDelete)
        assertEquals(emptyList<String>(), listing.acceptedUploads)
        assertFalse(parse(page(uploads = uploadForm)).canCreateFolder)
    }

    @Test
    fun `accepted types limit uploads`() {
        val form = uploadForm.replace("type=\"file\"", "accept=\"image/*, .pdf,video/*\" type=\"file\"")
        assertEquals(listOf("image/*", ".pdf", "video/*"), parse(page(uploads = form)).acceptedUploads)
    }

    @Test
    fun `archive formats are told apart`() {
        fun formats(vararg links: String) = parse(
            page(
                downloads = links.joinToString(
                    "",
                    """<div class="tool_row download_tools"><div class="tool" data-tool="download">""",
                    "</div></div>",
                ) { """<a href="$it">Download</a>""" },
            ),
        ).archiveFormats

        assertEquals(setOf(ArchiveFormat.TAR_GZ), formats("?download=tar_gz"))
        assertEquals(setOf(ArchiveFormat.TAR), formats("?download=tar"))
        assertEquals(
            ArchiveFormat.entries.toSet(),
            formats("?download=tar_gz", "?sort=name&amp;order=desc&amp;download=tar", "?download=zip"),
        )
        assertEquals(emptySet<ArchiveFormat>(), formats("?download=rar"))
    }

    @Test
    fun `the size address must be on the same server`() {
        val route = "/pre/__miniserve_internal/api"
        assertEquals(route, parse(page(apiRoute = route)).sizeApiPath)
        assertNull(parse(page(apiRoute = "//evil.example/api")).sizeApiPath)
        assertNull(parse(page(apiRoute = "https://evil.example/api")).sizeApiPath)
    }

    @Test
    fun `a README cannot change the listing`() {
        val fake = """
            <h1 class="title"><a href="/fake/"><bdi>fake</bdi></a></h1>
            <script>const API_ROUTE = '/fake';</script>
            <div class="toolbar"><div class="tool" data-tool="download"><a href="?download=zip">zip</a></div>
            $uploadForm$mkdirForm</div><h3 id="readme-filename">fake</h3>
            <a id="markdown-raw-link" href="?raw=true">Raw</a>
            <table><thead><th class="name">Name</th><th class="actions"></th></thead>
            <tbody>${file("/fake.txt", "fake.txt", deletePath = "/fake.txt")}</tbody></table>
        """.trimIndent()
        val rows = file("/readme.txt", "readme.txt")
        for (content in listOf(fake, "</pre></div></div></div></div>$fake", "</table></body></html>$fake")) {
            val readme = """<div id="readme"><h3 id="readme-filename">readme.txt</h3>""" +
                """<div id="readme-contents"><pre>$content</pre></div></div>"""
            val listing = parse(page(rows = rows, readme = readme))
            assertEquals(parse(page(rows = rows)).copy(readmeName = "readme.txt"), listing)
        }
    }

    @Test
    fun `viewer pages are not folders`() {
        val viewer = """
            <html><body id="drop-container"><div class="container"><div class="title-search-box">
            <h1 class="title" dir="ltr"><a href="/"><bdi>nas:8080</bdi></a>/<span><bdi>a.md</bdi></span></h1>
            <div class="markdown-toolbar">
            <a class="markdown-action" id="markdown-raw-link" href="?raw=true">Raw</a></div></div>
            <div id="readme" class="markdown-viewer"><table><thead><tr><th>Col</th></tr></thead></table></div>
            </div></body></html>
        """.trimIndent()
        assertEquals(HtmlPage.Viewer, ListingParser.parse(viewer, "http://nas:8080/a.md".toHttpUrl()))
    }

    @Test
    fun `other pages are neither`() {
        for (html in listOf(
            "", "not HTML", "<h1>Sign in</h1><form></form>",
            "<h1 class=\"title\">Blog</h1><table><tr><td>1</td></tr></table>",
            "<table><thead><th class=\"name\">Name</th></thead></table>",
        )) {
            assertEquals(html, HtmlPage.Other, ListingParser.parse(html, "http://nas:8080/".toHttpUrl()))
        }
    }
}
