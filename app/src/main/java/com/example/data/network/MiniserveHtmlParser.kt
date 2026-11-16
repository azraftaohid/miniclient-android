package com.example.data.network

import com.example.data.model.BreadcrumbItem
import com.example.data.model.DirectoryListing
import com.example.data.model.MiniserveCapabilities
import com.example.data.model.MiniserveEntry
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLDecoder

object MiniserveHtmlParser {

    private val apiRouteRegex = Regex("""const\s+API_ROUTE\s*=\s*['"]([^'"]+)['"]""")

    fun isMiniserveDirectoryHtml(html: String): Boolean {
        val doc = Jsoup.parse(html)
        return isMiniserveDirectoryDocument(doc)
    }

    fun isMiniserveDirectoryDocument(doc: Document): Boolean {
        return doc.selectFirst("table thead th.name") != null ||
            (doc.selectFirst("div.title-search-box") != null &&
                doc.selectFirst("div.code-viewer, div.markdown-viewer") == null)
    }

    fun isMiniserveViewerHtml(html: String): Boolean {
        val doc = Jsoup.parse(html)
        return doc.selectFirst("div.code-viewer, div.markdown-viewer, textarea#raw-file-content") != null
    }

    fun parseDirectoryListing(
        html: String,
        currentUrl: String,
        baseUrl: String
    ): DirectoryListing {
        val doc = Jsoup.parse(html, currentUrl)
        return parseDirectoryDocument(doc, currentUrl, baseUrl)
    }

    fun parseDirectoryDocument(
        doc: Document,
        currentUrl: String,
        baseUrl: String
    ): DirectoryListing {
        val currentHttpUrl = currentUrl.toHttpUrlOrNull()
        val baseHttpUrl = baseUrl.toHttpUrlOrNull()

        val pageTitle = doc.title().ifBlank {
            currentHttpUrl?.host ?: "miniserve"
        }

        val breadcrumbs = parseBreadcrumbs(doc, currentUrl, baseUrl)
        val capabilities = parseCapabilities(doc, currentUrl)

        val entries = mutableListOf<MiniserveEntry>()
        val rows = doc.select("table tbody tr")
        var hasParentLink = false

        for (row in rows) {
            val parentAnchor = row.selectFirst("a.root")
            if (parentAnchor != null) {
                hasParentLink = true
                continue
            }

            val isDir = row.hasClass("entry-type-directory")
            val isFile = row.hasClass("entry-type-file")
            if (!isDir && !isFile) continue

            val firstCell = row.selectFirst("td") ?: continue
            val symlinkAnchor = firstCell.selectFirst("a.symlink")
            val primaryAnchor = symlinkAnchor
                ?: firstCell.selectFirst(if (isDir) "a.directory" else "a.file")
                ?: firstCell.selectFirst("a")
                ?: continue

            val rawHref = primaryAnchor.attr("href").ifBlank { continue }
            val resolvedHref = resolveUrl(currentUrl, rawHref)

            val isSymlink = symlinkAnchor != null
            val rawName = if (isSymlink) {
                val own = symlinkAnchor!!.ownText().trim()
                if (own.isNotEmpty()) own else symlinkAnchor.text().trim()
            } else {
                primaryAnchor.text().trim()
            }
            val symlinkTarget = if (isSymlink) {
                firstCell.selectFirst("a.directory, a.file")?.text()?.trim()
                    ?: symlinkAnchor?.selectFirst("a.directory, a.file")?.text()?.trim()
            } else {
                null
            }

            val sizeText = row.selectFirst("td.size-cell")?.let { cell ->
                cell.attr("data-size").ifBlank { cell.text().trim() }
            }?.takeIf { it.isNotEmpty() }

            val dateCell = row.selectFirst("td.date-cell")
            val modifiedDate = dateCell?.selectFirst("span:not(.history)")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            val modifiedRelative = dateCell?.selectFirst("span.history")?.text()?.trim()?.takeIf { it.isNotEmpty() }

            val rmForm = row.selectFirst("td.actions-cell form.rm_form")
            val rmAction = rmForm?.attr("action")?.takeIf { it.isNotBlank() }?.let {
                resolveUrl(currentUrl, it)
            }

            val relPath = extractRelativePath(resolvedHref, baseHttpUrl?.encodedPath ?: "/")

            entries.add(
                MiniserveEntry(
                    name = rawName,
                    isDirectory = isDir,
                    isSymlink = isSymlink,
                    symlinkTarget = symlinkTarget,
                    href = resolvedHref,
                    relativePath = relPath,
                    sizeDisplay = sizeText,
                    modifiedDate = modifiedDate,
                    modifiedRelative = modifiedRelative,
                    canDelete = rmAction != null,
                    rmAction = rmAction
                )
            )
        }

        val readmeBox = doc.selectFirst("div#readme")
        val readmeFilename = readmeBox?.selectFirst("#readme-filename")?.text()?.trim()?.takeIf { it.isNotEmpty() }
        val readmeHtml = readmeBox?.selectFirst("#readme-contents")?.html()?.takeIf { it.isNotBlank() }

        val currentRelPath = extractRelativePath(currentUrl, baseHttpUrl?.encodedPath ?: "/")
        val isRoot = !hasParentLink && breadcrumbs.size <= 1

        return DirectoryListing(
            currentUrl = currentUrl,
            relativePath = currentRelPath,
            pageTitle = pageTitle,
            breadcrumbs = breadcrumbs,
            entries = entries,
            capabilities = capabilities,
            readmeFilename = readmeFilename,
            readmeHtml = readmeHtml,
            isRoot = isRoot
        )
    }

    private fun parseBreadcrumbs(
        doc: Document,
        currentUrl: String,
        baseUrl: String
    ): List<BreadcrumbItem> {
        val titleEl = doc.selectFirst("h1.title") ?: return listOf(
            BreadcrumbItem(name = "Root", href = null, relativePath = "/")
        )
        val basePath = baseUrl.toHttpUrlOrNull()?.encodedPath ?: "/"
        val items = mutableListOf<BreadcrumbItem>()

        for (child in titleEl.children()) {
            when (child.tagName()) {
                "a" -> {
                    val label = child.text().trim().ifBlank { "Root" }
                    val rawHref = child.attr("href")
                    val resolved = resolveUrl(currentUrl, rawHref)
                    items.add(
                        BreadcrumbItem(
                            name = label,
                            href = resolved,
                            relativePath = extractRelativePath(resolved, basePath)
                        )
                    )
                }
                "span" -> {
                    val label = child.text().trim().ifBlank { "Current" }
                    items.add(
                        BreadcrumbItem(
                            name = label,
                            href = null,
                            relativePath = extractRelativePath(currentUrl, basePath)
                        )
                    )
                }
            }
        }
        return items.ifEmpty {
            listOf(BreadcrumbItem(name = "Root", href = null, relativePath = "/"))
        }
    }

    private fun parseCapabilities(doc: Document, currentUrl: String): MiniserveCapabilities {
        val uploadForm = doc.selectFirst("form#file_submit")
        val uploadAction = uploadForm?.attr("action")?.takeIf { it.isNotBlank() }?.let {
            resolveUrl(currentUrl, it)
        }
        val acceptAttr = doc.selectFirst("input#file-input")?.attr("accept")?.takeIf { it.isNotBlank() }

        val mkdirForm = doc.selectFirst("form#mkdir")
        val mkdirAction = mkdirForm?.attr("action")?.takeIf { it.isNotBlank() }?.let {
            resolveUrl(currentUrl, it)
        }

        val pastebinForm = doc.selectFirst("form#pastebin")
        val rmEnabled = doc.selectFirst("table thead th.actions") != null ||
            doc.selectFirst("form.rm_form") != null

        val downloadLinks = doc.select("div.tool[data-tool=download] a").map { it.attr("href") }
        val tarEnabled = downloadLinks.any { it.contains("download=tar") && !it.contains("download=tar_gz") }
        val tarGzEnabled = downloadLinks.any { it.contains("download=tar_gz") }
        val zipEnabled = downloadLinks.any { it.contains("download=zip") }

        var apiRoute: String? = null
        for (script in doc.select("script")) {
            val match = apiRouteRegex.find(script.data())
            if (match != null) {
                apiRoute = resolveUrl(currentUrl, match.groupValues[1])
                break
            }
        }

        return MiniserveCapabilities(
            uploadEnabled = uploadForm != null,
            mkdirEnabled = mkdirForm != null,
            pastebinEnabled = pastebinForm != null,
            rmEnabled = rmEnabled,
            tarEnabled = tarEnabled,
            tarGzEnabled = tarGzEnabled,
            zipEnabled = zipEnabled,
            dirSizeApiRoute = apiRoute,
            uploadAction = uploadAction,
            mkdirAction = mkdirAction,
            uploadAcceptMime = acceptAttr
        )
    }

    fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
        val base = baseUrl.toHttpUrlOrNull() ?: return relativeOrAbsolute
        return base.resolve(relativeOrAbsolute)?.toString() ?: relativeOrAbsolute
    }

    fun extractRelativePath(fullUrl: String, basePrefixPath: String): String {
        val url = fullUrl.toHttpUrlOrNull() ?: return "/"
        val path = url.encodedPath
        val cleanPrefix = basePrefixPath.trimEnd('/')
        val rel = if (cleanPrefix.isNotEmpty() && path.startsWith(cleanPrefix)) {
            path.removePrefix(cleanPrefix)
        } else {
            path
        }
        // Preserve '+' characters per RFC 3986 path semantics before percent-decoding
        val decoded = runCatching {
            URLDecoder.decode(rel.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(rel)
        return if (decoded.startsWith("/")) decoded else "/$decoded"
    }
}
