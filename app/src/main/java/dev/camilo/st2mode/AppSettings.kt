package dev.camilo.st2mode

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemePreference { System, Light, Dark }

data class SettingsPreferences(
    val connectOnOpen: Boolean = false,
    val widgetRefresh: Boolean = true,
    /** Keeps the control session open while the earbuds play audio and shows mode and battery in the status bar. */
    val liveStatus: Boolean = false,
    val theme: ThemePreference = ThemePreference.System,
    val wallpaperColors: Boolean = true,
    /** Draws every glass control with its solid fill and turns backdrop blur off. */
    val reduceTransparency: Boolean = false,
)

class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(SettingsPreferences(
        connectOnOpen = prefs.getBoolean("connect_on_open", false),
        widgetRefresh = prefs.getBoolean("widget_refresh", true),
        liveStatus = prefs.getBoolean("live_status", false),
        theme = ThemePreference.entries.firstOrNull { it.name == prefs.getString("theme", null) }
            ?: ThemePreference.System,
        wallpaperColors = prefs.getBoolean("wallpaper_colors", true),
        reduceTransparency = prefs.getBoolean("reduce_transparency", false),
    ))
    val state = mutable.asStateFlow()

    fun update(value: SettingsPreferences) {
        prefs.edit()
            .putBoolean("connect_on_open", value.connectOnOpen)
            .putBoolean("widget_refresh", value.widgetRefresh)
            .putBoolean("live_status", value.liveStatus)
            .putString("theme", value.theme.name)
            .putBoolean("wallpaper_colors", value.wallpaperColors)
            .putBoolean("reduce_transparency", value.reduceTransparency)
            .apply()
        mutable.value = value
    }
}
