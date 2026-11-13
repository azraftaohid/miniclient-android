package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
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

data class UserSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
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
