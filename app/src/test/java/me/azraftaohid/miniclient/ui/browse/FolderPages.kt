package me.azraftaohid.miniclient.ui.browse

import me.azraftaohid.miniclient.protocol.file
import me.azraftaohid.miniclient.protocol.redirect
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

internal val fileAnswer = file("x")

/**
 * The page of a folder.
 *
 * @param names a slash at the end marks a folder
 * @param root the link to the server's root, or null if this folder is the root (`B-4`)
 * @param sizeApi where to ask for folder sizes (`B-15`)
 */
internal fun page(vararg names: String, root: String? = null, sizeApi: String? = null): MockResponse {
    val rows = names.joinToString("") { name ->
        val kind = if (name.endsWith("/")) "directory" else "file"
        """<tr class="entry-type-$kind"><td><a class="$kind" href="$name">$name</a></td></tr>"""
    }
    return pageWithRows(rows, root, sizeApi)
}

internal fun pageWithRows(rows: String, root: String? = null, sizeApi: String? = null): MockResponse {
    val crumbs = root?.let { """<a href="$it"><bdi>nas</bdi></a>/<span>here</span>""" } ?: "<bdi>nas</bdi>"
    val script = sizeApi?.let { "<script>const API_ROUTE = '$it';</script>" }.orEmpty()
    return MockResponse.Builder().setHeader("Content-Type", "text/html; charset=utf-8")
        .body("""$script<h1 class="title">$crumbs</h1><table><tr><th class="name">Name</th></tr>$rows</table>""")
        .build()
}

/** What miniserve answers after a change (`B-2`). */
internal fun receiptFor(request: RecordedRequest): MockResponse =
    redirect(requireNotNull(request.headers["Referer"]), code = 303)
