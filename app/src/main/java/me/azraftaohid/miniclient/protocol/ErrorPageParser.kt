package me.azraftaohid.miniclient.protocol

import java.util.Locale
import org.jsoup.Jsoup

internal object ErrorPageParser {
    private const val MAX_LENGTH = 500

    /** The server's explanation as plain text, or null if the page has none that miniserve wrote (`B-5`). */
    fun parse(body: String, contentType: String?): String? {
        val message = when (contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
            "text/plain" -> body
            "text/html" -> messageFromPage(body)
            else -> null
        }
        return message?.trim()?.take(MAX_LENGTH)?.ifEmpty { null }
    }

    private fun messageFromPage(html: String): String? {
        val error = Jsoup.parse(html).selectFirst("div.error") ?: return null
        return error.children()
            .filter { it.normalName() == "p" && !it.hasClass("footer") }
            // The first line repeats the status, such as "404 Not Found".
            .drop(1)
            .map { it.wholeText().trim() }
            .filter(String::isNotEmpty)
            .joinToString("\n")
    }
}
