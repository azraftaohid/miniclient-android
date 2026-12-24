package me.azraftaohid.miniclient.protocol

import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import me.azraftaohid.miniclient.core.CertificateDetails
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException

/**
 * One exact certificate that the user approved for one server (`M-7`). A renewed certificate is another
 * one, even if it has the same name and key.
 *
 * @param encoded the certificate in DER form
 * @throws CertificateException if this is not a certificate
 */
@Serializable(with = ApprovedCertificateSerializer::class)
class ApprovedCertificate(encoded: ByteArray) {
    private val certificate = CertificateFactory.getInstance("X.509")
        .generateCertificate(encoded.inputStream()) as X509Certificate

    /** The certificate in DER form. */
    val encoded: ByteArray get() = certificate.encoded

    val details: CertificateDetails get() = certificate.details()

    fun matches(other: X509Certificate): Boolean = encoded.contentEquals(other.encoded)

    override fun equals(other: Any?): Boolean = other is ApprovedCertificate && matches(other.certificate)

    override fun hashCode(): Int = encoded.contentHashCode()

    override fun toString(): String = "ApprovedCertificate(${details.sha256})"
}

/** Writes the certificate as Base64 text. */
internal object ApprovedCertificateSerializer : KSerializer<ApprovedCertificate> {
    override val descriptor =
        PrimitiveSerialDescriptor("me.azraftaohid.miniclient.protocol.ApprovedCertificate", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ApprovedCertificate) =
        encoder.encodeString(Base64.getEncoder().encodeToString(value.encoded))

    override fun deserialize(decoder: Decoder): ApprovedCertificate = try {
        ApprovedCertificate(Base64.getDecoder().decode(decoder.decodeString()))
    } catch (e: CertificateException) {
        throw SerializationException("Not a certificate", e)
    }
}

/** The certificate that made a request fail, or null if the request failed for another reason. */
val ServerException.rejectedCertificate: ApprovedCertificate?
    get() = findRejectedCertificate()?.let { ApprovedCertificate(it.certificate.encoded) }

/** Carries a refused certificate through the TLS library, which keeps it as the cause of its own exception. */
internal class RejectedCertificateException(
    val certificate: X509Certificate,
    val error: ServerError.CertificateProblem,
    cause: Throwable? = null,
) : CertificateException(error.message, cause)

/**
 * If a host has several IP addresses, OkHttp throws the failure of the first one, and adds the others as
 * suppressed exceptions. A certificate from any of them matters more than an address that does not answer.
 */
internal fun Throwable.findRejectedCertificate(): RejectedCertificateException? =
    // The depth is limited in case the exceptions refer to each other.
    generateSequence(this) { it.cause }.take(MAX_CAUSES)
        .flatMap { failure -> sequenceOf(failure) + failure.suppressed.asSequence().flatMap(::causes) }
        .firstNotNullOfOrNull { it as? RejectedCertificateException }

private fun causes(failure: Throwable) = generateSequence(failure) { it.cause }.take(MAX_CAUSES)

private const val MAX_CAUSES = 10

/**
 * Decides which certificates one client accepts (`INV-4`): those that the system trusts for the requested
 * host name, and the approved one, but only from [host]. It never accepts anything else.
 *
 * It needs the host name while it checks the certificate, so it is an [X509ExtendedTrustManager]. Without
 * a host name, only the system's rules apply.
 *
 * Lint warns about every trust manager that is not Android's own. Accepting one approved certificate needs
 * one (`M-7`), and this one leaves every other certificate to the system. The owner agreed to this exception.
 */
@Suppress("CustomX509TrustManager")
internal class ServerTrust(
    private val host: String,
    private val approved: ApprovedCertificate?,
    private val system: X509TrustManager,
    private val systemVerifier: HostnameVerifier,
) : X509ExtendedTrustManager(), HostnameVerifier {

    /** Set as soon as a certificate arrives, before anything can refuse it. */
    @Volatile
    var hasSeenCertificate = false
        private set

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        check(chain, (socket as? SSLSocket)?.handshakeSession?.peerHost) {
            if (system is X509ExtendedTrustManager) {
                system.checkServerTrusted(chain, authType, socket)
            } else {
                system.checkServerTrusted(chain, authType)
            }
        }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        check(chain, engine.handshakeSession?.peerHost) {
            if (system is X509ExtendedTrustManager) {
                system.checkServerTrusted(chain, authType, engine)
            } else {
                system.checkServerTrusted(chain, authType)
            }
        }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        check(chain, null) { system.checkServerTrusted(chain, authType) }

    private fun check(chain: Array<X509Certificate>, peerHost: String?, checkWithSystem: () -> Unit) {
        hasSeenCertificate = true
        val certificate = chain.first()
        if (isApproved(certificate, peerHost)) return
        try {
            checkWithSystem()
        } catch (e: CertificateException) {
            val error = if (approved != null && peerHost == host) {
                ServerError.ChangedCertificate(certificate.details())
            } else {
                ServerError.UntrustedCertificate(certificate.details())
            }
            throw RejectedCertificateException(certificate, error, e)
        }
    }

    /**
     * Checks the host name after [checkServerTrusted] has accepted the certificate.
     *
     * @throws SSLPeerUnverifiedException instead of returning false, as OkHttp does itself in that case.
     *   This one holds the certificate, so that the user can approve it.
     */
    override fun verify(hostname: String, session: SSLSession): Boolean {
        val certificate = session.peerCertificates.first() as X509Certificate
        if (isApproved(certificate, hostname) || systemVerifier.verify(hostname, session)) return true
        // If the user approved another certificate before, the change is the more important warning.
        val error = if (approved != null && hostname == host) {
            ServerError.ChangedCertificate(certificate.details())
        } else {
            ServerError.WrongHostCertificate(hostname, certificate.details())
        }
        throw SSLPeerUnverifiedException(error.message)
            .apply { initCause(RejectedCertificateException(certificate, error)) }
    }

    private fun isApproved(certificate: X509Certificate, peerHost: String?) =
        peerHost == host && approved != null && approved.matches(certificate)

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers

    // Only servers check clients. The app is never a server.

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        system.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        system.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        system.checkClientTrusted(chain, authType)
}

/** The certificate check of the system, with the certificate authorities that it trusts. */
internal fun platformTrustManager(): X509TrustManager {
    val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    factory.init(null as KeyStore?)
    return factory.trustManagers.filterIsInstance<X509TrustManager>().single()
}

private fun X509Certificate.details() = CertificateDetails(
    name = subjectX500Principal.attribute("CN") ?: firstHostName() ?: subjectX500Principal.name,
    issuer = issuerX500Principal.let { it.attribute("O") ?: it.attribute("CN") ?: it.name },
    sha256 = MessageDigest.getInstance("SHA-256").digest(encoded).joinToString(":") { "%02X".format(it) },
    validFrom = notBefore.toInstant(),
    validUntil = notAfter.toInstant(),
)

/** Certificates without a common name are identified by their host names only. */
private fun X509Certificate.firstHostName(): String? = try {
    // Each entry is a type and a value. The value is text for host names and IP addresses.
    subjectAlternativeNames?.firstNotNullOfOrNull { it.getOrNull(1) as? String }
} catch (_: CertificateException) {
    null
}

/** Reads one attribute of a name such as `CN=example.org,O=Example\, Inc.`. */
private fun X500Principal.attribute(type: String): String? =
    Regex("""(?:^|[,+])$type=((?:\\.|[^\\,+])+)""").find(getName(X500Principal.RFC2253))
        ?.groupValues?.get(1)
        ?.replace(Regex("""\\(.)"""), "$1")
