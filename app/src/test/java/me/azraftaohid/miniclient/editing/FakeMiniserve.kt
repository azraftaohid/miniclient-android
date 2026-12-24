package me.azraftaohid.miniclient.editing

import java.util.Collections
import java.util.concurrent.ConcurrentSkipListMap
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.renamedUploadName
import me.azraftaohid.miniclient.ui.browse.receiptFor
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8

/**
 * One folder that behaves like miniserve's, for what no real server does on demand: other people's changes at a
 * certain moment, and answers that get lost. `SaveContractTest` checks the normal behavior with the real ones.
 */
internal class FakeMiniserve : Dispatcher() {
    enum class Duplicates { ERROR, OVERWRITE, RENAME }

    var duplicates = Duplicates.OVERWRITE
    var canDelete = true
    val files = ConcurrentSkipListMap<String, String>()
    val folders: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    val symlinks: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** What the app asked for, such as `list`, `read a.txt`, `upload a.txt` and `delete a.txt`. */
    val log: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Runs before the server acts on a request, with its entry in the [log]. */
    var before: (String) -> Unit = {}

    /** Runs after the server has acted on a request, and can replace its answer. */
    var answer: (String, MockResponse) -> MockResponse = { _, response -> response }

    val uploads: List<String> get() = log.filter { it.startsWith("upload") }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val name = request.url.pathSegments.single()
        val (action, act) = when {
            request.method == "POST" && name == "upload" -> {
                val (file, content) = parseUpload(request)
                "upload $file" to { upload(file, content, request) }
            }
            request.method == "POST" -> {
                val path = requireNotNull(RemotePath.decodeOrNull(requireNotNull(request.url.queryParameter("path"))))
                "delete ${path.name}" to {
                    files.remove(path.name)
                    receiptFor(request)
                }
            }
            name.isEmpty() -> "list" to ::listing
            else -> "read $name" to { files[name]?.let(::file) ?: MockResponse(code = 404) }
        }
        log += action
        before(action)
        return answer(action, act())
    }

    private fun upload(name: String, content: String, request: RecordedRequest): MockResponse = synchronized(files) {
        val exists = name in files || name in folders
        val target = when {
            !exists || duplicates == Duplicates.OVERWRITE -> name
            duplicates == Duplicates.RENAME ->
                generateSequence(1) { it + 1 }.map { renamedUploadName(name, it) }.first { it !in files }
            else -> return MockResponse(code = 409, body = "File already exists")
        }
        files[target] = content
        receiptFor(request)
    }

    private fun parseUpload(request: RecordedRequest): Pair<String, String> {
        val body = requireNotNull(request.body)
        val headEnd = body.indexOf("\r\n\r\n".encodeUtf8())
        val head = body.substring(0, headEnd).utf8()
        val content = body.substring(headEnd + 4, body.lastIndexOf("\r\n--".encodeUtf8()))
        check(request.headers["X-File-Hash"] == content.sha256().hex()) { "Wrong hash" }
        return Regex("filename=\"(.*)\"").find(head)!!.groupValues[1] to content.utf8()
    }

    private fun listing(): MockResponse {
        val rows = files.keys.joinToString("") { name ->
            val link = if (name in symlinks) """<a class="symlink" href="$name">$name</a><a class="file">x</a>""" else """<a class="file" href="$name">$name</a>"""
            val form = if (canDelete) """<td><form class="rm_form"></form></td>""" else ""
            """<tr class="entry-type-file"><td>$link</td>$form</tr>"""
        } + folders.joinToString("") {
            """<tr class="entry-type-directory"><td><a class="directory" href="$it/">$it</a></td></tr>"""
        }
        val actions = if (canDelete) """<th class="actions"></th>""" else ""
        return MockResponse.Builder().setHeader("Content-Type", "text/html; charset=utf-8")
            .body("""<h1 class="title"><bdi>nas</bdi></h1><table><tr><th class="name"></th>$actions</tr>$rows</table>""")
            .build()
    }

    private fun file(content: String): MockResponse = MockResponse.Builder()
        .setHeader("Content-Disposition", "inline; filename=\"x\"")
        .setHeader("Content-Type", "text/plain; charset=utf-8")
        .body(Buffer().writeUtf8(content))
        .build()
}
