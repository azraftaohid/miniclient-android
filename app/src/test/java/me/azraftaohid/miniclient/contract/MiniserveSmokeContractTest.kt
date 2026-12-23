package me.azraftaohid.miniclient.contract

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class MiniserveSmokeContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val client = OkHttpClient()

    @Test
    fun `is the expected version`() {
        val process = ProcessBuilder(version.binary().path, "--version").redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertTrue(process.waitFor(5, TimeUnit.SECONDS))
        assertEquals(version.versionOutput, output.trim())
    }

    @Test
    fun `answers the healthcheck and serves the folder`() {
        folder.newFile("hello.txt").writeText("Hello from the contract test\n")

        MiniserveProcess.start(version, folder.root).use { server ->
            get(server, MiniserveProcess.HEALTHCHECK_PATH).use { assertEquals(200, it.code) }
            get(server, "/").use {
                assertEquals(200, it.code)
                assertTrue(it.body.string().contains("hello.txt"))
            }
            get(server, "/hello.txt").use {
                assertEquals(200, it.code)
                assertNotNull(it.header("Content-Disposition"))
                assertEquals("Hello from the contract test\n", it.body.string())
            }
        }
    }

    @Test
    fun `serves the folder when an option takes an optional value`() {
        folder.newFile("hello.txt")

        MiniserveProcess.start(version, folder.root, "-u").use { server ->
            get(server, "/").use { assertTrue(it.body.string().contains("hello.txt")) }
        }
    }

    @Test
    fun `stops the server on close`() {
        val server = MiniserveProcess.start(version, folder.root)
        assertTrue(server.isAlive)
        server.close()
        assertFalse(server.isAlive)
    }

    private fun get(server: MiniserveProcess, path: String): Response =
        client.newCall(Request.Builder().url(server.baseUrl + path).build()).execute()

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
