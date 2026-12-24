package me.azraftaohid.miniclient.servers

import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.HostScope
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.TypedAddress
import me.azraftaohid.miniclient.protocol.ApprovedCertificate
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.protocol.ServerAccess
import me.azraftaohid.miniclient.protocol.ServerPage
import me.azraftaohid.miniclient.protocol.rejectedCertificate

/**
 * A new or changed address to check, with the user's answers so far.
 *
 * @property httpFallback tried if [address] uses HTTPS and the server presents no certificate. Null if the
 *   user typed the scheme (`A-3`).
 * @property approvedCertificate the certificate that the user approved for this host before, if any
 * @property isPublicHttpAccepted whether the user agreed to use this address without HTTPS (`OD-9`)
 */
data class ConnectionAttempt(
    val address: ServerAddress,
    val httpFallback: ServerAddress? = null,
    val user: String = "",
    val password: String = "",
    val approvedCertificate: ApprovedCertificate? = null,
    val isPublicHttpAccepted: Boolean = false,
) {
    /** Leaves out the user name and password (`INV-1`). */
    override fun toString(): String = "ConnectionAttempt($address)"

    companion object {
        /** A user name or password that is part of the address replaces [user] or [password]. */
        fun of(
            typed: TypedAddress,
            user: String = "",
            password: String = "",
            approvedCertificate: ApprovedCertificate? = null,
        ) = ConnectionAttempt(
            address = typed.withScheme(typed.scheme ?: Scheme.HTTPS),
            httpFallback = if (typed.scheme == null) typed.withScheme(Scheme.HTTP) else null,
            user = typed.user ?: user,
            password = typed.password ?: password,
            approvedCertificate = approvedCertificate,
        )
    }
}

/**
 * The outcome of [ServerConnector.connect]. A question holds the attempt to make next if the user agrees.
 * That attempt keeps everything found out so far, such as whether the server uses HTTPS.
 */
sealed interface ConnectionResult {
    /** The address is public and uses HTTP, so others could read the traffic (`OD-9`). */
    data class ConfirmPublicHttp(val address: ServerAddress, val ifAccepted: ConnectionAttempt) : ConnectionResult

    /** Shows the certificate in [problem], and says whether it is unknown, changed or for another host name. */
    data class ApproveCertificate(
        val problem: ServerError.CertificateProblem,
        val ifApproved: ConnectionAttempt,
    ) : ConnectionResult

    /** @property wasRefused whether the server refused the user name and password in [attempt] */
    data class EnterPassword(val wasRefused: Boolean, val attempt: ConnectionAttempt) : ConnectionResult {
        fun answer(user: String, password: String): ConnectionAttempt = attempt.copy(user = user, password = password)
    }

    data class Failed(val error: ServerError) : ConnectionResult
}

/**
 * An address that passed every check, ready to be saved.
 *
 * @property user as typed, even if the server did not ask for it. The same is true for [password].
 */
data class VerifiedServer(
    val address: ServerAddress,
    val user: String,
    val password: String,
    val approvedCertificate: ApprovedCertificate?,
    val content: ServerContent,
) : ConnectionResult {
    /** Leaves out the user name and password (`INV-1`). */
    override fun toString(): String = "VerifiedServer($address, $content)"
}

/** What an address leads to (Blueprint section 5.3). */
sealed interface ServerContent {
    data class Folder(val title: String) : ServerContent

    /**
     * @property name null if the server sent none that is usable
     * @property contentType the MIME type as the server sent it
     */
    data class SingleFile(val name: String?, val contentType: String?) : ServerContent

    /** The server shows its own web page instead of a folder. */
    data object Website : ServerContent
}

/**
 * Checks a new or changed address step by step (Blueprint section 3.5). It stops at the first step that
 * needs the user, and stores nothing. Every call begins with a request that has no password (`INV-5`).
 *
 * @param resolve returns every IP address of a host name
 */
class ServerConnector(
    private val clients: HttpClients,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) {
    suspend fun connect(attempt: ConnectionAttempt): ConnectionResult {
        val address = attempt.address
        if (address.scheme == Scheme.HTTP) {
            when (withContext(Dispatchers.IO) { address.findHostScope(resolve) }) {
                HostScope.UNRESOLVED -> return ConnectionResult.Failed(ServerError.UnknownHost(address.host))
                HostScope.PUBLIC -> if (!attempt.isPublicHttpAccepted) {
                    return ConnectionResult.ConfirmPublicHttp(address, attempt.copy(isPublicHttpAccepted = true))
                }
                HostScope.PRIVATE -> Unit
            }
        }

        val access = ServerAccess(address, approvedCertificate = attempt.approvedCertificate)
        val api = MiniserveApi(clients.separate(), access)
        val page = try {
            api.openAddress()
        } catch (e: ServerException) {
            if (attempt.httpFallback != null && !api.hasSeenCertificate) {
                return connect(attempt.copy(address = attempt.httpFallback, httpFallback = null))
            }
            // The scheme is settled. Blocking HTTPS from now on must not lead to HTTP.
            val settled = attempt.copy(httpFallback = null)
            val hasPassword = attempt.user.isNotEmpty() || attempt.password.isNotEmpty()
            return if (e.error == ServerError.PasswordRequired && hasPassword) {
                sendPassword(settled)
            } else {
                resultOf(e, settled)
            }
        }
        return verified(attempt, page)
    }

    private suspend fun sendPassword(attempt: ConnectionAttempt): ConnectionResult {
        val access = ServerAccess(attempt.address, attempt.user, attempt.password, attempt.approvedCertificate)
        val page = try {
            MiniserveApi(clients.separate(), access).openAddress()
        } catch (e: ServerException) {
            return resultOf(e, attempt)
        }
        return verified(attempt, page)
    }

    private suspend fun resultOf(failure: ServerException, attempt: ConnectionAttempt): ConnectionResult =
        when (val error = failure.error) {
            is ServerError.CertificateProblem -> ConnectionResult.ApproveCertificate(
                problem = error,
                ifApproved = attempt.copy(approvedCertificate = failure.rejectedCertificate),
            )
            // Starts again without the password. This happens once at most, because HTTPS never leads to HTTP.
            is ServerError.NowUsesHttps -> connect(attempt.copy(address = error.newAddress))
            ServerError.PasswordRequired -> ConnectionResult.EnterPassword(wasRefused = false, attempt)
            ServerError.WrongPassword -> ConnectionResult.EnterPassword(wasRefused = true, attempt)
            else -> ConnectionResult.Failed(error)
        }

    private fun verified(attempt: ConnectionAttempt, page: ServerPage) = VerifiedServer(
        address = attempt.address,
        user = attempt.user,
        password = attempt.password,
        approvedCertificate = attempt.approvedCertificate,
        content = when (page) {
            is ServerPage.Folder -> ServerContent.Folder(page.listing.title)
            is ServerPage.File -> ServerContent.SingleFile(page.info.name, page.info.contentType)
            is ServerPage.Website -> ServerContent.Website
        },
    )
}
