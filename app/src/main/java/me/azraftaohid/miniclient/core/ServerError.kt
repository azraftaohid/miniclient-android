package me.azraftaohid.miniclient.core

import java.io.IOException
import java.time.Instant

/**
 * Every failure of a server or connection that a screen can show.
 *
 * Screens show [message], and use the type to offer a matching action, such as "Update" or "Open in browser".
 */
sealed interface ServerError {
    val message: String

    // Reaching the server

    data class UnknownHost(val host: String) : ServerError {
        override val message get() = "Cannot find the server \"$host\". Check the address and your connection."
    }

    /** Refused, no route, or no answer in time. */
    data class Unreachable(val host: String) : ServerError {
        override val message get() = "Cannot reach the server \"$host\". Check that it is running and that you are on the right network."
    }

    data object ConnectionLost : ServerError {
        override val message get() = "The connection to the server was lost."
    }

    // HTTPS

    /** The user can solve these by approving [certificate] for this server (`M-7`). */
    sealed interface CertificateProblem : ServerError {
        val certificate: CertificateDetails
    }

    /** Android does not trust the certificate, and the user has not approved it. */
    data class UntrustedCertificate(override val certificate: CertificateDetails) : CertificateProblem {
        override val message get() = "The server's certificate is not trusted by this phone."
    }

    /** The certificate is neither trusted for this host nor the one the user approved for this server. */
    data class ChangedCertificate(override val certificate: CertificateDetails) : CertificateProblem {
        override val message get() = "The server's certificate has changed since you approved it."
    }

    /** Android trusts the certificate, but not for this host name. */
    data class WrongHostCertificate(
        val host: String,
        override val certificate: CertificateDetails,
    ) : CertificateProblem {
        override val message get() = "The server's certificate is for another host name, not for \"$host\"."
    }

    /** HTTPS failed for a reason other than the certificate. */
    data object SecureConnectionFailed : ServerError {
        override val message get() = "Cannot make a secure connection. The server may not support HTTPS."
    }

    // Redirects

    /** A saved `http://` server redirects to HTTPS on the same host. The password was not sent there. */
    data class NowUsesHttps(val newAddress: ServerAddress) : ServerError {
        override val message get() = "This server now uses HTTPS."
    }

    data class RedirectsElsewhere(val location: String) : ServerError {
        override val message get() = "This address redirects to $location."
    }

    /** Never followed (`INV-3`). */
    data object RedirectsToHttp : ServerError {
        override val message get() = "The server redirects from HTTPS to HTTP, which is not secure. The app did not follow it."
    }

    data object TooManyRedirects : ServerError {
        override val message get() = "The server redirects too many times."
    }

    // Answers

    data object PasswordRequired : ServerError {
        override val message get() = "This server needs a user name and password."
    }

    data object WrongPassword : ServerError {
        override val message get() = "The user name or password is wrong."
    }

    /** `404`, which miniserve also answers for every folder when listing is off. */
    data object NotFound : ServerError {
        override val message
            get() = "Not found on the server. It may have been moved or deleted, or folder listing may be turned off. " +
                "If the server uses a random route, its address changes each time it starts."
    }

    /**
     * Any other error status.
     *
     * @property detail the server's own explanation as plain text, or null if it gave none
     */
    data class Http(val status: Int, val detail: String?) : ServerError {
        override val message
            get() = if (detail.isNullOrBlank()) "The server answered with error $status." else "$detail (error $status)"
    }

    /** The address answers, but not with a miniserve page. */
    data object NotMiniserve : ServerError {
        override val message
            get() = "This address answers, but not with a miniserve page. It may be another website or a login page."
    }

    /** The answer has no `Content-Disposition` header, so it is a web page and not the file (`INV-19`). */
    data object NotAFile : ServerError {
        override val message get() = "The server sent a web page instead of the file."
    }

    /** The file has bytes that no text has, so it is not shown as text (`A-6`). */
    data object NotText : ServerError {
        override val message get() = "This file is not text, so it cannot be shown here."
    }

    /** The server sent something else for an image in a document. */
    data object NotAnImage : ServerError {
        override val message get() = "This is not an image."
    }

    data class TooLarge(val limitBytes: Long) : ServerError {
        override val message get() = "This is larger than the limit of ${FileTypes.formatBytes(limitBytes)}."
    }

    // Changes

    data object UploadsNotAllowed : ServerError {
        override val message get() = "The server does not accept changes in this folder."
    }

    /** An item with this name exists, and the server or the app refuses to replace it. */
    data class NameTaken(val name: String) : ServerError {
        override val message get() = "\"$name\" already exists in this folder."
    }

    /** The server runs with `--on-duplicate-files error`. The app never deletes a file to upload another one. */
    data class ReplaceRefused(val name: String) : ServerError {
        override val message
            get() = "The server does not allow replacing files, so \"$name\" was not changed. Upload it under another name instead."
    }

    /** Only ordinary files are replaced by an upload (`B-17`). */
    data class NotReplaceable(val name: String) : ServerError {
        override val message
            get() = "\"$name\" is a folder or a link, so it was not replaced. Upload the file under another name instead."
    }

    /** miniserve would refuse the name, or store it as a different one. */
    data class InvalidName(val name: String) : ServerError {
        override val message get() = "The name \"$name\" cannot be used on this server."
    }

    data object CannotStore : ServerError {
        override val message get() = "This cannot be stored on the phone. There may not be enough free space."
    }

    /**
     * Android did not create or keep the file in its Downloads folder (`XFER-01`).
     *
     * @property reason Android's own explanation, or null if it gave none
     */
    data class DownloadRefused(val reason: String?) : ServerError {
        override val message
            get() = "Android did not store the file in the Downloads folder" + if (reason.isNullOrBlank()) "." else ": $reason"
    }

    /** The server ends a failed archive like a complete one, so only its content shows the failure (`B-11`). */
    data object BrokenArchive : ServerError {
        override val message
            get() = "The server could not finish the archive. The folder may contain a broken link or a file that the server cannot read."
    }

    data object UnreadableUpload : ServerError {
        override val message get() = "The file on this phone cannot be read. It may have been changed or deleted."
    }

    /** A change got no receipt, and may or may not have happened (`B-2`, `INV-14`). */
    data object NotConfirmed : ServerError {
        override val message get() = "The server did not confirm the change."
    }
}

/** Carries a [ServerError] to the code that shows it. It is an [IOException], so that OkHttp passes it on. */
class ServerException(val error: ServerError, cause: Throwable? = null) : IOException(error.message, cause)

/**
 * What the user compares before approving or importing a certificate.
 *
 * @property name whom the certificate was issued to
 * @property issuer who issued it. A self-signed certificate names itself.
 * @property sha256 the fingerprint, as pairs of hex digits
 * @property isCertificateAuthority whether the X.509 basicConstraints extension marks this as a CA
 */
data class CertificateDetails(
    val name: String,
    val issuer: String,
    val sha256: String,
    val validFrom: Instant,
    val validUntil: Instant,
    val isCertificateAuthority: Boolean = false,
)
