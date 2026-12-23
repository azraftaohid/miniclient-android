package me.azraftaohid.miniclient.contract

import me.azraftaohid.miniclient.protocol.ErrorPageParser
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Plain and HTML errors give the same short message (`B-5`, `PROT-05`). */
@RunWith(Parameterized::class)
class ErrorPageContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val client = OkHttpClient()

    @Test
    fun `plain text and web pages give the same message`() {
        folder.root.write("taken.txt")

        val plain = MiniserveProcess.start(version, folder.root, "-u", "-R").use { server ->
            assertInvalidPath(message(server, "/rm?path=/missing", isHtml = true))
            listOf(
                message(server, "/upload?path=/", isHtml = false),
                message(server, "/upload?path=/missing", isHtml = false),
            )
        }
        val html = MiniserveProcess.start(version, folder.root, "-u", "-R", "--route-prefix", "pre").use { server ->
            assertInvalidPath(message(server, "/pre/rm?path=/missing", isHtml = true))
            listOf(
                message(server, "/pre/upload?path=/", isHtml = true),
                message(server, "/pre/upload?path=/missing", isHtml = true),
            )
        }

        assertEquals(plain, html)
        assertEquals("File already exists, and the on_duplicate_files option is set to error out", plain[0])
        assertInvalidPath(plain[1])
    }

    private fun assertInvalidPath(message: String) {
        assertTrue(message, message.startsWith("Invalid HTTP request"))
        assertTrue(message, message.endsWith("Invalid value for 'path' parameter"))
    }

    /** Uploads `taken.txt` and returns the message of the error that must follow. */
    private fun message(server: MiniserveProcess, path: String, isHtml: Boolean): String {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file_to_upload", "taken.txt", "new".toRequestBody())
            .build()
        return client.newCall(Request.Builder().url(server.baseUrl + path).post(body).build()).execute().use {
            assertFalse(it.isSuccessful)
            val text = it.body.string()
            assertEquals(isHtml, "<html" in text)
            requireNotNull(ErrorPageParser.parse(text, it.header("Content-Type")))
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
