package me.azraftaohid.miniclient.transfers

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Transfers while the app is not visible (`R-21`, `A-12`, `XFER-02`). */
@RunWith(AndroidJUnit4::class)
class TransferServiceTest {

    private val device = TransferDevice()
    private val app = device.app
    private val engine = device.engine

    @Before
    fun start() = runBlocking {
        device.addServer()
        device.openApp(isFirst = true)
    }

    @After
    fun stop() = device.close()

    private suspend fun download(file: BigFile): String {
        device.server.dispatcher = file
        val path = RemotePath(listOf("service-test.bin"))
        return engine.download(RemoteRef(TransferDevice.SERVER, path), TransferKind.DOWNLOAD_FILE, "service-test.bin")
    }

    private suspend fun awaitProgress(id: String) =
        device.waitUntil("Progress") { (engine.progress.value[id]?.bytes ?: 0) > 0 }

    /** Works with and without the permission to show notifications. */
    @Test
    fun aLargeFileArrivesWhileTheScreenIsOff() = runBlocking {
        val file = BigFile(500L * BigFile.BLOCK, pause = 30)
        val id = download(file)
        awaitProgress(id)
        device.waitUntil("A wake lock") { device.holdsWakeLock }

        device.shell("input keyevent KEYCODE_SLEEP")
        val power = app.getSystemService(PowerManager::class.java)
        device.waitUntil("Screen off") { !power.isInteractive }
        assertTrue("Still holds the wake lock", device.holdsWakeLock)

        val item = device.awaitItem(id, seconds = 300) { !it.state.isUnfinished }
        assertFalse("The screen stayed off", power.isInteractive)
        assertEquals(TransferState.COMPLETED, item.state)
        assertEquals("One request without a break", listOf(0L), file.requestedStarts)
        device.waitForService(isRunning = false)
        assertFalse("The wake lock is released", device.holdsWakeLock)
        device.checkAndDelete(item, file)
    }

    @Test
    fun theNotificationShowsProgressAndCancels() = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = app.getSystemService(NotificationManager::class.java)
        fun shown(): Notification? =
            manager.activeNotifications.find { it.id == TransferNotifications.PROGRESS_ID }?.notification

        val id = download(BigFile(200L * BigFile.BLOCK, pause = 100))
        device.waitUntil("Progress in the notification") {
            (shown()?.extras?.getInt(Notification.EXTRA_PROGRESS) ?: 0) > 0
        }
        device.leaveApp()
        val notification = requireNotNull(shown())
        assertEquals("Downloading service-test.bin", notification.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(notification.channelId).importance)

        val cancel = notification.actions.single()
        assertEquals("Cancel", cancel.title)
        cancel.actionIntent.send()
        device.awaitItem(id) { it.state == TransferState.CANCELLED }
        device.waitForService(isRunning = false)
        device.waitUntil("No notification") { shown() == null }
        assertFalse(device.holdsWakeLock)
    }

    /** Android calls this limit "timeout". It exists since Android 15. */
    @Test
    fun transfersPauseAtTheTimeLimitAndContinueWhenTheAppOpens() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
        device.shell("device_config put $LIMIT 60000")
        try {
            val file = BigFile(200L * BigFile.BLOCK, pause = 1_000)
            val id = download(file)
            awaitProgress(id)
            device.waitForService(isRunning = true)
            device.leaveApp()

            val paused = device.awaitItem(id, seconds = 120) { it.state != TransferState.RUNNING }
            assertEquals(TransferState.PAUSED to TransferEngine.BACKGROUND_MESSAGE, paused.state to paused.message)
            device.waitForService(isRunning = false)
            assertFalse(device.holdsWakeLock)
            // Android would close the app ten seconds after the limit if the service were still there.
            delay(15_000)
            assertEquals(paused, device.awaitItem(id) { true })

            file.pause = 0
            device.openApp()
            val item = device.awaitItem(id, seconds = 120) { !it.state.isUnfinished }
            assertEquals(TransferState.COMPLETED, item.state)
            assertEquals("Continued, not started again", 2, file.requestedStarts.size)
            assertTrue(file.requestedStarts.last() > 0)
            device.waitForService(isRunning = false)
            device.checkAndDelete(item, file)
        } finally {
            device.shell("device_config delete $LIMIT")
        }
    }

    private companion object {
        const val LIMIT = "activity_manager data_sync_fgs_timeout_duration"
    }
}
