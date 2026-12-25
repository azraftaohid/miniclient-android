package me.azraftaohid.miniclient.transfers

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.MiniClientApp

/**
 * Continues transfers after Android has killed the app, or the phone was restarted (`OD-12`). Android runs this every
 * 15 minutes, for some minutes each time, and starts the app for it if necessary. What takes longer waits for the user
 * (`A-11`).
 */
class TransferRecoveryJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine by lazy { (application as MiniClientApp).graph.transfers }
    private var recovering: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (TransferService.isRunning.value) return false
        recovering = scope.launch {
            if (engine.recover()) TransferNotifications(this@TransferRecoveryJob).showTapNeeded()
            // If the app is opened in the meantime, the service takes over.
            combine(engine.hasWork, TransferService.isRunning) { hasWork, isServed -> hasWork && !isServed }.first { !it }
            jobFinished(params, false)
        }
        return true
    }

    /** The time is up, or the network is gone. Returns whether Android should try again soon. */
    override fun onStopJob(params: JobParameters): Boolean {
        recovering?.cancel()
        if (TransferService.isRunning.value) return false
        engine.pauseInBackground(STOPPED_MESSAGE)
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** For `adb shell cmd jobscheduler run -f me.azraftaohid.miniclient.debug 1`, for a debug build. */
        const val JOB_ID = 1
        internal const val STOPPED_MESSAGE =
            "Android has stopped this for now. It continues by itself, or when you open MiniClient."
        private val INTERVAL = 15.minutes

        /** Starts or ends the repetition. Android keeps it when the phone is restarted. */
        fun setScheduled(context: Context, isNeeded: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!isNeeded) {
                scheduler.cancel(JOB_ID)
            } else if (scheduler.getPendingJob(JOB_ID) == null) {
                // Doing this again would stop the job if it is the one that has started the app.
                scheduler.schedule(describe(context))
            }
        }

        private fun describe(context: Context): JobInfo {
            // Does not ask for the internet, because a home network may have none. By default, a VPN would not do.
            val network = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
            return JobInfo.Builder(JOB_ID, ComponentName(context, TransferRecoveryJob::class.java))
                .setRequiredNetwork(network)
                .setPeriodic(INTERVAL.inWholeMilliseconds)
                .setPersisted(true)
                .build()
        }
    }
}
