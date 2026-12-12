package com.akasend.app.transfer

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings as SystemSettings
import com.akasend.app.storage.Destination
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val deviceName: String,
    val destination: Destination,
    val theme: ThemeMode,
    /** Look for a new version on GitHub when the app starts (the app's only internet use). */
    val autoUpdateCheck: Boolean,
)

class SettingsStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    private fun defaultName(): String =
        runCatching { SystemSettings.Global.getString(context.contentResolver, SystemSettings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "Android phone"

    private fun read(): AppSettings {
        val tree = prefs.getString(KEY_TREE, null)?.toUri()
        return AppSettings(
            deviceName = prefs.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultName(),
            destination = if (tree != null) Destination.Folder(tree) else Destination.AppStorage,
            theme = runCatching { ThemeMode.valueOf(prefs.getString(KEY_THEME, ThemeMode.SYSTEM.name)!!) }.getOrDefault(ThemeMode.SYSTEM),
            autoUpdateCheck = prefs.getBoolean(KEY_AUTO_UPDATE, true),
        )
    }

    fun setDeviceName(name: String) {
        prefs.edit { putString(KEY_NAME, name.trim().take(40)) }; _state.value = read()
    }

    fun setDestination(d: Destination) {
        prefs.edit {
            if (d is Destination.Folder) putString(KEY_TREE, d.treeUri.toString()) else remove(KEY_TREE)
        }
        _state.value = read()
    }

    fun setTheme(t: ThemeMode) { prefs.edit { putString(KEY_THEME, t.name) }; _state.value = read() }

    fun setAutoUpdateCheck(on: Boolean) { prefs.edit { putBoolean(KEY_AUTO_UPDATE, on) }; _state.value = read() }

    /** Version that ran last time (for the "AKAsend was updated" notice); null on a fresh install. */
    fun lastRunVersion(): String? = prefs.getString(KEY_LAST_VERSION, null)
    fun setLastRunVersion(v: String) = prefs.edit { putString(KEY_LAST_VERSION, v) }

    companion object {
        private const val KEY_NAME = "device_name"
        private const val KEY_TREE = "destination_tree"
        private const val KEY_THEME = "theme"
        private const val KEY_AUTO_UPDATE = "auto_update_check"
        private const val KEY_LAST_VERSION = "last_run_version"
    }
}
