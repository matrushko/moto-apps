package com.matrushko.motoscreen

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class BrightnessLevel(val value: Float, val label: String) {
    MAX(1.0f, "100%"),
    MID(0.5f, "50%"),
    LOW(0.15f, "15%"),
    AUTO(-1.0f, "Auto");

    fun next(): BrightnessLevel = when (this) {
        MAX -> MID
        MID -> LOW
        LOW -> AUTO
        AUTO -> MAX
    }

    companion object {
        fun fromName(name: String?): BrightnessLevel =
            entries.firstOrNull { it.name == name } ?: MAX
    }
}

enum class WakeGesture {
    DOUBLE_TAP,
    LONG_PRESS;

    companion object {
        fun fromName(name: String?): WakeGesture =
            entries.firstOrNull { it.name == name } ?: DOUBLE_TAP
    }
}

enum class NavApp(val displayName: String) {
    GOOGLE_MAPS("Google Maps"),
    WAZE("Waze");

    companion object {
        fun fromName(name: String?): NavApp =
            entries.firstOrNull { it.name == name } ?: GOOGLE_MAPS
    }
}

data class FavoriteDest(val label: String, val address: String)

object MotoState {
    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var isBlackoutActive: Boolean = false
        private set

    @Volatile
    var currentBrightness: BrightnessLevel = BrightnessLevel.MAX
        private set

    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.add(listener) }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    fun update(
        running: Boolean = isRunning,
        blackout: Boolean = isBlackoutActive,
        brightness: BrightnessLevel = currentBrightness
    ) {
        isRunning = running
        isBlackoutActive = blackout
        currentBrightness = brightness
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { it.invoke() }
    }
}

class MotoPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("moto_screen_prefs", Context.MODE_PRIVATE)

    var maxBrightnessOnStart: Boolean
        get() = prefs.getBoolean(KEY_MAX_BRIGHTNESS_ON_START, true)
        set(value) = prefs.edit().putBoolean(KEY_MAX_BRIGHTNESS_ON_START, value).apply()

    var brightnessLevel: BrightnessLevel
        get() = BrightnessLevel.fromName(prefs.getString(KEY_BRIGHTNESS_LEVEL, BrightnessLevel.MAX.name))
        set(value) = prefs.edit().putString(KEY_BRIGHTNESS_LEVEL, value.name).apply()

    var showFloatingPill: Boolean
        get() = prefs.getBoolean(KEY_SHOW_FLOATING, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_FLOATING, value).apply()

    var wakeGesture: WakeGesture
        get() = WakeGesture.fromName(prefs.getString(KEY_WAKE_GESTURE, WakeGesture.DOUBLE_TAP.name))
        set(value) = prefs.edit().putString(KEY_WAKE_GESTURE, value.name).apply()

    var navApp: NavApp
        get() = NavApp.fromName(prefs.getString(KEY_NAV_APP, NavApp.GOOGLE_MAPS.name))
        set(value) = prefs.edit().putString(KEY_NAV_APP, value.name).apply()

    var floatingOnRight: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_RIGHT, true)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_RIGHT, value).apply()

    var floatingY: Int
        get() = prefs.getInt(KEY_FLOATING_Y, 360)
        set(value) = prefs.edit().putInt(KEY_FLOATING_Y, value).apply()

    fun getFavorites(): List<FavoriteDest> {
        val raw = prefs.getString(KEY_FAVORITES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(FavoriteDest(obj.getString("label"), obj.getString("address")))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveFavorites(list: List<FavoriteDest>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().apply {
                put("label", it.label)
                put("address", it.address)
            })
        }
        prefs.edit().putString(KEY_FAVORITES, arr.toString()).apply()
    }

    companion object {
        private const val KEY_MAX_BRIGHTNESS_ON_START = "max_brightness_on_start"
        private const val KEY_BRIGHTNESS_LEVEL = "brightness_level"
        private const val KEY_SHOW_FLOATING = "show_floating"
        private const val KEY_WAKE_GESTURE = "wake_gesture"
        private const val KEY_NAV_APP = "nav_app"
        private const val KEY_FLOATING_RIGHT = "floating_right"
        private const val KEY_FLOATING_Y = "floating_y"
        private const val KEY_FAVORITES = "favorites_json"
    }
}
