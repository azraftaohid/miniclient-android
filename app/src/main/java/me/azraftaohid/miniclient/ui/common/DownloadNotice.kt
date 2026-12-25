package me.azraftaohid.miniclient.ui.common

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/** Says that a download was added, because nothing changes on the screen where it was started. */
@Composable
internal fun rememberDownloadNotice(): () -> Unit {
    val context = LocalContext.current
    return { Toast.makeText(context, "Added to Transfers", Toast.LENGTH_SHORT).show() }
}
