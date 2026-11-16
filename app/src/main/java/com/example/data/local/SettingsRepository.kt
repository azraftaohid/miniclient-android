package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.SortMethod
import com.example.data.model.SortOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeMode(val label: String) {
    SYSTEM("System Default"),
    LIGHT("Squirrel Light"),
    DARK("Ayu Dark")
}

enum class StartupBehavior(val label: String) {
    LAST_OPENED("Last Opened Endpoint"),
    SPECIFIC_ENDPOINT("Specific Endpoint"),
    CONNECT_TAB("Connect Tab")
}

data class UserSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val startupBehavior: StartupBehavior = StartupBehavior.LAST_OPENED,
    val startupEndpointId: Long = 0L,
    val defaultSortMethod: SortMethod = SortMethod.NAME,
    val defaultSortOrder: SortOrder = SortOrder.ASC,
    val dirsFirst: Boolean = true,
    val wordWrapInViewer: Boolean = false,
    val showLineNumbers: Boolean = true
)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "miniclient_settings")

class SettingsRepository(private val context: Context) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val STARTUP_BEHAVIOR = stringPreferencesKey("startup_behavior")
        val STARTUP_ENDPOINT_ID = longPreferencesKey("startup_endpoint_id")
        val SORT_METHOD = stringPreferencesKey("sort_method")
        val SORT_ORDER = stringPreferencesKey("sort_order")
        val DIRS_FIRST = booleanPreferencesKey("dirs_first")
        val WORD_WRAP = booleanPreferencesKey("word_wrap")
        val LINE_NUMBERS = booleanPreferencesKey("line_numbers")
    }

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        UserSettings(
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.SYSTEM,
            startupBehavior = prefs[Keys.STARTUP_BEHAVIOR]?.let { runCatching { StartupBehavior.valueOf(it) }.getOrNull() }
                ?: StartupBehavior.LAST_OPENED,
            startupEndpointId = prefs[Keys.STARTUP_ENDPOINT_ID] ?: 0L,
            defaultSortMethod = prefs[Keys.SORT_METHOD]?.let { runCatching { SortMethod.valueOf(it) }.getOrNull() }
                ?: SortMethod.NAME,
            defaultSortOrder = prefs[Keys.SORT_ORDER]?.let { runCatching { SortOrder.valueOf(it) }.getOrNull() }
                ?: SortOrder.ASC,
            dirsFirst = prefs[Keys.DIRS_FIRST] ?: true,
            wordWrapInViewer = prefs[Keys.WORD_WRAP] ?: false,
            showLineNumbers = prefs[Keys.LINE_NUMBERS] ?: true
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setStartupBehavior(behavior: StartupBehavior, fallbackEndpointId: Long? = null) {
        context.dataStore.edit { prefs ->
            prefs[Keys.STARTUP_BEHAVIOR] = behavior.name
            if (fallbackEndpointId != null && (prefs[Keys.STARTUP_ENDPOINT_ID] ?: 0L) == 0L) {
                prefs[Keys.STARTUP_ENDPOINT_ID] = fallbackEndpointId
            }
        }
    }

    suspend fun setStartupEndpointId(endpointId: Long) {
        context.dataStore.edit { it[Keys.STARTUP_ENDPOINT_ID] = endpointId }
    }

    suspend fun setDefaultSort(method: SortMethod, order: SortOrder) {
        context.dataStore.edit {
            it[Keys.SORT_METHOD] = method.name
            it[Keys.SORT_ORDER] = order.name
        }
    }

    suspend fun setDirsFirst(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DIRS_FIRST] = enabled }
    }

    suspend fun setWordWrap(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WORD_WRAP] = enabled }
    }

    suspend fun setLineNumbers(enabled: Boolean) {
        context.dataStore.edit { it[Keys.LINE_NUMBERS] = enabled }
    }
}
