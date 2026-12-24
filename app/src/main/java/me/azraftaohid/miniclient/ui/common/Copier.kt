package me.azraftaohid.miniclient.ui.common

import android.content.ClipData
import android.os.Build
import android.os.RemoteException
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch

/** Puts text on the clipboard, and says so. The label names what is copied, such as "Link". */
@Composable
internal fun rememberCopier(): (label: String, text: String) -> Unit {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun say(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    return { label, text ->
        scope.launch {
            try {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text)))
                // Newer versions of Android say so themselves.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) say("$label copied")
            } catch (e: RuntimeException) {
                // Android passes at most about 1 MB between apps.
                if (e.cause !is RemoteException) throw e
                say("This is too large for the clipboard.")
            }
        }
    }
}
