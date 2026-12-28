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
import me.azraftaohid.miniclient.servers.TrustedCertificateStore
import me.azraftaohid.miniclient.storage.BrowseDensity
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.ThemeMode
import me.azraftaohid.miniclient.storage.whileFull
import me.azraftaohid.miniclient.storage.withStores
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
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

    private fun test(
        vararg servers: ServerProfile,
        block: suspend (SettingsViewModel, TrustedCertificateStore) -> Unit,
    ) = withStores { scope ->
        val serverStore = ServerStore(folder.root, folder.root, scope)
        servers.forEach { serverStore.save(it) }
        val certificates = TrustedCertificateStore(folder.root, scope)
        block(SettingsViewModel(SettingsStore(folder.root, folder.root, scope), serverStore, certificates), certificates)
    }

    private suspend fun SettingsViewModel.awaitSettings(expected: Settings) {
        withTimeout(5_000) { state.filterNotNull().first { it.settings == expected } }
    }

    @Test
    fun `every choice is saved and leaves the others alone`() {
        test { viewModel, _ ->
            viewModel.setTheme(ThemeMode.DARK)
            viewModel.setSorting { it.copy(field = SortField.SIZE) }
            viewModel.setSorting { it.copy(direction = SortDirection.DESC) }
            viewModel.setHideDotfiles(true)
            viewModel.setBrowseDensity(BrowseDensity.COMPACT)
            viewModel.setWordWrap(true)
            viewModel.setLineNumbers(false)
            viewModel.setTrustUserCertificates(false)
            viewModel.awaitSettings(
                Settings(
                    theme = ThemeMode.DARK,
                    sorting = Sorting(SortField.SIZE, SortDirection.DESC),
                    hideDotfiles = true,
                    browseDensity = BrowseDensity.COMPACT,
                    wordWrap = true,
                    lineNumbers = false,
                    trustUserCertificates = false,
                ),
            )
            viewModel.setHideDotfiles(false)
            viewModel.setTrustUserCertificates(true)
            viewModel.awaitSettings(
                Settings(
                    theme = ThemeMode.DARK,
                    sorting = Sorting(SortField.SIZE, SortDirection.DESC),
                    hideDotfiles = false,
                    browseDensity = BrowseDensity.COMPACT,
                    wordWrap = true,
                    lineNumbers = false,
                    trustUserCertificates = true,
                ),
            )
        }
    }

    @Test
    fun `imported certificate count updates with the store`() {
        val ca1 = HeldCertificate.Builder().certificateAuthority(0).commonName("CA 1").build()
        val ca2 = HeldCertificate.Builder().certificateAuthority(0).commonName("CA 2").build()
        test { viewModel, certificates ->
            assertEquals(0, withTimeout(5_000) { viewModel.state.filterNotNull().first() }.trustedCertificateCount)

            certificates.add(ca1.certificate.encoded, addedAt = 1L)
            withTimeout(5_000) { viewModel.state.filterNotNull().first { it.trustedCertificateCount == 1 } }

            certificates.add(ca2.certificate.encoded, addedAt = 2L)
            withTimeout(5_000) { viewModel.state.filterNotNull().first { it.trustedCertificateCount == 2 } }

            val firstId = certificates.certificates.first().first().id
            certificates.remove(firstId)
            withTimeout(5_000) { viewModel.state.filterNotNull().first { it.trustedCertificateCount == 1 } }
        }
    }

    @Test
    fun `a specific server is the first one until another is chosen`() {
        test(server("a"), server("b")) { viewModel, _ ->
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
        test(server("a")) { viewModel, _ ->
            folder.root.resolve(SettingsStore.PATH).whileFull {
                for (
                    choose in listOf(
                        { viewModel.setWordWrap(true) },
                        { viewModel.setStartup(StartupBehavior.SERVERS_TAB) },
                        { viewModel.setHideDotfiles(true) },
                        { viewModel.setTrustUserCertificates(false) },
                    )
                ) {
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
        test { viewModel, _ ->
            viewModel.setStartup(StartupBehavior.SPECIFIC_SERVER)
            viewModel.awaitSettings(Settings(startup = StartupBehavior.SPECIFIC_SERVER))
        }
    }
}
