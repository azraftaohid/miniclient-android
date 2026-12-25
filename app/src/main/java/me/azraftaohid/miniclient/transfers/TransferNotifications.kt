package me.azraftaohid.miniclient.transfers

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import me.azraftaohid.miniclient.R
import me.azraftaohid.miniclient.core.FileTypes

/**
 * What the notification says about all active transfers together.
 *
 * @property percent null if the size of a file is not known
 */
internal data class TransferSummary(val title: String, val text: String?, val percent: Int?) {
    companion object {
        /** @param progress by the ID of the transfer */
        fun of(items: List<TransferItem>, progress: Map<String, TransferProgress>): TransferSummary {
            val active = items.filter { it.state.isActive }
            val title = when (active.size) {
                0 -> "Transferring files"
                1 -> active.single().run { if (kind == TransferKind.UPLOAD) "Uploading $name" else "Downloading $name" }
                else -> "${active.size} transfers"
            }
            // Those that still wait for their turn have no size yet.
            val moving = active.mapNotNull { progress[it.id] }
            if (moving.isEmpty()) return TransferSummary(title, text = null, percent = null)

            val bytes = moving.sumOf { it.bytes }
            val sizes = moving.map { it.totalBytes }
            val total = if (null in sizes) null else sizes.filterNotNull().sum()
            val amount = FileTypes.formatBytes(bytes) + total?.let { " of ${FileTypes.formatBytes(it)}" }.orEmpty()
            // Calculating a hash is as fast as the phone's storage. That says nothing about the connection.
            val sending = active.filter { it.state == TransferState.RUNNING }.mapNotNull { progress[it.id] }
            val speed = if (sending.isEmpty()) "Preparing" else "${FileTypes.formatBytes(sending.sumOf { it.bytesPerSecond })}/s"
            val percent = total?.takeIf { it > 0 }?.let { (bytes * 100 / it).toInt().coerceIn(0, 100) }
            return TransferSummary(title, "$amount • $speed", percent)
        }
    }
}

/** What the app shows outside of its screens while it transfers files. Without the permission, nothing is shown. */
class TransferNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        // A low importance makes no sound. Creating the channel again changes nothing.
        val channel = NotificationChannel(CHANNEL, "Transfers", NotificationManager.IMPORTANCE_LOW)
        channel.description = "Progress of uploads and downloads"
        manager.createNotificationChannel(channel)
    }

    /** @param cancel stops all active transfers */
    internal fun progress(summary: TransferSummary, cancel: PendingIntent): Notification =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_transfers)
            .setContentTitle(summary.title)
            .setContentText(summary.text)
            .setProgress(100, summary.percent ?: 0, summary.percent == null)
            .setContentIntent(openApp())
            .addAction(0, "Cancel", cancel)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Otherwise Android would wait ten seconds before it shows the first one.
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    internal fun showProgress(notification: Notification) = manager.notify(PROGRESS_ID, notification)

    /** Says that large transfers wait. Opening the app continues them, so a tap does nothing else. */
    fun showTapNeeded() = manager.notify(
        TAP_ID,
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_transfers)
            .setContentTitle("Transfers were interrupted")
            .setContentText("Tap to restart large transfers")
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build(),
    )

    /** Does the same as tapping the app's icon. */
    private fun openApp(): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

    companion object {
        internal const val PROGRESS_ID = 1
        internal const val TAP_ID = 2
        private const val CHANNEL = "transfers"

        /** Call this when the app was opened, because then nothing waits for a tap any more. */
        fun hideTapNeeded(context: Context) =
            context.getSystemService(NotificationManager::class.java).cancel(TAP_ID)

        /**
         * Asks whether the app may show notifications, unless the user has already said no. Call this when there is
         * something to transfer. Transfers do not depend on the answer.
         */
        fun requestPermission(activity: Activity) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
            val permission = Manifest.permission.POST_NOTIFICATIONS
            val isDecided = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ||
                // True after the first refusal. After the second one, Android itself does not ask any more.
                activity.shouldShowRequestPermissionRationale(permission)
            if (!isDecided) activity.requestPermissions(arrayOf(permission), 0)
        }
    }
}
