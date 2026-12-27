package me.azraftaohid.miniclient.servers

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import me.azraftaohid.miniclient.core.CertificateDetails
import me.azraftaohid.miniclient.protocol.CertificateAuthority
import me.azraftaohid.miniclient.storage.JsonStore

/**
 * One user-imported CA certificate trusted for saved servers (`OD-10`, `INV-4`).
 *
 * Stored in `noBackupFilesDir`, never in cloud backups (`INV-9`).
 *
 * @property id stable identifier (the certificate's SHA-256 fingerprint)
 * @property addedAt in milliseconds since 1970
 */
@Serializable
data class TrustedCertificate(
    val id: String,
    val certificate: CertificateAuthority,
    val addedAt: Long,
) {
    val details: CertificateDetails get() = certificate.details

    /** The CA certificate in DER form. */
    val encoded: ByteArray get() = certificate.encoded

    val isCertificateAuthority: Boolean get() = certificate.isCertificateAuthority
}

/** Why importing a CA certificate file was rejected. */
enum class CertificateRejectionReason {
    EMPTY,
    TOO_LARGE,
    CONTAINS_PRIVATE_KEY,
    INVALID_CERTIFICATE,
    NOT_A_CA,
}

/** One or more validated CA certificates ready for user confirmation before storing. */
class ParsedCertificateBundle internal constructor(
    internal val authorities: List<CertificateAuthority>,
) {
    val details: List<CertificateDetails> get() = authorities.map { it.details }
}

/** Outcome of parsing a CA certificate file before storing it in [TrustedCertificateStore]. */
sealed interface CertificateParseResult {
    /**
     * @property bundle new CA certificates not yet stored (may be empty if every certificate is already stored)
     * @property duplicateCount certificates in the input that were already stored (or repeated in the bundle)
     */
    data class Ready(
        val bundle: ParsedCertificateBundle,
        val duplicateCount: Int,
    ) : CertificateParseResult

    data class Rejected(
        val reason: CertificateRejectionReason,
        val message: String,
    ) : CertificateParseResult
}

/** Outcome of importing one or more CA certificates into [TrustedCertificateStore]. */
sealed interface CertificateImportResult {
    /**
     * @property added newly stored CA certificates
     * @property duplicateCount certificates in the input that were already stored (or repeated in the bundle)
     */
    data class Imported(
        val added: List<TrustedCertificate>,
        val duplicateCount: Int,
    ) : CertificateImportResult

    data class Rejected(
        val reason: CertificateRejectionReason,
        val message: String,
    ) : CertificateImportResult
}

/**
 * Stores user-imported custom CA certificates in `noBackupFilesDir` (`INV-4`, `INV-9`).
 *
 * Certificates are deduplicated by exact DER bytes and SHA-256 fingerprint.
 */
class TrustedCertificateStore(
    noBackupFiles: File,
    scope: CoroutineScope = JsonStore.defaultScope(),
) {
    private val store = JsonStore(
        file = noBackupFiles.resolve(PATH),
        noBackupFiles = noBackupFiles,
        serializer = ListSerializer(TrustedCertificate.serializer()),
        default = emptyList(),
        scope = scope,
    )

    val certificates: Flow<List<TrustedCertificate>> = store.data

    /**
     * Parses [bytes] (DER or single-/multi-certificate PEM bundle) without storing it yet, filtering out
     * duplicates within the bundle and certificates already stored.
     */
    suspend fun parseForImport(bytes: ByteArray): CertificateParseResult {
        val parsed = try {
            CertificateAuthority.parse(bytes)
        } catch (e: CertificateAuthority.ParseException) {
            return CertificateParseResult.Rejected(e.reason.toRejectionReason(), e.message.orEmpty())
        }
        val existing = certificates.first()
        val seenAuthorities = existing.mapTo(HashSet()) { it.certificate }
        val seenFingerprints = existing.mapTo(HashSet()) { it.details.sha256 }
        val toAdd = mutableListOf<CertificateAuthority>()
        var duplicates = 0
        for (authority in parsed) {
            val fingerprint = authority.details.sha256
            if (authority in seenAuthorities || fingerprint in seenFingerprints) {
                duplicates++
            } else {
                seenAuthorities += authority
                seenFingerprints += fingerprint
                toAdd += authority
            }
        }
        return CertificateParseResult.Ready(
            bundle = ParsedCertificateBundle(toAdd),
            duplicateCount = duplicates,
        )
    }

    /** Stores a previously parsed [bundle], deduplicating by exact bytes / SHA-256 fingerprint. */
    suspend fun add(
        bundle: ParsedCertificateBundle,
        addedAt: Long = System.currentTimeMillis(),
    ): CertificateImportResult.Imported = add(bundle.authorities, addedAt)

    /**
     * Parses [bytes] (DER or single-/multi-certificate PEM bundle) and stores any new CA certificates.
     *
     * Returns [CertificateImportResult.Rejected] if the input is empty, oversized, contains a private key,
     * is malformed, or contains a non-CA certificate. Throws [me.azraftaohid.miniclient.core.ServerException]
     * with [me.azraftaohid.miniclient.core.ServerError.CannotStore] if writing fails.
     */
    suspend fun add(
        bytes: ByteArray,
        addedAt: Long = System.currentTimeMillis(),
    ): CertificateImportResult {
        val parsed = try {
            CertificateAuthority.parse(bytes)
        } catch (e: CertificateAuthority.ParseException) {
            return CertificateImportResult.Rejected(e.reason.toRejectionReason(), e.message.orEmpty())
        }
        return add(parsed, addedAt)
    }

    /** Stores any new CA certificates from [authorities], deduplicating by exact bytes / SHA-256 fingerprint. */
    suspend fun add(
        authorities: List<CertificateAuthority>,
        addedAt: Long = System.currentTimeMillis(),
    ): CertificateImportResult.Imported {
        var added = emptyList<TrustedCertificate>()
        var duplicateCount = 0
        store.update { existing ->
            val seenAuthorities = existing.mapTo(HashSet()) { it.certificate }
            val seenFingerprints = existing.mapTo(HashSet()) { it.details.sha256 }
            val toAdd = mutableListOf<TrustedCertificate>()
            var duplicates = 0
            for (authority in authorities) {
                val fingerprint = authority.details.sha256
                if (authority in seenAuthorities || fingerprint in seenFingerprints) {
                    duplicates++
                } else {
                    seenAuthorities += authority
                    seenFingerprints += fingerprint
                    toAdd += TrustedCertificate(id = fingerprint, certificate = authority, addedAt = addedAt)
                }
            }
            added = toAdd
            duplicateCount = duplicates
            if (toAdd.isEmpty()) existing else existing + toAdd
        }
        return CertificateImportResult.Imported(added = added, duplicateCount = duplicateCount)
    }

    /** Removes the certificate with [id]. Does nothing if it is not stored. */
    suspend fun remove(id: String) {
        store.update { existing -> existing.filterNot { it.id == id } }
    }

    companion object {
        /** Below the app's `noBackupFilesDir`. Excluded from backups (`INV-9`). */
        const val PATH = "trusted_certificates.json"

        /** Maximum byte size accepted when importing a DER certificate or PEM bundle (64 KiB). */
        const val MAX_IMPORT_BYTES = CertificateAuthority.MAX_IMPORT_BYTES
    }
}

private fun CertificateAuthority.ParseError.toRejectionReason(): CertificateRejectionReason = when (this) {
    CertificateAuthority.ParseError.EMPTY -> CertificateRejectionReason.EMPTY
    CertificateAuthority.ParseError.TOO_LARGE -> CertificateRejectionReason.TOO_LARGE
    CertificateAuthority.ParseError.PRIVATE_KEY -> CertificateRejectionReason.CONTAINS_PRIVATE_KEY
    CertificateAuthority.ParseError.INVALID -> CertificateRejectionReason.INVALID_CERTIFICATE
    CertificateAuthority.ParseError.NOT_A_CA -> CertificateRejectionReason.NOT_A_CA
}
