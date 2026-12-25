package me.azraftaohid.miniclient.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import me.azraftaohid.miniclient.core.CertificateDetails
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.ServerBelongings
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.VerifiedServer
import me.azraftaohid.miniclient.ui.common.PasswordDialog
import me.azraftaohid.miniclient.ui.theme.JetBrainsMonoFontFamily

/** Shows the question that a connection waits for. */
@Composable
internal fun ConnectionQuestion(
    question: ConnectionResult,
    onAccept: () -> Unit,
    onPassword: (user: String, password: String) -> Unit,
    onDismiss: () -> Unit,
) {
    when (question) {
        is ConnectionResult.ConfirmPublicHttp -> PublicHttpDialog(question.address, onAccept, onDismiss)
        is ConnectionResult.ApproveCertificate ->
            CertificateDialog(question.problem, question.ifApproved.address, onAccept, onDismiss)
        is ConnectionResult.EnterPassword -> key(question) {
            PasswordDialog(question.attempt.address.url, question.attempt.user, question.wasRefused, onPassword, onDismiss)
        }
        // These are results and not questions.
        is ConnectionResult.Failed, is VerifiedServer -> Unit
    }
}

/** Shown only for a new or changed address (`OD-9`, `INV-6`). No other screen has this warning. */
@Composable
private fun PublicHttpDialog(address: ServerAddress, onAccept: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Use this address without HTTPS?") },
        text = {
            Text(
                "${address.url} is on the public internet and does not use HTTPS. Others on the way can read and " +
                    "change everything you send and receive, including your password.",
                Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { TextButton(onAccept) { Text("Use without HTTPS") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        modifier = Modifier.testTag("public_http_dialog"),
    )
}

@Composable
private fun CertificateDialog(
    problem: ServerError.CertificateProblem,
    address: ServerAddress,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (title, explanation) = when (problem) {
        is ServerError.UntrustedCertificate -> "Unknown certificate" to
            "This is normal for a server that made its own certificate. Compare the fingerprint with the one on " +
            "the server before you trust it."
        is ServerError.WrongHostCertificate -> "Certificate for another name" to
            "The certificate is valid, but it was not made for this address. You may have reached a different server."
        is ServerError.ChangedCertificate -> "The certificate has changed" to
            "The server may have a new certificate, or someone may be intercepting the connection. Trust it only if " +
            "you know why it changed."
    }
    val isChanged = problem is ServerError.ChangedCertificate
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = if (isChanged) MaterialTheme.colorScheme.error else TextStyle.Default.color) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(problem.message)
                Text(explanation)
                CertificateFacts(problem.certificate, address)
            }
        },
        confirmButton = {
            TextButton(onAccept) { Text(if (isChanged) "Trust the new certificate" else "Trust this certificate") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        modifier = Modifier.testTag("certificate_dialog"),
    )
}

@Composable
private fun CertificateFacts(certificate: CertificateDetails, address: ServerAddress) {
    val isValidNow = Instant.now() in certificate.validFrom..certificate.validUntil
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Fact("Server", address.url)
            Fact("Issued to", certificate.name)
            Fact("Issued by", certificate.issuer)
            Fact(
                "Valid",
                "${dateFormat.format(certificate.validFrom)} to ${dateFormat.format(certificate.validUntil)}" +
                    if (isValidNow) "" else " (not valid today)",
            )
            // Rows of the same length are easier to compare.
            val fingerprint = certificate.sha256.split(':').chunked(8).joinToString("\n") { it.joinToString(":") }
            Fact("SHA-256 fingerprint", fingerprint, isCode = true)
        }
    }
}

@Composable
private fun Fact(label: String, value: String, isCode: Boolean = false) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = if (isCode) JetBrainsMonoFontFamily else null,
        )
    }
}

private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())

@Composable
internal fun DeleteServerDialog(
    server: ServerProfile,
    belongings: ServerBelongings,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete \"${server.name}\"?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("The address and password are removed from this phone. Files on the server stay as they are.")
                Text(belongings.describe())
            }
        },
        confirmButton = {
            TextButton(onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        modifier = Modifier.testTag("delete_dialog"),
    )
}

internal fun ServerBelongings.describe(): String {
    fun count(number: Int, noun: String) = if (number == 1) "1 $noun" else "$number ${noun}s"
    return if (drafts == 0 && transfers == 0) {
        "There are no drafts or transfers for this server."
    } else {
        "This also deletes ${count(drafts, "draft")} and ${count(transfers, "transfer")}."
    }
}
