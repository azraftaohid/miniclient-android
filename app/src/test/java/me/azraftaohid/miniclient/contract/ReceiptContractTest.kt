package me.azraftaohid.miniclient.contract

import me.azraftaohid.miniclient.protocol.ChangeResult
import me.azraftaohid.miniclient.protocol.MutationReceipt
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** miniserve repeats the `Referer` after a change, and only then (`B-2`). */
@RunWith(Parameterized::class)
class ReceiptContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val client = OkHttpClient.Builder().followRedirects(false).build()

    @Test
    fun `every kind of change gives a receipt`() {
        for (prefix in listOf("", "/pre")) {
            val options = arrayOf("-u", "-U", "-R") + if (prefix.isEmpty()) emptyArray() else arrayOf("--route-prefix", "pre")
            MiniserveProcess.start(version, folder.root, *options).use { server ->
                val upload = form { addFormDataPart("file_to_upload", "a.txt", "hello".toRequestBody()) }
                assertReceipt(server, "$prefix/upload?path=/", upload)
                assertReceipt(server, "$prefix/upload?path=/", form { addFormDataPart("mkdir", "sub") })
                assertReceipt(server, "$prefix/rm?path=/a.txt", ByteArray(0).toRequestBody())
                assertReceipt(server, "$prefix/rm?path=/sub", ByteArray(0).toRequestBody())

                // The item is gone, so nothing is changed.
                val (result, status) = post(server, "$prefix/rm?path=/sub", ByteArray(0).toRequestBody())
                assertEquals(ChangeResult.UNCONFIRMED to 400, result to status)
            }
        }
    }

    @Test
    fun `without a Referer the server answers with a slash`() {
        MiniserveProcess.start(version, folder.root, "-u", "-U").use { server ->
            val request = Request.Builder().url("${server.baseUrl}/upload?path=/")
                .post(form { addFormDataPart("mkdir", "sub") }).build()
            client.newCall(request).execute().use { assertEquals(303 to "/", it.code to it.header("Location")) }
        }
    }

    private fun form(add: MultipartBody.Builder.() -> Unit): RequestBody =
        MultipartBody.Builder().setType(MultipartBody.FORM).apply(add).build()

    private fun assertReceipt(server: MiniserveProcess, path: String, body: RequestBody) =
        assertEquals(path, ChangeResult.CONFIRMED to 303, post(server, path, body))

    private fun post(server: MiniserveProcess, path: String, body: RequestBody): Pair<ChangeResult, Int> {
        val url = (server.baseUrl + path).toHttpUrl()
        val receipt = MutationReceipt(url)
        val request = Request.Builder().url(url).header("Referer", receipt.referer).post(body).build()
        return client.newCall(request).execute().use { receipt.check(it) to it.code }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
