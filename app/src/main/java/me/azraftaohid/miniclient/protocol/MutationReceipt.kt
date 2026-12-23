package me.azraftaohid.miniclient.protocol

import java.security.SecureRandom
import okhttp3.HttpUrl
import okhttp3.Response

/** Whether miniserve itself said that it carried out a change (`INV-14`). */
enum class ChangeResult {
    CONFIRMED,

    /** The change may or may not have happened. Read the file or folder to find out. */
    UNCONFIRMED,
}

/**
 * Recognizes miniserve's answer to one change.
 *
 * miniserve answers `303` and repeats the `Referer` it received (`B-2`). A login page or proxy cannot
 * know this random address, so its redirects and pages are never taken for success (`PROT-03`).
 */
internal class MutationReceipt(serverUrl: HttpUrl) {
    /** Send this as the `Referer`. It leads nowhere, and holds no path or name. */
    val referer: String = serverUrl.newBuilder()
        .encodedPath("/")
        .query(null)
        .addQueryParameter("receipt", randomToken())
        .build()
        .toString()

    fun check(response: Response): ChangeResult =
        if (response.code == 303 && response.header("Location") == referer) {
            ChangeResult.CONFIRMED
        } else {
            ChangeResult.UNCONFIRMED
        }

    private companion object {
        val random = SecureRandom()

        fun randomToken(): String = ByteArray(16).also(random::nextBytes).toHex()
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
