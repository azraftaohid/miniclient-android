package me.azraftaohid.miniclient.servers

import java.net.InetAddress
import me.azraftaohid.miniclient.core.TypedAddress
import mockwebserver3.MockResponse
import org.junit.Assert.assertTrue

internal fun attempt(address: String, user: String = "", password: String = ""): ConnectionAttempt =
    ConnectionAttempt.of(requireNotNull(TypedAddress.parseOrNull(address)), user, password)

/** Returns the outcome if it has the expected type. */
internal inline fun <reified T : ConnectionResult> ConnectionResult.expect(): T {
    assertTrue("Expected ${T::class.simpleName}, but got $this", this is T)
    return this as T
}

internal fun folderPage(title: String = "Files"): MockResponse = MockResponse.Builder()
    .setHeader("Content-Type", "text/html; charset=utf-8")
    .body("""<h1 class="title"><bdi>$title</bdi></h1><table><tr><th class="name">Name</th></tr></table>""")
    .build()

internal val passwordNeeded = MockResponse(code = 401)

/** An address on the internet. */
internal val publicIp: InetAddress = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
