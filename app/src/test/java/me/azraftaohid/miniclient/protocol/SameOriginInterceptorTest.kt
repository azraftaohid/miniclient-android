package me.azraftaohid.miniclient.protocol

import java.io.IOException
import me.azraftaohid.miniclient.core.Scheme
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

/** Who receives the password (`INV-2`). [RedirectRulesTest] covers where redirects may lead. */
class SameOriginInterceptorTest {

    private val server = MockWebServer()
    private val other = MockWebServer()
    private val clients = HttpClients()

    @Before
    fun start() {
        server.start()
        other.start()
    }

    @After
    fun stop() {
        server.close()
        other.close()
    }

    private fun access(user: String = "me", password: String = "secret") =
        ServerAccess(server.address(), user, password)

    private fun get(access: ServerAccess, url: HttpUrl) =
        clients.clientFor(access).newCall(Request.Builder().url(url).build()).execute().close()

    @Test
    fun `the server receives the password`() {
        server.enqueue(MockResponse())
        get(access(), server.url("/a"))
        assertEquals(Credentials.basic("me", "secret"), server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `the password is sent as UTF-8`() {
        server.enqueue(MockResponse())
        get(access("jürgen", "пароль"), server.url("/"))
        assertEquals(
            Credentials.basic("jürgen", "пароль", Charsets.UTF_8),
            server.takeRequest().headers["Authorization"],
        )
    }

    @Test
    fun `without a password there is no header`() {
        server.enqueue(MockResponse())
        get(access("", ""), server.url("/"))
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `another port or host does not receive the password`() {
        other.enqueue(MockResponse())
        get(access(), other.url("/"))
        assertNull(other.takeRequest().headers["Authorization"])

        // The same machine and port, but under another name.
        server.enqueue(MockResponse())
        val otherName = if (server.hostName == "127.0.0.1") "localhost" else "127.0.0.1"
        get(access(), server.url("/").newBuilder().host(otherName).build())
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `the password for HTTPS is not sent over HTTP on the same port`() {
        server.enqueue(MockResponse())
        val access = ServerAccess(server.address().copy(scheme = Scheme.HTTPS), "me", "secret")
        get(access, server.url("/"))
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `a request that follows a redirect has the password too`() {
        server.enqueue(redirect("/b"))
        server.enqueue(MockResponse())
        get(access(), server.url("/a"))
        server.takeRequest()
        val second = server.takeRequest()
        assertEquals("/b", second.url.encodedPath)
        assertEquals(Credentials.basic("me", "secret"), second.headers["Authorization"])
    }

    @Test
    fun `the client for external images has no password`() {
        server.enqueue(redirect("/b"))
        clients.clientFor(access())
        clients.external.newCall(Request.Builder().url(server.url("/")).build()).execute().use {
            assertEquals(302, it.code)
        }
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `equal access shares a client until it is evicted`() {
        val first = clients.clientFor(access())
        assertSame(first, clients.clientFor(access()))
        assertNotSame(first, clients.clientFor(access(password = "changed")))
        clients.evict(access())
        assertNotSame(first, clients.clientFor(access()))
    }

    @Test
    fun `access does not print the password`() {
        assertFalse("secret" in access().toString())
        assertFalse("me" in access().toString().removePrefix("ServerAccess"))
    }

    @Test
    fun `changes are never redirected`() {
        for (code in listOf(301, 302, 303, 307, 308)) {
            server.enqueue(redirect("/b", code))
            val post = Request.Builder().url(server.url("/a")).post("x".toRequestBody()).build()
            clients.clientFor(access()).newCall(post).execute().use { assertEquals(code, it.code) }
        }
        assertEquals(5, server.requestCount)
    }

    @Test(expected = IOException::class)
    fun `a failed redirect reaches callers as an IOException`() {
        server.enqueue(redirect(other.url("/").toString()))
        get(access(), server.url("/"))
    }
}
