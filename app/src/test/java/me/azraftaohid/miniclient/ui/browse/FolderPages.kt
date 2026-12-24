package me.azraftaohid.miniclient.ui.browse

import me.azraftaohid.miniclient.protocol.file
import mockwebserver3.MockResponse

internal val fileAnswer = file("x")

/**
 * The page of a folder.
 *
 * @param names a slash at the end marks a folder
 * @param root the link to the server's root, or null if this folder is the root (`B-4`)
 */
internal fun page(vararg names: String, root: String? = null): MockResponse {
    val rows = names.joinToString("") { name ->
        val kind = if (name.endsWith("/")) "directory" else "file"
        """<tr class="entry-type-$kind"><td><a class="$kind" href="$name">$name</a></td></tr>"""
    }
    val crumbs = root?.let { """<a href="$it"><bdi>nas</bdi></a>/<span>here</span>""" } ?: "<bdi>nas</bdi>"
    return MockResponse.Builder().setHeader("Content-Type", "text/html; charset=utf-8")
        .body("""<h1 class="title">$crumbs</h1><table><tr><th class="name">Name</th></tr>$rows</table>""")
        .build()
}
