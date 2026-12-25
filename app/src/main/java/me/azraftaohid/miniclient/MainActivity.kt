package me.azraftaohid.miniclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferNotifications
import me.azraftaohid.miniclient.transfers.TransferService
import me.azraftaohid.miniclient.ui.MiniClientUi

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val graph = (application as MiniClientApp).graph
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { keepTransfersRunning(graph.transfers) }
        }
        setContent { MiniClientUi(graph) }
    }

    /**
     * Continues what waits for the app to be opened (`A-12`), and starts the service whenever there is work. Android
     * allows that only while the app is visible, so no screen has to think of it.
     */
    private suspend fun keepTransfersRunning(transfers: TransferEngine) {
        transfers.continueUnfinished()
        TransferNotifications.hideTapNeeded(this)
        combine(transfers.hasWork, TransferService.isRunning) { hasWork, isRunning -> hasWork && !isRunning }
            .distinctUntilChanged()
            .collectLatest { isServiceMissing ->
                if (!isServiceMissing) return@collectLatest
                TransferNotifications.requestPermission(this)
                while (!TransferService.start(this)) delay(1.seconds)
            }
    }
}
