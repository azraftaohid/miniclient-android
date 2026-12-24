package me.azraftaohid.miniclient.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.withStores
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What opens when the app starts (`R-3`). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setMain() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun resetMain() = Dispatchers.resetMain()

    /** @param servers the IDs, with the time of the last connection */
    private fun startServer(settings: Settings, vararg servers: Pair<String, Long?>): String? = withStores { scope ->
        val files = folder.newFolder()
        val serverStore = ServerStore(files, files, scope)
        for ((id, time) in servers) {
            serverStore.save(ServerProfile(id, id, ServerAddress(Scheme.HTTP, "nas", 80), createdAt = 0, lastConnectedAt = time))
        }
        val settingsStore = SettingsStore(files, files, scope).apply { update { settings } }
        withTimeout(5_000) { AppViewModel(settingsStore, serverStore).state.filterNotNull().first() }.startServerId
    }

    @Test
    fun `the last opened server is the most recent one`() {
        val settings = Settings(startup = StartupBehavior.LAST_OPENED)
        assertEquals("b", startServer(settings, "a" to 1, "b" to 3, "c" to 2, "d" to null))
        assertEquals(null, startServer(settings, "a" to null))
        assertEquals(null, startServer(settings))
    }

    @Test
    fun `a specific server opens unless it was removed`() {
        val settings = Settings(startup = StartupBehavior.SPECIFIC_SERVER, startupServerId = "a")
        assertEquals("a", startServer(settings, "a" to 1, "b" to 3))
        assertEquals(null, startServer(settings, "b" to 3))
    }

    @Test
    fun `the server list opens if the user wants it`() {
        assertEquals(null, startServer(Settings(startup = StartupBehavior.SERVERS_TAB), "a" to 1))
    }
}
