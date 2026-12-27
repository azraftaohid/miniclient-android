package me.azraftaohid.miniclient.protocol

import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.Date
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

    val isCertificateAuthority: Boolean get() = certificate.basicConstraints >= 0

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

/**
 * One X.509 certificate authority (`basicConstraints >= 0`) imported by the user for saved servers (`OD-10`, `INV-4`).
 *
 * @param encoded the CA certificate in DER form
 * @throws CertificateException if this is not a valid X.509 CA certificate
 */
@Serializable(with = CertificateAuthoritySerializer::class)
class CertificateAuthority internal constructor(internal val certificate: X509Certificate) {
    constructor(encoded: ByteArray) : this(parseCaDer(encoded))

    /** The certificate in DER form. */
    val encoded: ByteArray get() = certificate.encoded

    val details: CertificateDetails get() = certificate.details()

    val isCertificateAuthority: Boolean get() = certificate.basicConstraints >= 0

    override fun equals(other: Any?): Boolean =
        other is CertificateAuthority && encoded.contentEquals(other.encoded)

    override fun hashCode(): Int = encoded.contentHashCode()

    override fun toString(): String = "CertificateAuthority(${details.sha256})"

    enum class ParseError {
        EMPTY,
        TOO_LARGE,
        PRIVATE_KEY,
        INVALID,
        NOT_A_CA,
    }

    class ParseException(
        val reason: ParseError,
        message: String,
        cause: Throwable? = null,
    ) : CertificateException(message, cause)

    companion object {
        /** Maximum byte size accepted when importing a DER certificate or PEM bundle (64 KiB). */
        const val MAX_IMPORT_BYTES = 64 * 1024

        /**
         * Parses one DER certificate or a single- or multi-certificate PEM bundle into CA certificates.
         *
         * Rejects empty or oversized input, private keys, invalid data, and non-CA certificates
         * (`basicConstraints < 0`).
         *
         * @throws ParseException describing why the input was rejected
         */
        fun parse(bytes: ByteArray): List<CertificateAuthority> = parseCaBundle(bytes)
    }
}

/** Writes the CA certificate as Base64 DER text. */
internal object CertificateAuthoritySerializer : KSerializer<CertificateAuthority> {
    override val descriptor =
        PrimitiveSerialDescriptor("me.azraftaohid.miniclient.protocol.CertificateAuthority", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: CertificateAuthority) =
        encoder.encodeString(Base64.getEncoder().encodeToString(value.encoded))

    override fun deserialize(decoder: Decoder): CertificateAuthority = try {
        CertificateAuthority(Base64.getDecoder().decode(decoder.decodeString()))
    } catch (e: CertificateException) {
        throw SerializationException("Not a CA certificate", e)
    } catch (e: IllegalArgumentException) {
        throw SerializationException("Not Base64", e)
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
 * Decides which certificates one saved-server client accepts (`INV-4`): those validated by the system CAs or
 * additional CAs (imported CAs + Android User CAs when enabled) for the requested host name, or the exact approved
 * certificate from [host] as a fallback. It never accepts anything else.
 *
 * It needs the host name while it checks the certificate, so it is an [X509ExtendedTrustManager]. Without
 * a host name, only CA trust rules apply.
 *
 * Lint warns about every trust manager that is not Android's own. Supporting custom/user CAs and per-server
 * approval needs one (`M-7`), and this one delegates CA chain checks to standard PKIX trust managers.
 */
@Suppress("CustomX509TrustManager")
internal class ServerTrust(
    private val host: String,
    private val approved: ApprovedCertificate?,
    private val system: X509TrustManager,
    private val additional: () -> X509TrustManager?,
    private val currentAdditional: () -> X509TrustManager? = additional,
    private val systemVerifier: HostnameVerifier,
) : X509ExtendedTrustManager(), HostnameVerifier {

    /** Set as soon as a certificate arrives, before anything can refuse it. */
    @Volatile
    var hasSeenCertificate = false
        private set

    /** Whether the last completed TLS verification had to rely on [approved] instead of CA + hostname trust. */
    @Volatile
    var usedApprovedCertificate = false
        private set

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        check(chain, (socket as? SSLSocket)?.handshakeSession?.peerHost, authType, socket = socket, engine = null)

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        check(chain, engine.handshakeSession?.peerHost, authType, socket = null, engine = engine)

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        check(chain, null, authType, socket = null, engine = null)

    private fun check(
        chain: Array<X509Certificate>,
        peerHost: String?,
        authType: String,
        socket: Socket?,
        engine: SSLEngine?,
    ) {
        hasSeenCertificate = true
        usedApprovedCertificate = false
        val certificate = chain.first()

        val systemFailure = try {
            system.checkChain(chain, authType, socket, engine)
            return
        } catch (e: CertificateException) {
            e
        }

        val additionalManager = additional()
        if (additionalManager != null) {
            try {
                additionalManager.checkChain(chain, authType, socket, engine)
                return
            } catch (_: CertificateException) {
                // Fall through to exact TOFU check or rejection.
            }
        }

        if (isApproved(certificate, peerHost)) {
            usedApprovedCertificate = true
            return
        }

        val error = if (approved != null && peerHost == host) {
            ServerError.ChangedCertificate(certificate.details())
        } else {
            ServerError.UntrustedCertificate(certificate.details())
        }
        throw RejectedCertificateException(certificate, error, systemFailure)
    }

    /**
     * Checks the host name after [checkServerTrusted] has accepted the certificate.
     *
     * Only exact TOFU approval skips hostname verification; any certificate trusted via system CA, Android User CA,
     * or imported custom CA must pass [systemVerifier].
     *
     * @throws SSLPeerUnverifiedException instead of returning false, as OkHttp does itself in that case.
     *   This one holds the certificate, so that the user can approve it.
     */
    override fun verify(hostname: String, session: SSLSession): Boolean {
        val certificate = session.peerCertificates.first() as X509Certificate
        if (systemVerifier.verify(hostname, session)) return true
        if (isApproved(certificate, hostname)) {
            usedApprovedCertificate = true
            return true
        }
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

    override fun getAcceptedIssuers(): Array<X509Certificate> =
        currentAdditional()?.let { system.acceptedIssuers + it.acceptedIssuers } ?: system.acceptedIssuers

    // Only servers check clients. The app is never a server.

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        system.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        system.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        system.checkClientTrusted(chain, authType)
}

private fun X509TrustManager.checkChain(
    chain: Array<X509Certificate>,
    authType: String,
    socket: Socket?,
    engine: SSLEngine?,
) {
    if (this is X509ExtendedTrustManager) {
        when {
            socket != null -> checkServerTrusted(chain, authType, socket)
            engine != null -> checkServerTrusted(chain, authType, engine)
            else -> checkServerTrusted(chain, authType)
        }
    } else {
        checkServerTrusted(chain, authType)
    }
}

/** The certificate check of the system, with the certificate authorities that it trusts. */
internal fun platformTrustManager(): X509TrustManager {
    val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    factory.init(null as KeyStore?)
    return factory.trustManagers.filterIsInstance<X509TrustManager>().single()
}

/**
 * Builds a PKIX [X509TrustManager] for currently valid certificates in [authorities], or returns null when no
 * valid authority remains (because `TrustManagerFactory.init` throws on an empty [KeyStore], and PKIX does not
 * check validity dates of trust anchors themselves).
 */
internal fun trustManagerFor(authorities: List<X509Certificate>, now: Date = Date()): X509TrustManager? {
    val valid = authorities.filter { cert ->
        try {
            cert.checkValidity(now)
            true
        } catch (_: CertificateException) {
            false
        }
    }
    if (valid.isEmpty()) return null
    val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
    keyStore.load(null, null)
    valid.forEachIndexed { index, cert ->
        keyStore.setCertificateEntry("ca-$index", cert)
    }
    val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    factory.init(keyStore)
    return factory.trustManagers.filterIsInstance<X509TrustManager>().single()
}

internal fun X509Certificate.details() = CertificateDetails(
    name = subjectX500Principal.attribute("CN") ?: firstHostName() ?: subjectX500Principal.name,
    issuer = issuerX500Principal.let { it.attribute("O") ?: it.attribute("CN") ?: it.name },
    sha256 = encoded.sha256ColonHex(),
    validFrom = notBefore.toInstant(),
    validUntil = notAfter.toInstant(),
    isCertificateAuthority = basicConstraints >= 0,
)

internal fun ByteArray.sha256ColonHex(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString(":") { "%02X".format(it) }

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

private val pemBeginLine = Regex("""^-----BEGIN ([A-Za-z0-9 ]+)-----$""")
private val pemEndLine = Regex("""^-----END ([A-Za-z0-9 ]+)-----$""")

private fun parseCaBundle(bytes: ByteArray): List<CertificateAuthority> {
    if (bytes.isEmpty()) {
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.EMPTY,
            "Certificate file is empty.",
        )
    }
    if (bytes.size > CertificateAuthority.MAX_IMPORT_BYTES) {
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.TOO_LARGE,
            "Certificate file is larger than 64 KiB.",
        )
    }
    val text = bytes.toString(Charsets.ISO_8859_1)
    if (text.isBlank()) {
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.EMPTY,
            "Certificate file is empty.",
        )
    }
    val lines = text.lines()
    val hasPemMarker = lines.any { line ->
        val trimmed = line.trim()
        pemBeginLine.matches(trimmed) || pemEndLine.matches(trimmed)
    }
    if (hasPemMarker) {
        return parsePemBundle(lines)
    }
    return listOf(CertificateAuthority(parseCaDer(bytes)))
}

private fun parsePemBundle(lines: List<String>): List<CertificateAuthority> {
    for (rawLine in lines) {
        val begin = pemBeginLine.matchEntire(rawLine.trim())
        if (begin != null && begin.groupValues[1].contains("PRIVATE KEY", ignoreCase = true)) {
            throw CertificateAuthority.ParseException(
                CertificateAuthority.ParseError.PRIVATE_KEY,
                "Private keys cannot be imported as trusted certificates.",
            )
        }
    }

    var currentType: String? = null
    val currentBody = StringBuilder()
    val certs = mutableListOf<X509Certificate>()

    for (rawLine in lines) {
        val line = rawLine.trim()
        val begin = pemBeginLine.matchEntire(line)
        if (begin != null) {
            if (currentType != null) {
                throw CertificateAuthority.ParseException(
                    CertificateAuthority.ParseError.INVALID,
                    "Malformed PEM file: nested BEGIN header.",
                )
            }
            val type = begin.groupValues[1]
            if (type != "CERTIFICATE" && type != "X509 CERTIFICATE") {
                throw CertificateAuthority.ParseException(
                    CertificateAuthority.ParseError.INVALID,
                    "Unsupported PEM block: $type.",
                )
            }
            currentType = type
            currentBody.setLength(0)
            continue
        }
        val end = pemEndLine.matchEntire(line)
        if (end != null) {
            if (currentType == null || end.groupValues[1] != currentType) {
                throw CertificateAuthority.ParseException(
                    CertificateAuthority.ParseError.INVALID,
                    "Malformed PEM file: mismatched END header.",
                )
            }
            val der = try {
                Base64.getDecoder().decode(currentBody.toString())
            } catch (e: IllegalArgumentException) {
                throw CertificateAuthority.ParseException(
                    CertificateAuthority.ParseError.INVALID,
                    "Invalid Base64 data in PEM certificate.",
                    e,
                )
            }
            certs += parseExactDer(der)
            currentType = null
            currentBody.setLength(0)
            continue
        }
        if (currentType != null) {
            currentBody.append(line.filterNot(Char::isWhitespace))
        }
    }

    if (currentType != null) {
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.INVALID,
            "Malformed PEM file: missing END header.",
        )
    }
    if (certs.isEmpty()) {
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.INVALID,
            "No X.509 certificates found.",
        )
    }
    return certs.map { cert ->
        if (cert.basicConstraints < 0) {
            throw CertificateAuthority.ParseException(
                CertificateAuthority.ParseError.NOT_A_CA,
                "Only certificate authorities (CA) can be imported, not server leaf certificates.",
            )
        }
        CertificateAuthority(cert)
    }
}

private fun parseCaDer(encoded: ByteArray): X509Certificate {
    val cert = parseExactDer(encoded)
    if (cert.basicConstraints < 0) {
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.NOT_A_CA,
            "Only certificate authorities (CA) can be imported, not server leaf certificates.",
        )
    }
    return cert
}

private fun parseExactDer(der: ByteArray): X509Certificate {
    if (der.isEmpty()) {
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.INVALID,
            "Empty certificate data.",
        )
    }
    val stream = der.inputStream()
    val cert = try {
        CertificateFactory.getInstance("X.509").generateCertificate(stream) as? X509Certificate
    } catch (e: CertificateException) {
        if (isDerPrivateKey(der)) {
            throw CertificateAuthority.ParseException(
                CertificateAuthority.ParseError.PRIVATE_KEY,
                "Private keys cannot be imported as trusted certificates.",
                e,
            )
        }
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.INVALID,
            "Invalid X.509 certificate data.",
            e,
        )
    } ?: throw CertificateAuthority.ParseException(
        CertificateAuthority.ParseError.INVALID,
        "Not an X.509 certificate.",
    )
    if (stream.read() != -1) {
        throw CertificateAuthority.ParseException(
            CertificateAuthority.ParseError.INVALID,
            "Unexpected trailing bytes after X.509 certificate.",
        )
    }
    return cert
}

private fun isDerPrivateKey(der: ByteArray): Boolean {
    val spec = PKCS8EncodedKeySpec(der)
    for (algorithm in listOf("RSA", "EC", "DSA", "Ed25519")) {
        try {
            KeyFactory.getInstance(algorithm).generatePrivate(spec)
            return true
        } catch (_: GeneralSecurityException) {
            // Try next algorithm.
        }
    }
    return false
}
