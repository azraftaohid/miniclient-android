package me.azraftaohid.miniclient.storage

import java.io.File
import kotlinx.coroutines.flow.first
import me.azraftaohid.miniclient.core.SortDirection
import me.azraftaohid.miniclient.core.SortField
import me.azraftaohid.miniclient.core.Sorting
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val files: File get() = folder.root.resolve("files")

    private fun <T> withStore(block: suspend (SettingsStore) -> T): T =
        withStores { block(SettingsStore(files, folder.root.resolve("no_backup"), it)) }

    @Test
    fun `names are sorted from A to Z, dotfiles are shown, density is default, and user CAs are trusted by default`() {
        val settings = withStore { it.settings.first() }
        assertEquals(Sorting(SortField.NAME, SortDirection.ASC, foldersFirst = true), settings.sorting)
        assertEquals("desc", settings.sorting.toQueryParameters()["order"])
        assertEquals(false, settings.hideDotfiles)
        assertEquals(BrowseDensity.DEFAULT, settings.browseDensity)
        assertEquals(true, settings.trustUserCertificates)
    }

    @Test
    fun `settings survive a restart`() {
        val changed = Settings(
            theme = ThemeMode.DARK,
            startup = StartupBehavior.SPECIFIC_SERVER,
            startupServerId = "a",
            sorting = Sorting(SortField.DATE, SortDirection.DESC, foldersFirst = false),
            hideDotfiles = true,
            browseDensity = BrowseDensity.COMFORTABLE,
            wordWrap = true,
            lineNumbers = false,
            trustUserCertificates = false,
        )
        withStore { store -> store.update { changed } }
        assertEquals(changed, withStore { it.settings.first() })
        assertEquals(listOf(files.resolve(SettingsStore.PATH)), folder.root.allFiles())
    }

    @Test
    fun `a choice that this version does not know becomes the default, and the others stay`() {
        files.resolve(SettingsStore.PATH).apply { parentFile?.mkdirs() }
            .writeText(
                """{"theme":"SEPIA","startup":"SERVERS_TAB","sorting":{"field":"OWNER"},""" +
                    """"browseDensity":"ULTRA","wordWrap":true}""",
            )
        assertEquals(
            Settings(startup = StartupBehavior.SERVERS_TAB, browseDensity = BrowseDensity.DEFAULT, wordWrap = true),
            withStore { it.settings.first() },
        )
    }

    @Test
    fun `existing settings without hideDotfiles, browse density or trustUserCertificates use defaults`() {
        files.resolve(SettingsStore.PATH).apply { parentFile?.mkdirs() }
            .writeText("""{"theme":"DARK","wordWrap":true}""")
        assertEquals(
            Settings(
                theme = ThemeMode.DARK,
                hideDotfiles = false,
                browseDensity = BrowseDensity.DEFAULT,
                wordWrap = true,
                trustUserCertificates = true,
            ),
            withStore { it.settings.first() },
        )
    }
}
