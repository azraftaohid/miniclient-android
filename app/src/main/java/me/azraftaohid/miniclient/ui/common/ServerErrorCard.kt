package me.azraftaohid.miniclient.ui.common

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

/**
 * Says what went wrong with the server at [address], and offers what helps.
 *
 * @param onUpdate saves the server with its new HTTPS address. Offered only if the server has moved there,
 *   and not if this is null.
 * @param onRetry null if the screen has another way to try again
 */
@Composable
fun ServerErrorCard(
    error: ServerError,
    address: ServerAddress,
    onUpdate: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    val openInBrowser = rememberBrowser()
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    Surface(
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, palette.errorBorder),
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("server_error"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(error.message, style = MaterialTheme.typography.bodyMedium)
            error.hint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (error is ServerError.NowUsesHttps && onUpdate != null) {
                    PrimaryPillButton(
                        text = "Update",
                        onClick = onUpdate,
                        containerColor = colors.error,
                        contentColor = colors.onError,
                    )
                }
                if (onRetry != null) {
                    TonalPillButton(
                        text = "Try again",
                        onClick = onRetry,
                        containerColor = colors.errorContainer,
                        contentColor = colors.onErrorContainer,
                        borderColor = palette.errorBorder,
                    )
                }
                error.browserUrl(address)?.let { url ->
                    TonalPillButton(
                        text = "Open in browser",
                        onClick = { openInBrowser(url) },
                        containerColor = colors.errorContainer,
                        contentColor = colors.onErrorContainer,
                        borderColor = palette.errorBorder,
                    )
                }
            }
        }
    }
}

/** What the user can do, if the message alone does not say it. */
private val ServerError.hint: String?
    get() = when (this) {
        is ServerError.RedirectsElsewhere ->
            "MiniClient connects only to the address you enter. If that page belongs to miniserve, use its address " +
                "instead. Login pages in front of a server are not supported."
        is ServerError.NowUsesHttps -> "Your password was not sent. Update the saved address to go on."
        ServerError.SecureConnectionFailed -> "If the server has no HTTPS, start the address with http://."
        else -> null
    }

/** The page that a browser can show instead, or null if that would not help. */
internal fun ServerError.browserUrl(address: ServerAddress): String? = when (this) {
    // The server chose this address, so it can be anything, such as a link that opens another app.
    is ServerError.RedirectsElsewhere -> location.takeIf { webAddress in it }
    ServerError.NotMiniserve -> address.url
    else -> null
}

private val webAddress = Regex("^https?://", RegexOption.IGNORE_CASE)

/** Opens a web page outside the app. Links can come from a server, so all other kinds are refused (`SEC-04`). */
@Composable
fun rememberBrowser(): (String) -> Unit {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    return { url ->
        try {
            require(webAddress in url)
            uriHandler.openUri(url)
        } catch (_: IllegalArgumentException) {
            Toast.makeText(context, "No app can open this page.", Toast.LENGTH_SHORT).show()
        }
    }
}
