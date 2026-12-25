package me.azraftaohid.miniclient.transfers

import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import androidx.test.platform.app.InstrumentationRegistry
import java.util.zip.CRC32
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.BufferedSink
import org.junit.Assert.assertEquals

/** The real app with a server of its own, for tests that need the phone's screen, notifications or jobs. */
internal class TransferDevice(port: Int = 0) : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val app = instrumentation.targetContext.applicationContext as MiniClientApp
    val engine = app.graph.transfers
    val server = MockWebServer()

    init {
        runBlocking { deleteServers() }
        server.start(port)
    }

    suspend fun addServer() = app.graph.servers.save(
        ServerProfile(SERVER, "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port), createdAt = 1),
    )

    /** Also deletes all transfers that are not completed. */
    private suspend fun deleteServers() =
        app.graph.servers.servers.first().forEach { app.graph.serverRemover.remove(it.id) }

    /** Runs a command as `adb shell` does, and returns what it prints. */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    /**
     * Opens the app, or brings it back to the front, as a tap on its icon does.
     *
     * @param isFirst closes what an earlier test has left. The test runner finishes the app's screen after each test,
     *   but not Android's question for the permission above it.
     */
    fun openApp(isFirst: Boolean = false) {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        val launcher = "-a ${Intent.ACTION_MAIN} -c ${Intent.CATEGORY_LAUNCHER}"
        val flags = if (isFirst) "--activity-clear-task" else ""
        shell("am start -W $launcher $flags -n ${app.packageName}/me.azraftaohid.miniclient.MainActivity")
    }

    fun leaveApp() {
        shell("input keyevent KEYCODE_HOME")
    }

    val holdsWakeLock: Boolean get() = "'${TransferService.WAKE_LOCK_TAG}'" in shell("dumpsys power")

    suspend fun awaitItem(id: String, seconds: Int = 20, condition: (TransferItem) -> Boolean): TransferItem =
        withTimeoutOrNull(seconds * 1_000L) {
            engine.items.mapNotNull { items -> items.find { it.id == id } }.first(condition)
        } ?: throw AssertionError("Not what was expected within $seconds seconds: ${engine.items.first()}")

    suspend fun waitUntil(what: String, seconds: Int = 20, condition: suspend () -> Boolean) {
        withTimeoutOrNull(seconds * 1_000L) { while (!condition()) delay(100) } ?: throw AssertionError("Not in time: $what")
    }

    suspend fun waitForService(isRunning: Boolean) =
        waitUntil("isRunning is $isRunning") { TransferService.isRunning.value == isRunning }

    /** Compares the whole file, and then deletes it. */
    fun checkAndDelete(item: TransferItem, file: BigFile) {
        val uri = requireNotNull(item.uri).toUri()
        try {
            assertEquals(null, item.message)
            val found = CRC32()
            val expected = CRC32()
            val buffer = ByteArray(BigFile.BLOCK)
            var size = 0L
            requireNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    found.update(buffer, 0, count)
                    size += count
                }
            }
            assertEquals(file.size, size)
            file.pieces(from = 0) { bytes, start, count -> expected.update(bytes, start, count) }
            assertEquals(expected.value, found.value)
        } finally {
            app.contentResolver.delete(uri, null, null)
        }
    }

    override fun close() {
        shell("input keyevent KEYCODE_WAKEUP")
        leaveApp()
        runBlocking { deleteServers() }
        server.close()
    }

    companion object {
        const val SERVER = "transfer-test"
    }
}

/**
 * A file that is made up while it is sent, so that it needs no memory. It can be continued.
 *
 * @param pause how long to wait after every MiB, in milliseconds
 */
internal class BigFile(val size: Long, @Volatile var pause: Long) : Dispatcher() {
    @Volatile var requestedStarts = emptyList<Long>()
        private set

    override fun dispatch(request: RecordedRequest): MockResponse {
        val from = request.headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toLong() ?: 0
        synchronized(this) { requestedStarts += from }
        val body = object : MockResponseBody {
            override val contentLength = size - from

            override fun writeTo(sink: BufferedSink) = pieces(from) { bytes, start, count ->
                sink.write(bytes, start, count)
                sink.flush()
                Thread.sleep(pause)
            }
        }
        return MockResponse.Builder().apply {
            code(if (from == 0L) 200 else 206)
            setHeader("Content-Disposition", "attachment; filename=\"file\"")
            setHeader("Content-Type", "application/octet-stream")
            setHeader("ETag", "\"one\"")
            if (from > 0) setHeader("Content-Range", "bytes $from-${size - 1}/$size")
            body(body)
        }.build()
    }

    /** Every MiB has another content, so that a wrong position is noticed. */
    fun pieces(from: Long, use: (bytes: ByteArray, start: Int, count: Int) -> Unit) {
        var position = from
        while (position < size) {
            val number = position / BLOCK
            val block = ByteArray(BLOCK) { (it * 31 + it / 251 + number).toByte() }
            val start = (position % BLOCK).toInt()
            val count = minOf(BLOCK - start.toLong(), size - position).toInt()
            use(block, start, count)
            position += count
        }
    }

    companion object {
        const val BLOCK = 1024 * 1024
    }
}
