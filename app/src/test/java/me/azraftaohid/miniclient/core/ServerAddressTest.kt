package me.azraftaohid.miniclient.core

import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ServerAddressTest {

    private fun parse(input: String): TypedAddress =
        requireNotNull(TypedAddress.parseOrNull(input)) { "Not accepted: $input" }

    private fun url(input: String): String = parse(input).let { it.withScheme(it.scheme ?: Scheme.HTTP) }.url

    @Test
    fun `a full address is taken apart`() {
        val typed = parse("HTTPS://Example.ORG:8443/files/My%20Docs/")
        assertEquals(Scheme.HTTPS, typed.scheme)
        assertEquals("example.org", typed.host)
        assertEquals(8443, typed.port)
        assertEquals(listOf("files", "My Docs"), typed.path.segments)
        assertNull(typed.user)
        assertNull(typed.password)
    }

    @Test
    fun `a missing scheme is not guessed`() {
        for (input in listOf("192.168.1.10:8080", "localhost:8080", "  nas:8080/  ")) {
            val typed = parse(input)
            assertNull(typed.scheme)
            assertEquals(8080, typed.port)
        }
        assertEquals("https://nas/", parse("nas").withScheme(Scheme.HTTPS).url)
        assertEquals("http://nas/", parse("nas").withScheme(Scheme.HTTP).url)
        assertEquals(443, parse("nas").withScheme(Scheme.HTTPS).port)
        assertEquals("https://nas:80/", parse("nas:80").withScheme(Scheme.HTTPS).url)
    }

    @Test
    fun `the typed text is kept without the credentials`() {
        assertEquals("nas:443/a b", parse(" me:p@ss@nas:443/a b?x=1#y ").text)
        assertEquals("HTTP://nas", parse("HTTP://me@nas").text)
        assertEquals("nas:8080/", parse("nas:8080/").text)
    }

    @Test
    fun `equal addresses have equal URLs`() {
        assertEquals("http://nas/", url("http://NAS:80"))
        assertEquals("http://nas/", url("http://nas./"))
        assertEquals("http://nas/a/b", url("http://nas//a//b//"))
        assertEquals("http://nas/a", url("http://nas/a/?sort=name&order=asc#top"))
        assertEquals("http://nas/", url("http://nas?sort=name"))
        assertEquals("http://nas/a%20b/%C3%A9", url("http://nas/a b/é"))
        assertEquals("http://xn--bcher-kva.example/", url("http://Bücher.example"))
        assertEquals("http://my_nas:8080/", url("my_nas:8080"))
    }

    @Test
    fun `IPv6 addresses are shortened`() {
        val expected = mapOf(
            "[::1]:8080" to "http://[::1]:8080/",
            "[::]" to "http://[::]/",
            "[FD00:0:0:0:0:0:0:1]" to "http://[fd00::1]/",
            "[2001:db8:0:1:1:1:1:1]" to "http://[2001:db8:0:1:1:1:1:1]/",
            "[2001:0:0:1:0:0:0:1]" to "http://[2001:0:0:1::1]/",
            "[1:2:3:4:5:6:7::]" to "http://[1:2:3:4:5:6:7:0]/",
            "[::ffff:192.168.1.1]" to "http://[::ffff:c0a8:101]/",
            "http://user:pw@[fe80::1]:81/x" to "http://[fe80::1]:81/x",
        )
        assertEquals(expected, expected.keys.associateWith(::url))
    }

    @Test
    fun `typed credentials are moved out of the address`() {
        val typed = parse("http://user:pass@host:8080/files")
        assertEquals("user", typed.user)
        assertEquals("pass", typed.password)

        val address = typed.withScheme(Scheme.HTTP)
        assertEquals("http://host:8080/files", address.url)
        for (text in listOf(typed.toString(), address.toString(), Json.encodeToString(address))) {
            assertFalse(text, "user" in text || "pass" in text)
        }
    }

    @Test
    fun `credentials can contain special characters`() {
        fun credentials(input: String) = parse(input).let { it.user to it.password }

        assertEquals("me" to null, credentials("me@host"))
        assertEquals("me" to null, credentials("me:@host"))
        assertEquals("" to "pw", credentials(":pw@host"))
        assertEquals(null to null, credentials("@host"))
        assertEquals("me" to "a:b", credentials("me:a:b@host"))
        assertEquals("me" to "p@ss", credentials("me:p@ss@host"))
        assertEquals("m@e" to "p/ss é", credentials("https://m%40e:p%2Fss%20%C3%A9@host"))
        assertEquals("me" to "50%off", credentials("me:50%off@host"))
        assertEquals("host", parse("me:p@ss@host").host)
    }

    @Test
    fun `an at sign in the path is not a credential`() {
        val typed = parse("http://host/@scope/a@b")
        assertNull(typed.user)
        assertEquals(listOf("@scope", "a@b"), typed.path.segments)
    }

    @Test
    fun `text that is not a server address is refused`() {
        for (input in listOf(
            "", "  ", "http://", "http:///path", "//host", "ftp://host", "file:///etc", "http:/host", "http:host",
            "host:", "host:0", "host:65536", "host:80a", "host:+80", "host:-1", "host:99999999999", "user:pw@",
            "my host", "a..b", ".host", "ho\"st", "host\\x", "a".repeat(64) + ".org", "a.".repeat(127) + "org",
            "::1", "[::1", "[]", "[::1]8080", "[::1]:", "[:::1]", "[1::2::3]", "[1:2:3:4:5:6:7]",
            "[1:2:3:4:5:6:7:8:9]", "[1:2:3:4::5:6:7:8]", "[12345::]", "[g::]", "[1.2.3.4]", "[1.2.3.4::]", "[fe80::1%25wlan0]",
            "192.168.1", "192.168.1.256", "192.168.1.1.1", "010.0.0.1", "127.1", "2130706433", "0x7f000001", "0x7f.1",
            "http://host/../etc", "http://host/a%2Fb", "http://host/%zz",
        )) {
            assertNull(input, TypedAddress.parseOrNull(input))
        }
    }

    @Test
    fun `an address survives storage`() {
        val address = ServerAddress(Scheme.HTTPS, "nas", 8443, RemotePath(listOf("a b")))
        assertEquals(address, Json.decodeFromString<ServerAddress>(Json.encodeToString(address)))
    }

    // Public and private addresses (A-1)

    private val noLookup: (String) -> List<InetAddress> = { throw AssertionError("Looked up $it") }

    private fun assertScope(expected: HostScope, vararg hosts: String) = hosts.forEach { host ->
        assertEquals(host, expected, parse(host).withScheme(Scheme.HTTP).findHostScope(noLookup))
    }

    @Test
    fun `private IPv4 ranges end where they should`() {
        assertScope(
            HostScope.PRIVATE,
            "127.0.0.1", "127.255.255.255", "10.0.0.0", "10.255.255.255", "172.16.0.0", "172.31.255.255",
            "192.168.0.0", "192.168.255.255", "169.254.0.0", "169.254.255.255", "100.64.0.0", "100.127.255.255",
        )
        assertScope(
            HostScope.PUBLIC,
            "126.255.255.255", "128.0.0.0", "9.255.255.255", "11.0.0.0", "172.15.255.255", "172.32.0.0",
            "192.167.255.255", "192.169.0.0", "169.253.255.255", "169.255.0.0", "100.63.255.255", "100.128.0.0",
            "8.8.8.8",
        )
    }

    @Test
    fun `private IPv6 ranges end where they should`() {
        assertScope(
            HostScope.PRIVATE,
            "[::1]", "[fe80::]", "[fe80::1]", "[febf:ffff::1]", "[fc00::]", "[fd7a:115c:a1e0::1]", "[fdff:ffff::1]",
            "[::ffff:127.0.0.1]", "[::ffff:10.1.2.3]", "[::ffff:192.168.1.1]", "[::ffff:100.64.0.1]",
        )
        assertScope(
            HostScope.PUBLIC,
            "[::]", "[::2]", "[1::1]", "[fe7f::1]", "[fec0::1]", "[fbff::1]", "[fe00::1]", "[2001:4860:4860::8888]",
            "[::ffff:8.8.8.8]", "[::ffff:100.128.0.0]", "[::fffe:10.0.0.1]", "[::10.0.0.1]",
        )
    }

    @Test
    fun `a name is private only if all its addresses are`() {
        fun scopeOf(vararg addresses: String) = parse("nas.example").withScheme(Scheme.HTTP).findHostScope { name ->
            assertEquals("nas.example", name)
            addresses.map(InetAddress::getByName)
        }

        assertEquals(HostScope.PRIVATE, scopeOf("192.168.1.2"))
        assertEquals(HostScope.PRIVATE, scopeOf("192.168.1.2", "fd00::1", "100.100.1.1"))
        assertEquals(HostScope.PUBLIC, scopeOf("8.8.8.8"))
        assertEquals(HostScope.PUBLIC, scopeOf("192.168.1.2", "2001:db8::1"))
        assertEquals(HostScope.PUBLIC, scopeOf("8.8.8.8", "192.168.1.2"))
    }

    @Test
    fun `a name that does not resolve is neither public nor private`() {
        val address = parse("nas.example").withScheme(Scheme.HTTP)
        assertEquals(HostScope.UNRESOLVED, address.findHostScope { throw UnknownHostException(it) })
        assertEquals(HostScope.UNRESOLVED, address.findHostScope { emptyList() })
    }

    @Test
    fun `names are looked up by the system by default`() {
        assertNotNull(TypedAddress.parseOrNull("localhost"))
        assertEquals(HostScope.PRIVATE, parse("localhost").withScheme(Scheme.HTTP).findHostScope())
    }
}
