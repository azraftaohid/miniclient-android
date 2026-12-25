package me.azraftaohid.miniclient.transfers

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.storage.DownloadsFolder
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Transfers that go on without opening the app (`A-11`, `INV-25`).
 *
 * A test cannot kill the app, because it runs in the same process. It pauses the transfers instead, which is also how
 * the engine finds them after a kill. Killing the app and restarting the phone are checked by hand (Blueprint section
 * 7.3).
 */
@RunWith(AndroidJUnit4::class)
class TransferRecoveryTest {

    private val device = TransferDevice()
    private val app = device.app
    private val engine = device.engine
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val job: JobInfo? get() = scheduler.getPendingJob(TransferRecoveryJob.JOB_ID)

    @Before
    fun start() = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        device.leaveApp()
        device.addServer()
        device.waitUntil("No job without transfers") { job == null }
    }

    @After
    fun stop() {
        TransferNotifications.hideTapNeeded(app)
        device.close()
    }

    private suspend fun download(file: BigFile): String {
        device.server.dispatcher = file
        val path = RemotePath(listOf(NAME))
        return engine.download(RemoteRef(TransferDevice.SERVER, path), TransferKind.DOWNLOAD_FILE, NAME)
    }

    private suspend fun awaitProgress(id: String) =
        device.waitUntil("Progress") { (engine.progress.value[id]?.bytes ?: 0) > 0 }

    private fun runJob() = device.shell("cmd jobscheduler run -f ${app.packageName} ${TransferRecoveryJob.JOB_ID}")

    private suspend fun waitUntilUnscheduled() {
        device.waitUntil("The job is gone") { job == null }
        assertFalse(isListedByAndroid())
    }

    private fun isListedByAndroid(): Boolean {
        val name = ComponentName(app, TransferRecoveryJob::class.java).flattenToShortString()
        // Android 17 also lists services whose jobs have ended.
        return device.shell("dumpsys jobscheduler ${app.packageName}").lines().any { "JOB #" in it && name in it }
    }

    @Test
    fun aDownloadContinuesWithoutTheApp() = runBlocking {
        val file = BigFile(60L * BigFile.BLOCK, pause = 200)
        val id = download(file)
        awaitProgress(id)
        device.waitUntil("Scheduled") { job != null }
        assertTrue(isListedByAndroid())
        with(requireNotNull(job)) {
            assertTrue("Survives a restart of the phone", isPersisted)
            assertEquals(15 * 60 * 1000L, intervalMillis)
            val network = requireNotNull(requiredNetwork)
            assertFalse("Works at home", network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            assertFalse("Works in a VPN", network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        }
        engine.pauseInBackground().join()

        runJob()
        device.awaitItem(id) { it.state == TransferState.RUNNING }
        // Android takes back the time that it has given to the job.
        device.shell("cmd jobscheduler timeout ${app.packageName} ${TransferRecoveryJob.JOB_ID}")
        val stopped = device.awaitItem(id) { it.state != TransferState.RUNNING }
        assertEquals(TransferState.PAUSED to TransferRecoveryJob.STOPPED_MESSAGE, stopped.state to stopped.message)
        assertNotNull("Android tries again", job)

        file.pause = 0
        runJob()
        val item = device.awaitItem(id, seconds = 60) { !it.state.isUnfinished }
        assertEquals(TransferState.COMPLETED, item.state)
        assertFalse(TransferService.isRunning.value)
        assertTrue("Continued: ${file.requestedStarts}", file.requestedStarts.drop(1).all { it > 0 })
        waitUntilUnscheduled()
        device.checkAndDelete(item, file)
    }

    /** One folder that accepts everything, and remembers only how much that was. */
    private class UploadFolder : Dispatcher() {
        @Volatile var received = 0L

        override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
            "HEAD" -> MockResponse(code = 404)
            "POST" -> {
                received = request.bodySize
                MockResponse.Builder().code(303)
                    .setHeader("Location", requireNotNull(request.headers["Referer"])).build()
            }
            else -> MockResponse.Builder().setHeader("Content-Type", "text/html; charset=utf-8").body(PAGE).build()
        }
    }

    @Test
    fun aLargeUploadWaitsForATap() = runBlocking {
        val folder = UploadFolder()
        device.server.dispatcher = folder
        // Only the size of what was sent matters here.
        device.server.bodyLimit = 0
        val size = 200L * BigFile.BLOCK
        val downloads = DownloadsFolder(app.contentResolver)
        val source = downloads.create(NAME, "application/octet-stream").use { file ->
            BigFile(size, pause = 0).pieces(from = 0) { bytes, _, count -> file.write(bytes, count) }
            file.uri
        }
        try {
            downloads.publish(source)
            val id = engine.upload(source, RemoteRef(TransferDevice.SERVER, RemotePath.ROOT))
            engine.pauseInBackground().join()
            assertEquals(TransferState.PAUSED, device.awaitItem(id) { true }.state)
            device.waitUntil("Scheduled") { job != null }

            runJob()
            device.waitUntil("The notification") { shown() != null }
            val waiting = device.awaitItem(id) { true }
            assertEquals(TransferState.PAUSED to TransferEngine.TAP_MESSAGE, waiting.state to waiting.message)
            assertEquals("Nothing was sent", 0L, folder.received)

            requireNotNull(shown()).contentIntent.send()
            val item = device.awaitItem(id, seconds = 120) { !it.state.isUnfinished }
            assertEquals(TransferState.COMPLETED to null, item.state to item.message)
            assertTrue("Received ${folder.received}", folder.received > size)
            device.waitUntil("The notification is gone") { shown() == null }
            waitUntilUnscheduled()
        } finally {
            app.contentResolver.delete(source.toUri(), null, null)
        }
    }

    private fun shown(): Notification? =
        notifications.activeNotifications.find { it.id == TransferNotifications.TAP_ID }?.notification

    private companion object {
        const val NAME = "recovery-test.bin"
        const val PAGE = """<h1 class="title"><bdi>nas</bdi></h1>""" +
            """<div class="toolbar"><form id="file_submit"></form></div>""" +
            """<table><tr><th class="name"></th></tr></table>"""
    }
}
