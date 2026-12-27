package me.azraftaohid.miniclient.ui.servers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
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
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme
import me.azraftaohid.miniclient.ui.theme.MonoFontFamily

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
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainer,
        title = { Text("Use this address without HTTPS?", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Text(
                "${address.url} is on the public internet and does not use HTTPS. Others on the way can read and " +
                    "change everything you send and receive, including your password.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { PrimaryPillButton("Use without HTTPS", onAccept) },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
            ) { Text("Cancel") }
        },
        modifier = Modifier
            .border(1.dp, colors.outline, MaterialTheme.shapes.extraLarge)
            .testTag("public_http_dialog"),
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
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val borderColor = if (isChanged) palette.errorBorder else colors.outline
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainer,
        title = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = MaterialTheme.shapes.small,
                    color = if (isChanged) colors.errorContainer else colors.primaryContainer,
                    contentColor = if (isChanged) colors.error else colors.primary,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (isChanged) Icons.Filled.Warning else Icons.Filled.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (isChanged) colors.error else colors.onSurface,
                )
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(problem.message, style = MaterialTheme.typography.bodyMedium)
                Text(explanation, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (problem is ServerError.UntrustedCertificate || problem is ServerError.ChangedCertificate) {
                    Text(
                        "If this server uses a private CA, importing the CA certificate in Settings > Security " +
                            "avoids repeated prompts on renewal.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                CertificateFacts(problem.certificate, address)
            }
        },
        confirmButton = {
            PrimaryPillButton(
                text = if (isChanged) "Trust the new certificate" else "Trust this certificate",
                onClick = onAccept,
                containerColor = if (isChanged) colors.error else colors.primary,
                contentColor = if (isChanged) colors.onError else colors.onPrimary,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
            ) { Text("Cancel") }
        },
        modifier = Modifier
            .border(1.dp, borderColor, MaterialTheme.shapes.extraLarge)
            .testTag("certificate_dialog"),
    )
}

@Composable
private fun CertificateFacts(certificate: CertificateDetails, address: ServerAddress) {
    val isValidNow = Instant.now() in certificate.validFrom..certificate.validUntil
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        SelectionContainer {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Fact("SERVER", address.url, isCode = true)
                Fact("ISSUED TO", certificate.name)
                Fact("ISSUED BY", certificate.issuer)
                Fact(
                    "VALID",
                    "${dateFormat.format(certificate.validFrom)} to ${dateFormat.format(certificate.validUntil)}" +
                        if (isValidNow) "" else " (not valid today)",
                )
                // Rows of the same length are easier to compare.
                val fingerprint = certificate.sha256.split(':').chunked(8).joinToString("\n") { it.joinToString(":") }
                Fact("SHA-256 FINGERPRINT", fingerprint, isCode = true, labelColor = colors.primary)
            }
        }
    }
}

@Composable
private fun Fact(
    label: String,
    value: String,
    isCode: Boolean = false,
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = labelColor)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = if (isCode) MonoFontFamily else null,
            color = MaterialTheme.colorScheme.onSurface,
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
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainer,
        title = { Text("Delete \"${server.name}\"?", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "The address and password are removed from this phone. Files on the server stay as they are.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    belongings.describe(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            PrimaryPillButton(
                text = "Delete",
                onClick = onDelete,
                containerColor = colors.error,
                contentColor = colors.onError,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
            ) { Text("Cancel") }
        },
        modifier = Modifier
            .border(1.dp, palette.errorBorder, MaterialTheme.shapes.extraLarge)
            .testTag("delete_dialog"),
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
