package me.azraftaohid.miniclient.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.Serializable

/**
 * The text of a file, with what is needed to write it back without changing anything else (`INV-10`).
 *
 * To save an edit, use `document.copy(text = edited).encode()`.
 *
 * @property text the content without its byte order mark. If [usesCrLf], its lines end in `\n`.
 *   Otherwise the line endings are exactly those of the file, even if they are mixed.
 * @property hasByteOrderMark whether the file starts with a UTF-8 byte order mark
 * @property usesCrLf whether every line of the file ends in `\r\n`
 */
@Serializable
data class TextDocument(
    val text: String,
    val hasByteOrderMark: Boolean = false,
    val usesCrLf: Boolean = false,
) {
    fun encode(): ByteArray {
        // Pasted text can contain \r\n, which must not become \r\r\n.
        val content = if (usesCrLf) text.replace("\r\n", "\n").replace("\n", "\r\n") else text
        val bytes = content.encodeToByteArray()
        return if (hasByteOrderMark) BYTE_ORDER_MARK + bytes else bytes
    }

    companion object {
        private val BYTE_ORDER_MARK = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        /** Returns null if the file cannot be edited: it is not UTF-8, or it contains NUL (`A-6`). */
        fun decodeOrNull(bytes: ByteArray): TextDocument? {
            val hasMark = bytes.size >= BYTE_ORDER_MARK.size &&
                BYTE_ORDER_MARK.indices.all { bytes[it] == BYTE_ORDER_MARK[it] }
            val start = if (hasMark) BYTE_ORDER_MARK.size else 0
            val content = decodeUtf8OrNull(ByteBuffer.wrap(bytes, start, bytes.size - start)) ?: return null
            if ('\u0000' in content) return null

            val usesCrLf = usesOnlyCrLf(content)
            val text = if (usesCrLf) content.replace("\r\n", "\n") else content
            val document = TextDocument(text, hasMark, usesCrLf)
            // The phone has a different UTF-8 decoder than the JVM tests, so the promise is checked here too.
            return document.takeIf { it.encode().contentEquals(bytes) }
        }

        /** Whether there are line endings, and no `\r` or `\n` stands alone. */
        private fun usesOnlyCrLf(content: String): Boolean =
            '\n' in content && content.indices.all { index ->
                when (content[index]) {
                    '\r' -> content.getOrNull(index + 1) == '\n'
                    '\n' -> content.getOrNull(index - 1) == '\r'
                    else -> true
                }
            }
    }
}

/** Decodes strict UTF-8. Returns null instead of replacing invalid bytes. */
internal fun decodeUtf8OrNull(bytes: ByteBuffer): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(bytes)
        .toString()
} catch (_: CharacterCodingException) {
    null
}
