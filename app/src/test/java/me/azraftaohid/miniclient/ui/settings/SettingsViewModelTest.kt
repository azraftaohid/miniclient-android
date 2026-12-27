package me.azraftaohid.miniclient.ui.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.SortDirection
import me.azraftaohid.miniclient.core.SortField
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.BrowseDensity
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.ThemeMode
import me.azraftaohid.miniclient.storage.whileFull
import me.azraftaohid.miniclient.storage.withStores
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setMain() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun resetMain() = Dispatchers.resetMain()

    private fun server(id: String) =
        ServerProfile(id, name = id, address = ServerAddress(Scheme.HTTP, "nas", 8080), createdAt = 0)

    private fun test(vararg servers: ServerProfile, block: suspend (SettingsViewModel) -> Unit) = withStores { scope ->
        val serverStore = ServerStore(folder.root, folder.root, scope)
        servers.forEach { serverStore.save(it) }
        block(SettingsViewModel(SettingsStore(folder.root, folder.root, scope), serverStore))
    }

    private suspend fun SettingsViewModel.awaitSettings(expected: Settings) {
        withTimeout(5_000) { state.filterNotNull().first { it.settings == expected } }
    }

    @Test
    fun `every choice is saved and leaves the others alone`() {
        test { viewModel ->
            viewModel.setTheme(ThemeMode.DARK)
            viewModel.setSorting { it.copy(field = SortField.SIZE) }
            viewModel.setSorting { it.copy(direction = SortDirection.DESC) }
            viewModel.setBrowseDensity(BrowseDensity.COMPACT)
            viewModel.setWordWrap(true)
            viewModel.setLineNumbers(false)
            viewModel.awaitSettings(
                Settings(
                    theme = ThemeMode.DARK,
                    sorting = Sorting(SortField.SIZE, SortDirection.DESC),
                    browseDensity = BrowseDensity.COMPACT,
                    wordWrap = true,
                    lineNumbers = false,
                ),
            )
        }
    }

    @Test
    fun `a specific server is the first one until another is chosen`() {
        test(server("a"), server("b")) { viewModel ->
            viewModel.setStartup(StartupBehavior.SPECIFIC_SERVER)
            viewModel.awaitSettings(Settings(startup = StartupBehavior.SPECIFIC_SERVER, startupServerId = "a"))
            viewModel.setStartupServer("b")
            viewModel.awaitSettings(Settings(startup = StartupBehavior.SPECIFIC_SERVER, startupServerId = "b"))
            viewModel.setStartup(StartupBehavior.LAST_OPENED)
            viewModel.setStartup(StartupBehavior.SPECIFIC_SERVER)
            viewModel.awaitSettings(Settings(startup = StartupBehavior.SPECIFIC_SERVER, startupServerId = "b"))
        }
    }

    @Test
    fun `a choice that cannot be stored is reported and not made`() {
        test(server("a")) { viewModel ->
            folder.root.resolve(SettingsStore.PATH).whileFull {
                for (choose in listOf({ viewModel.setWordWrap(true) }, { viewModel.setStartup(StartupBehavior.SERVERS_TAB) })) {
                    choose()
                    runBlocking { withTimeout(5_000) { viewModel.problem.first { it == ServerError.CannotStore } } }
                    viewModel.onProblemShown()
                }
            }
            viewModel.awaitSettings(Settings())
            viewModel.setWordWrap(true)
            viewModel.awaitSettings(Settings(wordWrap = true))
            assertNull(viewModel.problem.value)
        }
    }

    @Test
    fun `without servers no server is chosen`() {
        test { viewModel ->
            viewModel.setStartup(StartupBehavior.SPECIFIC_SERVER)
            viewModel.awaitSettings(Settings(startup = StartupBehavior.SPECIFIC_SERVER))
        }
    }
}
