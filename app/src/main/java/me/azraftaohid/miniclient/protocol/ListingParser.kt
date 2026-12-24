package me.azraftaohid.miniclient.protocol

import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.percentDecodeOrNull
import okhttp3.HttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/**
 * A folder, as its page describes it.
 *
 * @property root the path of the server's root in URLs. It holds the route prefix, or is empty (`B-4`).
 * @property path the folder's location below [root]
 * @property title the server's title, or its host name and port
 * @property acceptedUploads the MIME types or extensions that the server's upload form accepts. Empty means all.
 * @property readmeName the name of the README that the page shows, or null (`B-23`)
 * @property sizeApiPath the path to ask for folder sizes. Every page has it, even if sizes are off (`B-15`).
 */
data class Listing(
    val root: RemotePath,
    val path: RemotePath,
    val title: String,
    val entries: List<ListingEntry>,
    val canUpload: Boolean,
    val canCreateFolder: Boolean,
    val canDelete: Boolean,
    val acceptedUploads: List<String>,
    val archiveFormats: Set<ArchiveFormat>,
    val readmeName: String?,
    val sizeApiPath: String?,
)

/**
 * @property name taken from the link, because the page's text can look the same for different names (`B-21`)
 * @property link the item's URL as the page links to it, for copying and sharing only (`A-17`). It never has
 *   a user name or password (`INV-1`, `N-8`).
 * @property size as the server writes it, or null for folders
 * @property modified the date and time as the server writes it
 * @property modifiedAgo such as `2 hours ago`
 * @property isSymlink false can also mean that the server does not mark links (`B-16`)
 */
data class ListingEntry(
    val name: String,
    val isFolder: Boolean,
    val link: String,
    val size: String?,
    val modified: String?,
    val modifiedAgo: String?,
    val isSymlink: Boolean,
    val symlinkTarget: String?,
    val canDelete: Boolean,
)

enum class ArchiveFormat(val queryValue: String, val extension: String) {
    ZIP("zip", "zip"),
    TAR_GZ("tar_gz", "tar.gz"),
    TAR("tar", "tar"),
}

/** What an HTML page from a server turned out to be (Blueprint section 5.3). */
internal sealed interface HtmlPage {
    data class Folder(val listing: Listing) : HtmlPage

    /** The fork shows a text file as a web page (`B-14`). */
    data object Viewer : HtmlPage

    data object Other : HtmlPage
}

internal object ListingParser {
    private val apiRoute = Regex("""const\s+API_ROUTE\s*=\s*'([^']*)'""")
    // Only for links that OkHttp cannot read, such as ftp://user:password@host/.
    private val userInfo = Regex("""^((?:[A-Za-z][A-Za-z0-9+.-]*:)?//)[^/?#]*@""")
    private val downloadParameter = Regex("""[?&]download=([^&]*)""")

    /**
     * Upstream does not escape plain-text READMEs, so the end of a folder page can hold any markup (`B-23`).
     * Only the first heading, toolbar and table are read, because they come before it.
     */
    fun parse(html: String, pageUrl: HttpUrl): HtmlPage {
        val document = Jsoup.parse(html)
        val heading = document.selectFirst("h1.title")
        val table = document.selectFirst("table")
        if (heading != null && table?.selectFirst("th.name") != null) {
            val listing = parseListing(document, heading, table, pageUrl) ?: return HtmlPage.Other
            return HtmlPage.Folder(listing)
        }
        return if (document.selectFirst("a#markdown-raw-link") != null) HtmlPage.Viewer else HtmlPage.Other
    }

    private fun parseListing(document: Document, heading: Element, table: Element, pageUrl: HttpUrl): Listing? {
        val page = RemotePath.decodeOrNull(pageUrl.encodedPath) ?: return null
        val root = parseRoot(heading, page, pageUrl)
        val toolbar = document.selectFirst("div.toolbar")
        return Listing(
            root = root,
            path = RemotePath(page.segments.drop(root.segments.size)),
            title = heading.selectFirst("bdi")?.text().orEmpty(),
            entries = table.select("tr").mapNotNull { parseEntry(it, pageUrl) },
            canUpload = toolbar?.selectFirst("form#file_submit") != null,
            canCreateFolder = toolbar?.selectFirst("form#mkdir") != null,
            canDelete = table.selectFirst("th.actions") != null,
            acceptedUploads = toolbar?.selectFirst("input#file-input")?.attr("accept").orEmpty()
                .split(',').map(String::trim).filter(String::isNotEmpty),
            archiveFormats = toolbar?.select("[data-tool=download] a").orEmpty().mapNotNull { link ->
                val format = downloadParameter.find(link.attr("href"))?.groupValues?.get(1)
                ArchiveFormat.entries.find { it.queryValue == format }
            }.toSet(),
            readmeName = document.selectFirst("#readme-filename")?.wholeText()?.trim()?.ifEmpty { null },
            sizeApiPath = document.select("script").firstNotNullOfOrNull { apiRoute.find(it.data()) }
                // miniserve escapes the path like HTML, although it is in a script.
                ?.let { Parser.unescapeEntities(it.groupValues[1], true) }
                ?.takeIf { it.startsWith("/") && !it.startsWith("//") },
        )
    }

    /** The first breadcrumb links to the root, except on the root's own page (`B-4`). */
    private fun parseRoot(heading: Element, page: RemotePath, pageUrl: HttpUrl): RemotePath {
        val link = heading.selectFirst("a[href]") ?: return page
        val root = pageUrl.resolve(link.attr("href"))?.let { RemotePath.decodeOrNull(it.encodedPath) }
        val isAbovePage = root != null && page.segments.take(root.segments.size) == root.segments
        return if (isAbovePage) root else RemotePath.ROOT
    }

    /** Returns null for rows that are not items, such as the link to the parent folder. */
    private fun parseEntry(row: Element, pageUrl: HttpUrl): ListingEntry? {
        val isFolder = row.hasClass("entry-type-directory")
        if (!isFolder && !row.hasClass("entry-type-file")) return null
        val cell = row.selectFirst("td") ?: return null

        // The page nests the link's target in the link. HTML does not allow that, so jsoup puts it after the link.
        val symlink = cell.selectFirst("a.symlink")
        val plainLink = cell.selectFirst("a.directory, a.file")
        val href = (symlink ?: plainLink)?.attr("href") ?: return null
        val target = if (symlink != null) plainLink?.wholeText() else null

        return ListingEntry(
            name = nameFromLink(href, isFolder) ?: return null,
            isFolder = isFolder,
            link = shareableLink(href, isFolder, pageUrl),
            size = row.textOf("td.size-cell"),
            modified = row.textOf("td.date-cell span:not(.history)"),
            modifiedAgo = row.textOf("td.date-cell span.history"),
            isSymlink = symlink != null,
            symlinkTarget = if (isFolder) target?.removeSuffix("/") else target,
            canDelete = row.selectFirst("form.rm_form") != null,
        )
    }

    /** Uses the link's own text, because links to external addresses can have any form (`B-21`, `B-24`). */
    private fun nameFromLink(href: String, isFolder: Boolean): String? {
        // miniserve adds a slash and the sort order to folder links. It escapes both characters in names.
        val path = if (isFolder) href.substringBefore('?').removeSuffix("/") else href
        return percentDecodeOrNull(path.substringAfterLast('/'))?.takeIf(RemotePath::isValidName)
    }

    private fun shareableLink(href: String, isFolder: Boolean, pageUrl: HttpUrl): String {
        val url = pageUrl.resolve(href) ?: return userInfo.replace(href, "$1")
        val shareable = url.newBuilder().username("").password("")
        // The sort order in folder links is the one this app asked for.
        if (isFolder) shareable.query(null)
        return shareable.build().toString()
    }

    private fun Element.textOf(selector: String): String? = selectFirst(selector)?.text()?.ifBlank { null }
}
