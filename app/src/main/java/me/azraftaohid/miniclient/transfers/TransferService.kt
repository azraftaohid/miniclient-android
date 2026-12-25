package me.azraftaohid.miniclient.transfers

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.azraftaohid.miniclient.MiniClientApp

/**
 * Keeps Android from stopping the app while [TransferEngine] is working (`XFER-02`). It does nothing itself, and ends
 * together with the work.
 *
 * Android allows this for six hours a day, and then calls [onTimeout]. Opening the app starts the time again (`A-12`).
 */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine by lazy { (application as MiniClientApp).graph.transfers }
    private val notifications by lazy { TransferNotifications(this) }
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            // Acquiring it again then only extends its time, and releasing it once is enough.
            .apply { setReferenceCounted(false) }
    }
    private val cancelIntent by lazy {
        val intent = Intent(this, TransferService::class.java).setAction(ACTION_CANCEL)
        PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }
    private var summary = TransferSummary.of(emptyList(), emptyMap())
    private var following: Job? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            ServiceCompat.startForeground(
                this, TransferNotifications.PROGRESS_ID, notifications.progress(summary, cancelIntent),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (_: IllegalStateException) {
            // The time is used up, or the app is no longer visible.
            pauseAndStop()
            return START_NOT_STICKY
        }
        // At once, because reading the queue takes a moment. If there is no work, this is released right after that.
        holdWakeLock()
        if (intent?.action == ACTION_CANCEL) scope.launch { engine.cancelActive() }
        if (following == null) following = scope.launch { followWork() }
        // Android may not start it again by itself, because the app is then in the background.
        return START_NOT_STICKY
    }

    private suspend fun followWork() {
        var showing: Job? = null
        var staying: Job? = null
        engine.hasWork.collect { hasWork ->
            if (hasWork) {
                staying = scope.launch { stayAwake() }
                showing = scope.launch { showProgress() }
            } else {
                staying?.cancel()
                showing?.cancel()
                releaseWakeLock()
                // Does nothing if the service was started again in the meantime. Then this goes on with the new work.
                stopSelf(lastStartId)
            }
        }
    }

    /** The limit makes sure that a mistake in the app cannot keep the phone awake for long. */
    private suspend fun stayAwake() {
        while (true) {
            holdWakeLock()
            delay(WAKE_LOCK_LIMIT / 2)
        }
    }

    private fun holdWakeLock() = wakeLock.acquire(WAKE_LOCK_LIMIT.inWholeMilliseconds)

    private fun releaseWakeLock() {
        if (wakeLock.isHeld) wakeLock.release()
    }

    /** Android drops notifications that change more often than a few times a second. */
    private suspend fun showProgress() = combine(engine.items, engine.progress, TransferSummary::of)
        .distinctUntilChanged()
        .conflate()
        .collect {
            summary = it
            notifications.showProgress(notifications.progress(it, cancelIntent))
            delay(1.seconds)
        }

    /** Android 15 and newer. The app is closed if the service does not stop within a few seconds. */
    override fun onTimeout(startId: Int, fgsType: Int) = pauseAndStop()

    /** Android 14 calls this one, but only for other types of services. */
    override fun onTimeout(startId: Int) = pauseAndStop()

    /** The transfers wait instead of failing. */
    private fun pauseAndStop() {
        val pausing = engine.pauseInBackground()
        scope.launch {
            withTimeoutOrNull(PAUSE_LIMIT) { pausing.join() }
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        running.value = false
        super.onDestroy()
    }

    companion object {
        internal const val WAKE_LOCK_TAG = "MiniClient:transfers"
        private const val ACTION_CANCEL = "cancel"
        private val WAKE_LOCK_LIMIT = 10.minutes
        private val PAUSE_LIMIT = 3.seconds

        private val running = MutableStateFlow(false)

        /** Whether the service exists right now. */
        val isRunning: StateFlow<Boolean> = running.asStateFlow()

        /**
         * Call this only while the app is visible and the engine has work.
         *
         * @return false if Android did not allow it
         */
        fun start(context: Context): Boolean = try {
            context.startService(Intent(context, TransferService::class.java)) != null
        } catch (_: IllegalStateException) {
            // Right after the screen was turned on, Android can still take the app for one in the background.
            false
        }
    }
}
