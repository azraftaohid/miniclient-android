package me.azraftaohid.miniclient.protocol

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertThrows

internal fun MockWebServer.address(path: String = ""): ServerAddress = ServerAddress(
    scheme = if (url("/").isHttps) Scheme.HTTPS else Scheme.HTTP,
    host = hostName,
    port = port,
    path = requireNotNull(RemotePath.decodeOrNull(path)),
)

internal fun redirect(location: String, code: Int = 302): MockResponse =
    MockResponse.Builder().code(code).setHeader("Location", location).build()

internal fun file(content: String): MockResponse = MockResponse.Builder()
    .setHeader("Content-Disposition", "inline; filename=\"a.txt\"")
    .setHeader("Content-Type", "text/plain; charset=utf-8")
    .body(content)
    .build()

/** Runs [block] on real threads and returns the error it fails with. */
internal fun serverErrorOf(block: suspend () -> Unit): ServerError =
    assertThrows(ServerException::class.java) { runBlocking { block() } }.error
