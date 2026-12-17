package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

// Recover corrupt or legacy preferences to safe defaults during startup.
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "daleel_ui_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class UserPreferencesState(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val defaultRegionCode: String = "YE",
    val callerIdEnabled: Boolean = true,
    val floatingOverlayEnabled: Boolean = true,
    val showOnLockScreen: Boolean = false,
    val suppressExemptedNumbers: Boolean = true,
    val dynamicColorEnabled: Boolean = false
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DEFAULT_REGION = stringPreferencesKey("default_region")
        val CALLER_ID_ENABLED = booleanPreferencesKey("caller_id_enabled")
        val FLOATING_OVERLAY_ENABLED = booleanPreferencesKey("floating_overlay_enabled")
        val SHOW_ON_LOCK_SCREEN = booleanPreferencesKey("show_on_lock_screen")
        val SUPPRESS_EXEMPTED = booleanPreferencesKey("suppress_exempted")
        val DYNAMIC_COLOR_ENABLED = booleanPreferencesKey("dynamic_color_enabled")
    }

    val preferencesFlow: Flow<UserPreferencesState> = context.dataStore.data
        .map { prefs ->
            UserPreferencesState(
                themeMode = runCatching { prefs[Keys.THEME_MODE] }.getOrNull()?.let {
                    runCatching { ThemeMode.valueOf(it) }.getOrNull()
                } ?: ThemeMode.SYSTEM,
                defaultRegionCode = runCatching { prefs[Keys.DEFAULT_REGION] }.getOrNull() ?: "YE",
                callerIdEnabled = runCatching { prefs[Keys.CALLER_ID_ENABLED] }.getOrNull() ?: true,
                floatingOverlayEnabled = runCatching { prefs[Keys.FLOATING_OVERLAY_ENABLED] }.getOrNull() ?: true,
                showOnLockScreen = runCatching { prefs[Keys.SHOW_ON_LOCK_SCREEN] }.getOrNull() ?: false,
                suppressExemptedNumbers = runCatching { prefs[Keys.SUPPRESS_EXEMPTED] }.getOrNull() ?: true,
                dynamicColorEnabled = runCatching { prefs[Keys.DYNAMIC_COLOR_ENABLED] }.getOrNull() ?: false
            )
        }
        .catch {
            // A legacy or unreadable preference store must not terminate app startup.
            emit(UserPreferencesState())
        }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColorEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DYNAMIC_COLOR_ENABLED] = enabled }
    }

    suspend fun setDefaultRegionCode(regionCode: String) {
        context.dataStore.edit { it[Keys.DEFAULT_REGION] = regionCode.uppercase() }
    }

    suspend fun setCallerIdEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.CALLER_ID_ENABLED] = enabled }
    }

    suspend fun setFloatingOverlayEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.FLOATING_OVERLAY_ENABLED] = enabled }
    }

    suspend fun setShowOnLockScreen(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_ON_LOCK_SCREEN] = enabled }
    }

    suspend fun setSuppressExemptedNumbers(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SUPPRESS_EXEMPTED] = enabled }
    }
}
