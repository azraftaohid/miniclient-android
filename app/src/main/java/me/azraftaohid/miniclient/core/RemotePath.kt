package me.azraftaohid.miniclient.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import kotlinx.serialization.Serializable

/**
 * A location inside a server, as a list of decoded names. The server's root has no segments.
 *
 * Every segment is exactly the name shown to the user (`INV-18`).
 *
 * @throws IllegalArgumentException if a segment is not a valid name, see [isValidName]
 */
@Serializable
data class RemotePath(val segments: List<String>) {
    init {
        segments.forEach { require(isValidName(it)) { "Not a valid file name: \"$it\"" } }
    }

    val isRoot: Boolean get() = segments.isEmpty()

    /** The name of the file or folder, or null for the root. */
    val name: String? get() = segments.lastOrNull()

    /** The folder that holds this item, or null for the root. */
    val parent: RemotePath? get() = if (isRoot) null else RemotePath(segments.dropLast(1))

    fun child(name: String): RemotePath = RemotePath(segments + name)

    /**
     * The path for a URL, without a slash at either end. Everything except the unreserved characters
     * of RFC 3986 is escaped, so the result is also safe as the value of a query parameter.
     */
    fun encode(): String = segments.joinToString("/", transform = ::percentEncode)

    companion object {
        val ROOT = RemotePath(emptyList())

        /**
         * Reads the path part of a URL, with or without a slash at either end. `+` stays a plus sign.
         *
         * @return null if a name is not valid, or its escapes are broken or not UTF-8
         */
        fun decodeOrNull(encoded: String): RemotePath? {
            if (encoded.isEmpty() || encoded == "/") return ROOT
            val names = encoded.removePrefix("/").removeSuffix("/").split('/').map { percentDecodeOrNull(it) ?: return null }
            return if (names.all(::isValidName)) RemotePath(names) else null
        }

        /**
         * Whether [name] can name one file or folder. Half of a surrogate pair is refused as well,
         * because it has no UTF-8 form and would reach the server as a different name.
         */
        fun isValidName(name: String): Boolean =
            name.isNotEmpty() && name != "." && name != ".." &&
                '/' !in name && '\u0000' !in name && utf8OrNull(name) != null
    }
}

/** An item on one of the saved servers. */
@Serializable
data class RemoteRef(val serverId: String, val path: RemotePath)

/**
 * The name miniserve gives to an upload when [name] is taken and duplicates are renamed (`B-25`).
 * It uses the first [number], counting from 1, whose name is free.
 */
fun renamedUploadName(name: String, number: Int): String {
    val dot = startOfExtension(name)
    return "${name.substring(0, dot)}-$number${name.substring(dot)}"
}

/** Whether miniserve could have given the name [candidate] to an upload of [name], with any number (`B-25`). */
fun isRenamedUploadName(candidate: String, name: String): Boolean {
    val dot = startOfExtension(name)
    val number = candidate.drop(dot + 1).dropLast(name.length - dot).toIntOrNull() ?: return false
    // This also refuses other ways to write the same number, such as 01.
    return number > 0 && candidate == renamedUploadName(name, number)
}

/** The end of [name] from its last dot on, or nothing if it has no extension. A name such as `.gitignore` has none. */
fun extensionOf(name: String): String = name.substring(startOfExtension(name))

/** The position of the last dot, or the end of the name. A dot at the start does not begin an extension. */
private fun startOfExtension(name: String): Int = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length

private const val HEX_DIGITS = "0123456789ABCDEF"

private fun percentEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val char = byte.toInt().toChar()
        if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") {
            append(char)
        } else {
            val value = byte.toInt() and 0xFF
            append('%').append(HEX_DIGITS[value shr 4]).append(HEX_DIGITS[value and 0xF])
        }
    }
}

/** Returns null if an escape is incomplete, or the result is not UTF-8. */
internal fun percentDecodeOrNull(text: String): String? {
    val source = utf8OrNull(text) ?: return null
    val decoded = ByteArrayOutputStream(source.size)
    var index = 0
    while (index < source.size) {
        if (source[index] == '%'.code.toByte()) {
            val high = hexValue(source, index + 1) ?: return null
            val low = hexValue(source, index + 2) ?: return null
            decoded.write(high * 16 + low)
            index += 3
        } else {
            decoded.write(source[index].toInt())
            index++
        }
    }
    return decodeUtf8OrNull(ByteBuffer.wrap(decoded.toByteArray()))
}

private fun hexValue(bytes: ByteArray, index: Int): Int? =
    bytes.getOrNull(index)?.let { HEX_DIGITS.indexOf(it.toInt().toChar(), ignoreCase = true) }?.takeIf { it >= 0 }

private fun utf8OrNull(text: String): ByteArray? = try {
    text.encodeToByteArray(throwOnInvalidSequence = true)
} catch (_: CharacterCodingException) {
    null
}
