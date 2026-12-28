package me.azraftaohid.miniclient.storage

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import me.azraftaohid.miniclient.core.Sorting

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** What the app opens when it starts. */
enum class StartupBehavior { LAST_OPENED, SPECIFIC_SERVER, SERVERS_TAB }

/** How tightly folder listings are spaced in the Browse tab. */
enum class BrowseDensity { COMPACT, DEFAULT, COMFORTABLE }

/**
 * @property startupServerId used only with [StartupBehavior.SPECIFIC_SERVER]. The server may have been deleted.
 * @property sorting how folders are sorted when they are opened
 * @property hideDotfiles whether files and folders starting with a dot are hidden in folder listings
 * @property browseDensity how tightly folder listings are spaced in the Browse tab
 * @property trustUserCertificates whether saved servers trust CA certificates installed in Android's User CA store
 */
@Serializable
data class Settings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val startup: StartupBehavior = StartupBehavior.LAST_OPENED,
    val startupServerId: String? = null,
    val sorting: Sorting = Sorting(),
    val hideDotfiles: Boolean = false,
    val browseDensity: BrowseDensity = BrowseDensity.DEFAULT,
    val wordWrap: Boolean = false,
    val lineNumbers: Boolean = true,
    val trustUserCertificates: Boolean = true,
)

/** The user's settings. They are part of backups (`INV-9`). */
class SettingsStore(files: File, noBackupFiles: File, scope: CoroutineScope = JsonStore.defaultScope()) {
    private val store = JsonStore(files.resolve(PATH), noBackupFiles, Settings.serializer(), Settings(), scope)

    val settings: Flow<Settings> = store.data

    suspend fun update(transform: (Settings) -> Settings) {
        store.update(transform)
    }

    companion object {
        /** Below the app's `filesDir`. The backup rules name it. */
        const val PATH = "datastore/settings.json"
    }
}
