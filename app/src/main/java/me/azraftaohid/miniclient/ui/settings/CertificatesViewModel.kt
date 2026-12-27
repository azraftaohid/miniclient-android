package me.azraftaohid.miniclient.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.CertificateDetails
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.servers.CertificateParseResult
import me.azraftaohid.miniclient.servers.CertificateRejectionReason
import me.azraftaohid.miniclient.servers.ParsedCertificateBundle
import me.azraftaohid.miniclient.servers.TrustedCertificate
import me.azraftaohid.miniclient.servers.TrustedCertificateStore
import me.azraftaohid.miniclient.storage.SettingsStore

/** Validated CA certificates awaiting user confirmation before saving. */
data class PendingCertificateImport(
    val bundle: ParsedCertificateBundle,
    val duplicateCount: Int,
) {
    val certificates: List<CertificateDetails> get() = bundle.details
}

/** Inline feedback after picking a file (rejection or duplicate notice). */
data class CertificateNotice(val message: String, val isError: Boolean)

data class CertificatesState(
    /** Null until stored certificates have been read. */
    val certificates: List<TrustedCertificate>? = null,
    val trustUserCertificates: Boolean = true,
    val pendingImport: PendingCertificateImport? = null,
    val removing: TrustedCertificate? = null,
    val isImporting: Boolean = false,
    val notice: CertificateNotice? = null,
)

private data class CertificatesUiState(
    val pendingImport: PendingCertificateImport? = null,
    val removing: TrustedCertificate? = null,
    val isImporting: Boolean = false,
    val notice: CertificateNotice? = null,
)

class CertificatesViewModel(
    private val store: TrustedCertificateStore,
    private val settings: SettingsStore,
    private val openCertificate: (uri: String) -> InputStream?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val ui = MutableStateFlow(CertificatesUiState())

    val state: StateFlow<CertificatesState> = combine(
        store.certificates,
        settings.settings,
        ui,
    ) { certificates, prefs, local ->
        CertificatesState(
            certificates = certificates,
            trustUserCertificates = prefs.trustUserCertificates,
            pendingImport = local.pendingImport,
            removing = local.removing,
            isImporting = local.isImporting,
            notice = local.notice,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CertificatesState())

    private val currentProblem = MutableStateFlow<ServerError?>(null)

    /** Why the last store write failed, until the screen has shown it. */
    val problem: StateFlow<ServerError?> = currentProblem.asStateFlow()

    fun onProblemShown() = currentProblem.update { null }

    fun dismissNotice() = ui.update { it.copy(notice = null) }

    fun importFromUri(uri: String) {
        if (ui.value.isImporting) return
        ui.update { it.copy(isImporting = true, notice = null) }
        viewModelScope.launch {
            try {
                val bytes = readFromUri(uri)
                if (bytes == null) {
                    ui.update {
                        it.copy(
                            notice = CertificateNotice(
                                "The selected file could not be read.",
                                isError = true,
                            ),
                        )
                    }
                    return@launch
                }
                when (val parsed = withContext(ioDispatcher) { store.parseForImport(bytes) }) {
                    is CertificateParseResult.Rejected -> {
                        ui.update {
                            it.copy(
                                notice = CertificateNotice(
                                    messageFor(parsed.reason),
                                    isError = true,
                                ),
                            )
                        }
                    }
                    is CertificateParseResult.Ready -> {
                        if (parsed.bundle.details.isEmpty()) {
                            val duplicateMessage = if (parsed.duplicateCount == 1) {
                                "This certificate is already trusted."
                            } else {
                                "All ${parsed.duplicateCount} certificates are already trusted."
                            }
                            ui.update {
                                it.copy(notice = CertificateNotice(duplicateMessage, isError = false))
                            }
                        } else {
                            ui.update {
                                it.copy(
                                    pendingImport = PendingCertificateImport(parsed.bundle, parsed.duplicateCount),
                                )
                            }
                        }
                    }
                }
            } finally {
                ui.update { it.copy(isImporting = false) }
            }
        }
    }

    fun cancelImport() = ui.update { it.copy(pendingImport = null) }

    fun confirmImport() {
        val pending = ui.value.pendingImport ?: return
        viewModelScope.launch {
            try {
                store.add(pending.bundle)
                ui.update { it.copy(pendingImport = null, notice = null) }
            } catch (e: ServerException) {
                ui.update { it.copy(pendingImport = null) }
                currentProblem.value = e.error
            }
        }
    }

    fun askToRemove(certificate: TrustedCertificate) = ui.update { it.copy(removing = certificate) }

    fun cancelRemove() = ui.update { it.copy(removing = null) }

    fun confirmRemove() {
        val target = ui.value.removing ?: return
        viewModelScope.launch {
            try {
                store.remove(target.id)
                ui.update { it.copy(removing = null) }
            } catch (e: ServerException) {
                ui.update { it.copy(removing = null) }
                currentProblem.value = e.error
            }
        }
    }

    private suspend fun readFromUri(uri: String): ByteArray? = withContext(ioDispatcher) {
        try {
            openCertificate(uri)?.use { stream -> readCappedBytes(stream) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}

/** Reads at most `maxBytes + 1` bytes so oversized files are rejected without loading them into memory. */
internal fun readCappedBytes(
    stream: InputStream,
    maxBytes: Int = TrustedCertificateStore.MAX_IMPORT_BYTES,
): ByteArray {
    val limit = maxBytes + 1
    val out = ByteArrayOutputStream(minOf(limit, 8 * 1024))
    val buffer = ByteArray(8 * 1024)
    var total = 0
    while (total < limit) {
        val read = stream.read(buffer, 0, minOf(buffer.size, limit - total))
        if (read < 0) break
        out.write(buffer, 0, read)
        total += read
    }
    return out.toByteArray()
}

private fun messageFor(reason: CertificateRejectionReason): String = when (reason) {
    CertificateRejectionReason.EMPTY ->
        "The selected file is empty."
    CertificateRejectionReason.TOO_LARGE ->
        "This file is larger than 64 KiB and cannot be imported as a certificate."
    CertificateRejectionReason.CONTAINS_PRIVATE_KEY ->
        "Private keys cannot be imported. Choose a CA certificate file instead."
    CertificateRejectionReason.NOT_A_CA ->
        "This is not a CA certificate. Self-signed server certificates are approved when connecting to the server."
    CertificateRejectionReason.INVALID_CERTIFICATE ->
        "This file is not a valid PEM or DER X.509 certificate."
}
