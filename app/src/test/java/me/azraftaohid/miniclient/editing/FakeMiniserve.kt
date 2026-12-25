package me.azraftaohid.miniclient.editing

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.net.ServerSocketFactory
import kotlin.concurrent.read
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.renamedUploadName
import me.azraftaohid.miniclient.protocol.fileNameFrom
import me.azraftaohid.miniclient.protocol.redirect
import me.azraftaohid.miniclient.ui.browse.receiptFor
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.utf8Size

/** One folder on a server. A test can watch every request, and disturb it before or after the server acts on it. */
internal abstract class WatchedServer : Dispatcher() {
    /**
     * What the app asked for: `list`, `read a.txt`, `upload a.txt`, `delete a.txt`, or `check a.txt` if it wanted only
     * the headers.
     */
    val log: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Runs before the server acts on a request, with its entry in the [log]. */
    var before: (String) -> Unit = {}

    /** Answers a request without acting on it. Returns null if the server acts as usual. */
    var instead: (String) -> MockResponse? = { null }

    /** Runs after the server has acted on a request, and can replace its answer. */
    var answer: (String, MockResponse) -> MockResponse = { _, response -> response }

    /** The text of every file in the folder, by its name. */
    abstract fun contents(): Map<String, String>

    /** Somebody else stores a file, or deletes it if [content] is null. */
    abstract fun change(name: String, content: String?)

    /** Somebody else replaces whatever has this name by a folder. */
    abstract fun changeToFolder(name: String)

    abstract fun hasFolder(name: String): Boolean

    /** Somebody else replaces whatever has this name by a link to the file [to]. */
    abstract fun changeToLink(name: String, to: String)

    protected abstract fun act(request: RecordedRequest): MockResponse

    private val handling = ReentrantReadWriteLock()

    /** An app that was killed does not wait for its last answer. After this, the server has finished with it too. */
    fun awaitIdle() {
        check(handling.writeLock().tryLock(10, TimeUnit.SECONDS)) { "The test's server hangs" }
        handling.writeLock().unlock()
    }

    final override fun dispatch(request: RecordedRequest): MockResponse = handling.read {
        try {
            val action = actionOf(request)
            log += action
            before(action)
            instead(action) ?: answer(action, act(request))
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            // Without an answer, the app would wait for a minute. This one appears in the message of the failed test.
            MockResponse.Builder().code(599).setHeader("Content-Type", "text/plain").body("The test's server: $e")
                .build()
        }
    }

    private fun actionOf(request: RecordedRequest): String {
        val name = request.url.pathSegments.last()
        return when {
            request.method == "POST" && name == "upload" -> "upload ${uploadedFile(request).first}"
            request.method == "POST" -> "delete ${deletedName(request)}"
            // Also for a folder.
            request.method == "HEAD" -> "check ${request.url.pathSegments.last { it.isNotEmpty() }}"
            name.isEmpty() -> "list"
            else -> "read $name"
        }
    }
}

/** The name and the content in an upload. */
internal fun uploadedFile(request: RecordedRequest): Pair<String, ByteString> {
    val body = requireNotNull(request.body)
    val headEnd = body.indexOf("\r\n\r\n".encodeUtf8())
    val disposition = body.substring(0, headEnd).utf8().lines().single { it.startsWith("Content-Disposition") }
    val content = body.substring(headEnd + 4, body.lastIndexOf("\r\n--".encodeUtf8()))
    return requireNotNull(fileNameFrom(disposition)) to content
}

private fun deletedName(request: RecordedRequest): String =
    requireNotNull(RemotePath.decodeOrNull(requireNotNull(request.url.encodedQuery).removePrefix("path="))?.name)

/**
 * One folder that behaves like miniserve's, for what no real server does on demand: other people's changes at a
 * certain moment, and answers that get lost. `SaveContractTest` checks the normal behavior with the real ones.
 */
internal class FakeMiniserve : WatchedServer() {
    enum class Duplicates { ERROR, OVERWRITE, RENAME }

    var duplicates = Duplicates.OVERWRITE
    var canDelete = true
    var canUpload = true
    val files = ConcurrentSkipListMap<String, String>()
    val folders: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** Files that the page marks as links. What they lead to does not matter. */
    val symlinks: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** Links to other files in this folder. */
    val links = ConcurrentSkipListMap<String, String>()

    /** Like the option `-l`, which is off by default (`B-16`). */
    var marksLinks = true

    val uploads: List<String> get() = log.filter { it.startsWith("upload") }

    /** A link shows the file that it leads to, and nothing if there is none. */
    override fun contents(): Map<String, String> =
        files + links.mapNotNull { (name, to) -> files[to]?.let { name to it } }

    override fun change(name: String, content: String?) {
        remove(name)
        if (content != null) files[name] = content
    }

    override fun changeToFolder(name: String) {
        remove(name)
        folders += name
    }

    override fun hasFolder(name: String): Boolean = name in folders

    override fun changeToLink(name: String, to: String) {
        remove(name)
        links[name] = to
    }

    private fun remove(name: String) {
        folders -= name
        links.remove(name)
        files.remove(name)
    }

    fun clear() {
        files.clear()
        folders.clear()
        symlinks.clear()
        links.clear()
    }

    override fun act(request: RecordedRequest): MockResponse {
        val path = request.url.pathSegments
        return when {
            request.method == "POST" && path.last() == "upload" ->
                if (canUpload) upload(request) else MockResponse(code = 403)
            request.method == "POST" -> delete(request)
            // As in B-22. There, the headers of a folder's page do not say that it is a file.
            path.last() in folders -> redirect("/${path.last()}/", code = 307)
            request.method == "HEAD" -> file(links[path.last()] ?: path.last(), hasBody = false)
            path == listOf("") -> listing("<bdi>nas</bdi>", contents().keys, folders)
            // The page of a folder in this one. It is always empty, and leads back here (B-4).
            path.last().isEmpty() -> listing("<a href=\"/\"><bdi>nas</bdi></a>", emptySet(), emptySet())
            else -> file(links[path.last()] ?: path.last(), hasBody = true)
        }
    }

    /** Like the real one, this deletes a folder with everything in it, and the file behind a link (`B-16`). */
    private fun delete(request: RecordedRequest): MockResponse {
        val name = deletedName(request).let { links[it] ?: it }
        return when {
            !canDelete -> MockResponse(code = 403)
            files.remove(name) != null || folders.remove(name) -> receiptFor(request)
            // As in B-19.
            else -> MockResponse(code = 400)
        }
    }

    private fun upload(request: RecordedRequest): MockResponse = synchronized(files) {
        val (name, content) = uploadedFile(request)
        check(request.headers["X-File-Hash"] == content.sha256().hex()) { "Wrong hash" }
        val taken = contents().keys + folders
        val target = when {
            // Also if the name is a link that leads nowhere.
            name !in taken -> name
            duplicates == Duplicates.OVERWRITE -> if (name in folders) return MockResponse(code = 500) else name
            duplicates == Duplicates.RENAME ->
                generateSequence(1) { it + 1 }.map { renamedUploadName(name, it) }.first { it !in taken }
            else -> return MockResponse(code = 409, body = "File already exists")
        }
        // The upload takes the place of a link, and leaves the file behind it as it was (B-17).
        change(target, content.utf8())
        receiptFor(request)
    }

    private fun listing(title: String, files: Set<String>, folders: Set<String>): MockResponse {
        fun encoded(name: String) = RemotePath(listOf(name)).encode()
        val fileRows = files.joinToString("") { name ->
            val isMarked = name in symlinks || (marksLinks && name in links)
            val symlink = if (isMarked) """<a class="symlink" href="${encoded(name)}">x</a>""" else ""
            val form = if (canDelete) """<td><form class="rm_form"></form></td>""" else ""
            val cell = """<td>$symlink<a class="file" href="${encoded(name)}">x</a></td>"""
            """<tr class="entry-type-file">$cell$form</tr>"""
        }
        val folderRows = folders.joinToString("") { name ->
            val link = """<a class="directory" href="${encoded(name)}/">x</a>"""
            """<tr class="entry-type-directory"><td>$link</td></tr>"""
        }
        val tools = if (canUpload) """<div class="toolbar"><form id="file_submit"></form></div>""" else ""
        val head = """<tr><th class="name"></th>${if (canDelete) """<th class="actions"></th>""" else ""}</tr>"""
        return MockResponse.Builder().setHeader("Content-Type", "text/html; charset=utf-8")
            .body("""<h1 class="title">$title</h1>$tools<table>$head$fileRows$folderRows</table>""")
            .build()
    }

    /** @param name not of a link, but of the file behind it, so that both have the same tag */
    private fun file(name: String, hasBody: Boolean): MockResponse {
        val content = files[name] ?: return MockResponse(code = 404)
        return MockResponse.Builder()
            .setHeader("Content-Disposition", "inline; filename=\"x\"")
            .setHeader("Content-Type", "text/plain; charset=utf-8")
            .setHeader("ETag", "\"${name.hashCode()}-${content.hashCode()}\"")
            .apply {
                if (hasBody) body(Buffer().writeUtf8(content)) else setHeader("Content-Length", content.utf8Size())
            }
            .build()
    }
}

/** The connection breaks before the answer arrives. */
internal fun lostAnswer(): MockResponse =
    MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build()

/**
 * A web server for thousands of requests. An ordinary one sends the content of an answer only after the client has
 * confirmed the headers, which takes 40 ms.
 */
internal fun quickWebServer(dispatcher: Dispatcher) = MockWebServer().apply {
    this.dispatcher = dispatcher
    serverSocketFactory = object : ServerSocketFactory() {
        override fun createServerSocket() = object : ServerSocket() {
            override fun accept(): Socket = super.accept().apply { tcpNoDelay = true }
        }

        override fun createServerSocket(port: Int) = error("Not used")
        override fun createServerSocket(port: Int, backlog: Int) = error("Not used")
        override fun createServerSocket(port: Int, backlog: Int, address: InetAddress?) = error("Not used")
    }
}
