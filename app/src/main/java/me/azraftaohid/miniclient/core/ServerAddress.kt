package me.azraftaohid.miniclient.core

import java.net.IDN
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import kotlinx.serialization.Serializable

enum class Scheme(val value: String, val defaultPort: Int) {
    HTTP("http", 80),
    HTTPS("https", 443),
}

/**
 * The address of a server. It has no place for a user name or password (`N-8`).
 *
 * @property host in lower case. International names are in their ASCII form, and IPv6 addresses are
 *   shortened and have no brackets.
 * @property path the part after the host, which can be a route prefix, a folder or both
 */
@Serializable
data class ServerAddress(
    val scheme: Scheme,
    val host: String,
    val port: Int,
    val path: RemotePath = RemotePath.ROOT,
) {
    val url: String
        get() = buildString {
            append(scheme.value).append("://")
            if (':' in host) append('[').append(host).append(']') else append(host)
            if (port != scheme.defaultPort) append(':').append(port)
            append('/').append(path.encode())
        }

    /**
     * Whether the host is public (`A-1`). Looks up host names, so it must not run on the main thread.
     *
     * @param resolve returns every address of a name, or throws [UnknownHostException]
     */
    fun findHostScope(
        resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    ): HostScope {
        val literal = parseIpv4(host) ?: parseIpv6(host)
        if (literal != null) return if (isPrivate(literal)) HostScope.PRIVATE else HostScope.PUBLIC

        val addresses = try {
            resolve(host)
        } catch (_: UnknownHostException) {
            emptyList()
        }
        return when {
            addresses.isEmpty() -> HostScope.UNRESOLVED
            addresses.all { isPrivate(it.address) } -> HostScope.PRIVATE
            else -> HostScope.PUBLIC
        }
    }

    override fun toString(): String = url
}

enum class HostScope {
    /** Every address is loopback, private, link-local, unique-local or in `100.64.0.0/10`. */
    PRIVATE,
    PUBLIC,

    /** The name does not resolve, so the server is unreachable. */
    UNRESOLVED,
}

/**
 * What the user typed as an address, taken apart. It is not serializable on purpose, because it can
 * hold a password.
 *
 * @property scheme null if the user did not type one (`A-3`)
 * @property port null if the user did not type one
 * @property user the user name from `user:password@host`, or null
 * @property password the password from `user:password@host`, or null
 * @property text what the user typed, without the user name and password
 */
class TypedAddress private constructor(
    val scheme: Scheme?,
    val host: String,
    val port: Int?,
    val path: RemotePath,
    val user: String?,
    val password: String?,
    val text: String,
) {
    fun withScheme(scheme: Scheme): ServerAddress =
        ServerAddress(scheme, host, port ?: scheme.defaultPort, path)

    /** Leaves out the user name and password (`INV-1`). */
    override fun toString(): String = "TypedAddress(scheme=$scheme, host=$host, port=$port, path=${path.encode()})"

    companion object {
        private val schemePrefix = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://")

        /**
         * Reads an address such as `192.168.1.10:8080`, `https://user:password@example.org/files` or
         * `http://[fd00::1]:8080`. A query or fragment is dropped, so addresses copied from a browser work.
         *
         * @return null if this is not the address of an HTTP server
         */
        fun parseOrNull(input: String): TypedAddress? {
            val trimmed = input.trim()
            val prefix = schemePrefix.find(trimmed)
            val scheme = prefix?.let { match ->
                Scheme.entries.find { it.value.equals(match.groupValues[1], ignoreCase = true) } ?: return null
            }

            val location = trimmed.substring(prefix?.value?.length ?: 0).substringBefore('#').substringBefore('?')
            val authority = location.substringBefore('/')
            val path = RemotePath.decodeOrNull(location.substring(authority.length).replace(Regex("/+"), "/"))
                ?: return null

            // A password can contain an unescaped @, but a host cannot.
            val credentials = authority.substringBeforeLast('@', "")
            val hostAndPort = authority.substringAfterLast('@')
            val hostEnd = if (hostAndPort.startsWith('[')) hostAndPort.indexOf(']') + 1 else hostAndPort.indexOf(':')
            val typedHost = if (hostEnd < 0) hostAndPort else hostAndPort.substring(0, hostEnd)
            val typedPort = hostAndPort.substring(typedHost.length)

            return TypedAddress(
                scheme = scheme,
                host = normalizeHost(typedHost) ?: return null,
                port = if (typedPort.isEmpty()) null else parsePort(typedPort) ?: return null,
                path = path,
                user = credentials.takeIf { it.isNotEmpty() }?.substringBefore(':')?.let(::decodeCredential),
                password = credentials.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let(::decodeCredential),
                text = prefix?.value.orEmpty() + hostAndPort + location.substring(authority.length),
            )
        }

        // Someone who types a password with a % in it rarely escapes it.
        private fun decodeCredential(typed: String): String = percentDecodeOrNull(typed) ?: typed

        private fun parsePort(typed: String): Int? {
            val digits = typed.removePrefix(":")
            if (digits == typed || digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
            return digits.toIntOrNull()?.takeIf { it in 1..65535 }
        }
    }
}

private const val MAX_HOST_LENGTH = 253
private val hostLabel = Regex("[a-z0-9_-]+")
private val numericLabel = Regex("[0-9]+|0x[0-9a-f]*")

private fun normalizeHost(typed: String): String? {
    if (typed.startsWith('[')) {
        return parseIpv6(typed.removeSurrounding("[", "]"))?.let(::formatIpv6)
    }
    val ascii = try {
        IDN.toASCII(typed)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val host = ascii.lowercase(Locale.ROOT).removeSuffix(".")
    val labels = host.split('.')
    if (host.length > MAX_HOST_LENGTH || !labels.all(hostLabel::matches)) return null
    // Names never end in a number. Some systems read 127.1 or 0x7f000001 as an IPv4 address, so refuse
    // everything but the usual form.
    if (numericLabel.matches(labels.last()) && parseIpv4(host) == null) return null
    return host
}

private fun parseIpv4(text: String): ByteArray? {
    val parts = text.split('.')
    if (parts.size != 4) return null
    val bytes = parts.map { part ->
        if (part.length !in 1..3 || !part.all { it in '0'..'9' }) return null
        // Some systems read a leading zero as octal.
        if (part.length > 1 && part[0] == '0') return null
        part.toInt().takeIf { it <= 255 }?.toByte() ?: return null
    }
    return bytes.toByteArray()
}

private const val IPV6_GROUPS = 8

/** Reads an IPv6 address without brackets. Addresses with a zone, such as `fe80::1%wlan0`, are not supported. */
private fun parseIpv6(text: String): ByteArray? {
    val halves = text.split("::")
    if (halves.size > 2) return null
    val isShortened = halves.size == 2
    val head = parseIpv6Groups(halves[0], mayEndInIpv4 = !isShortened) ?: return null
    val tail = if (isShortened) parseIpv6Groups(halves[1], mayEndInIpv4 = true) ?: return null else emptyList()
    val missing = IPV6_GROUPS - head.size - tail.size
    if (if (isShortened) missing < 1 else missing != 0) return null
    val groups = head + List(missing) { 0 } + tail
    return groups.flatMap { listOf((it shr 8).toByte(), it.toByte()) }.toByteArray()
}

private fun parseIpv6Groups(text: String, mayEndInIpv4: Boolean): List<Int>? {
    if (text.isEmpty()) return emptyList()
    val parts = text.split(':')
    return parts.flatMapIndexed { index, part ->
        if (mayEndInIpv4 && index == parts.lastIndex && '.' in part) {
            val bytes = parseIpv4(part) ?: return null
            listOf(group(bytes, 0), group(bytes, 1))
        } else {
            if (part.length !in 1..4 || !part.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            listOf(part.toInt(16))
        }
    }
}

private fun group(bytes: ByteArray, index: Int): Int =
    (bytes[index * 2].toInt() and 0xFF shl 8) or (bytes[index * 2 + 1].toInt() and 0xFF)

/** Writes the one recommended form (RFC 5952), so that equal addresses are equal strings. */
private fun formatIpv6(bytes: ByteArray): String {
    val groups = List(IPV6_GROUPS) { group(bytes, it) }
    var zerosStart = 0
    var zerosLength = 0
    for (start in groups.indices) {
        val length = groups.drop(start).takeWhile { it == 0 }.size
        if (length > zerosLength) {
            zerosStart = start
            zerosLength = length
        }
    }
    fun format(part: List<Int>) = part.joinToString(":") { it.toString(16) }
    if (zerosLength < 2) return format(groups)
    return format(groups.take(zerosStart)) + "::" + format(groups.drop(zerosStart + zerosLength))
}

/** The private ranges in `A-1`. [address] has 4 or 16 bytes. */
private fun isPrivate(address: ByteArray): Boolean {
    val bytes = address.map { it.toInt() and 0xFF }
    if (bytes.size == 4) return isPrivateIpv4(bytes)

    val leadingZeros = bytes.takeWhile { it == 0 }.size
    return when {
        // An IPv4 address written as IPv6: ::ffff:a.b.c.d
        leadingZeros == 10 && bytes[10] == 0xFF && bytes[11] == 0xFF -> isPrivateIpv4(bytes.drop(12))
        leadingZeros == 15 && bytes[15] == 1 -> true // ::1
        bytes[0] == 0xFE && bytes[1] in 0x80..0xBF -> true // fe80::/10
        else -> bytes[0] in 0xFC..0xFD // fc00::/7
    }
}

private fun isPrivateIpv4(bytes: List<Int>): Boolean {
    val (first, second) = bytes
    return when (first) {
        10, 127 -> true
        100 -> second in 64..127 // 100.64.0.0/10, used by VPNs such as Tailscale
        169 -> second == 254
        172 -> second in 16..31
        192 -> second == 168
        else -> false
    }
}
