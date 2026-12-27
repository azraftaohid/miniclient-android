package me.azraftaohid.miniclient.ui.settings

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import me.azraftaohid.miniclient.core.CertificateDetails
import me.azraftaohid.miniclient.servers.TrustedCertificate
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.StatusPill
import me.azraftaohid.miniclient.ui.common.TonalCircleIconButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme
import me.azraftaohid.miniclient.ui.theme.MonoFontFamily

/** Manages user-imported custom CA certificates trusted for saved servers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CertificatesScreen(
    viewModel: CertificatesViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val problem by viewModel.problem.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(problem) {
        val message = problem?.message ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        viewModel.onProblemShown()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFromUri(uri.toString())
    }
    val launchPicker = {
        try {
            // Android file managers frequently mis-classify .pem/.crt/.cer MIME types.
            picker.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "This phone has no app for choosing files.", Toast.LENGTH_LONG).show()
        }
    }

    val background = MaterialTheme.colorScheme.background
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    scrolledContainerColor = background,
                ),
                title = {
                    Text(
                        "Trusted certificates",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onBack, Modifier.testTag("certificates_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        val certificates = state.certificates
        if (certificates != null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                    PrimaryPillButton(
                        text = "Import certificate",
                        onClick = launchPicker,
                        leadingIcon = Icons.Filled.Add,
                        enabled = !state.isImporting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .testTag("import_certificate"),
                    )
                    state.notice?.let { notice ->
                        NoticeCard(
                            notice = notice,
                            onDismiss = viewModel::dismissNotice,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        )
                    }
                    if (certificates.isEmpty()) {
                        val emptyDescription = if (state.trustUserCertificates) {
                            "System CAs and Android user CAs are trusted automatically. Import custom CA " +
                                "certificates here for private servers."
                        } else {
                            "System CAs are trusted automatically. Enable Android user CAs in Settings, or import " +
                                "custom CA certificates here for private servers."
                        }
                        EmptyState(
                            title = "No custom certificates",
                            text = emptyDescription,
                            modifier = Modifier.weight(1f).testTag("certificates_empty"),
                            icon = Icons.Filled.VerifiedUser,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth().testTag("certificates_list"),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(certificates, key = { it.id }) { certificate ->
                                CertificateCard(
                                    certificate = certificate,
                                    onRemove = { viewModel.askToRemove(certificate) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    state.pendingImport?.let { pending ->
        ImportCertificateDialog(
            pending = pending,
            onConfirm = viewModel::confirmImport,
            onDismiss = viewModel::cancelImport,
        )
    }

    state.removing?.let { target ->
        RemoveCertificateDialog(
            certificate = target,
            onConfirm = viewModel::confirmRemove,
            onDismiss = viewModel::cancelRemove,
        )
    }
}

@Composable
private fun NoticeCard(
    notice: CertificateNotice,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val containerColor = if (notice.isError) colors.errorContainer else colors.surfaceContainerLow
    val contentColor = if (notice.isError) colors.onErrorContainer else colors.onSurface
    val borderColor = if (notice.isError) palette.errorBorder else colors.outlineVariant
    val iconColor = if (notice.isError) colors.error else colors.primary
    ExpressiveCard(
        modifier = modifier.fillMaxWidth().testTag("certificate_notice"),
        containerColor = containerColor,
        borderColor = borderColor,
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (notice.isError) Icons.Filled.Warning else Icons.Filled.Info,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(20.dp),
            )
            Text(
                notice.message,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
            TonalCircleIconButton(
                onClick = onDismiss,
                contentDescription = "Dismiss message",
                icon = Icons.Filled.Close,
                containerColor = if (notice.isError) colors.error.copy(alpha = 0.14f) else colors.surfaceContainer,
                contentColor = contentColor,
                modifier = Modifier.testTag("dismiss_certificate_notice"),
            )
        }
    }
}

@Composable
private fun CertificateCard(
    certificate: TrustedCertificate,
    onRemove: () -> Unit,
) {
    val details = certificate.details
    val now = Instant.now()
    val isExpired = now.isAfter(details.validUntil)
    val isNotYetValid = now.isBefore(details.validFrom)
    val isValidNow = !isExpired && !isNotYetValid
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette

    ExpressiveCard(
        modifier = Modifier.fillMaxWidth().testTag("certificate_card"),
        borderColor = if (isValidNow) colors.outlineVariant else palette.errorBorder,
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 6.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isValidNow) Icons.Filled.VerifiedUser else Icons.Filled.Warning,
                    contentDescription = null,
                    tint = if (isValidNow) colors.tertiary else colors.error,
                    modifier = Modifier.size(22.dp),
                )
                Column(
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(details.name, style = MaterialTheme.typography.titleMedium)
                    when {
                        isExpired -> StatusPill(
                            text = "Expired",
                            containerColor = colors.errorContainer,
                            contentColor = colors.error,
                            borderColor = palette.errorBorder,
                            icon = Icons.Filled.Warning,
                        )
                        isNotYetValid -> StatusPill(
                            text = "Not yet valid",
                            containerColor = colors.errorContainer,
                            contentColor = colors.error,
                            borderColor = palette.errorBorder,
                            icon = Icons.Filled.Warning,
                        )
                        else -> StatusPill(
                            text = "CA",
                            containerColor = colors.tertiaryContainer,
                            contentColor = colors.tertiary,
                            borderColor = palette.verifiedBorder,
                        )
                    }
                }
                TonalCircleIconButton(
                    onClick = onRemove,
                    contentDescription = "Remove ${details.name}",
                    icon = Icons.Filled.Delete,
                )
            }
            SelectionContainer(Modifier.padding(end = 10.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CertificateFact("ISSUED BY", details.issuer)
                    val validityText = buildString {
                        append(dateFormat.format(details.validFrom))
                        append(" to ")
                        append(dateFormat.format(details.validUntil))
                        when {
                            isExpired -> append(" (expired)")
                            isNotYetValid -> append(" (not yet valid)")
                        }
                    }
                    CertificateFact(
                        label = "VALID",
                        value = validityText,
                        valueColor = if (isValidNow) colors.onSurface else colors.error,
                    )
                    CertificateFact(
                        label = "SHA-256 FINGERPRINT",
                        value = formatFingerprint(details.sha256),
                        isCode = true,
                        labelColor = colors.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportCertificateDialog(
    pending: PendingCertificateImport,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val certificates = pending.certificates
    val count = certificates.size
    val colors = MaterialTheme.colorScheme
    val title = if (count == 1) "Trust this CA certificate?" else "Trust $count CA certificates?"
    val confirmLabel = if (count == 1) "Trust certificate" else "Trust $count certificates"
    val explanation = if (count == 1) {
        "Saved servers presenting a valid certificate issued by this CA for their host name will be trusted."
    } else {
        "Saved servers presenting a valid certificate issued by these CAs for their host name will be trusted."
    }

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
                    color = colors.primaryContainer,
                    contentColor = colors.primary,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                }
                Text(title, style = MaterialTheme.typography.headlineSmall)
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(explanation, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (pending.duplicateCount > 0) {
                    val skipped = if (pending.duplicateCount == 1) {
                        "1 already trusted certificate will be skipped."
                    } else {
                        "${pending.duplicateCount} already trusted certificates will be skipped."
                    }
                    Text(skipped, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                certificates.forEach { details ->
                    CertificateFactsBox(details)
                }
            }
        },
        confirmButton = { PrimaryPillButton(text = confirmLabel, onClick = onConfirm) },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
            ) { Text("Cancel") }
        },
        modifier = Modifier
            .border(1.dp, colors.outline, MaterialTheme.shapes.extraLarge)
            .testTag("import_certificate_dialog"),
    )
}

@Composable
private fun CertificateFactsBox(details: CertificateDetails) {
    val isValidNow = Instant.now() in details.validFrom..details.validUntil
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, if (isValidNow) colors.outlineVariant else palette.errorBorder),
    ) {
        SelectionContainer {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CertificateFact("SUBJECT", details.name)
                CertificateFact("ISSUED BY", details.issuer)
                CertificateFact(
                    label = "VALID",
                    value = "${dateFormat.format(details.validFrom)} to ${dateFormat.format(details.validUntil)}" +
                        if (isValidNow) "" else " (not valid today)",
                    valueColor = if (isValidNow) colors.onSurface else colors.error,
                )
                CertificateFact(
                    label = "SHA-256 FINGERPRINT",
                    value = formatFingerprint(details.sha256),
                    isCode = true,
                    labelColor = colors.primary,
                )
            }
        }
    }
}

@Composable
private fun RemoveCertificateDialog(
    certificate: TrustedCertificate,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainer,
        title = {
            Text("Remove \"${certificate.details.name}\"?", style = MaterialTheme.typography.headlineSmall)
        },
        text = {
            Text(
                "Saved servers with certificates issued by this CA will no longer be trusted automatically.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            PrimaryPillButton(
                text = "Remove",
                onClick = onConfirm,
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
            .testTag("remove_certificate_dialog"),
    )
}

@Composable
private fun CertificateFact(
    label: String,
    value: String,
    isCode: Boolean = false,
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = labelColor)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = if (isCode) MonoFontFamily else null,
            color = valueColor,
        )
    }
}

private fun formatFingerprint(sha256: String): String =
    sha256.split(':').chunked(8).joinToString("\n") { it.joinToString(":") }

private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
