package com.rkvisuals.dynamicisland

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Slider ranges, shared by the settings screen and the overlay. All values are in dp. */
object IslandLimits {
    const val X_MIN = -150
    const val X_MAX = 150
    const val Y_MIN = 0
    const val Y_MAX = 100
    const val WIDTH_MIN = 60
    const val WIDTH_MAX = 260
    const val HEIGHT_MIN = 20
    const val HEIGHT_MAX = 60
}

data class IslandSettings(
    val masterEnabled: Boolean = true,
    val autoHideWhenIdle: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val mediaEnabled: Boolean = true,
    val chargingEnabled: Boolean = true,
    val xOffsetDp: Int = 0,
    val yOffsetDp: Int = 6,
    val pillWidthDp: Int = 120,
    val pillHeightDp: Int = 34
) {
    fun coerced(): IslandSettings = copy(
        xOffsetDp = xOffsetDp.coerceIn(IslandLimits.X_MIN, IslandLimits.X_MAX),
        yOffsetDp = yOffsetDp.coerceIn(IslandLimits.Y_MIN, IslandLimits.Y_MAX),
        pillWidthDp = pillWidthDp.coerceIn(IslandLimits.WIDTH_MIN, IslandLimits.WIDTH_MAX),
        pillHeightDp = pillHeightDp.coerceIn(IslandLimits.HEIGHT_MIN, IslandLimits.HEIGHT_MAX)
    )
}

object IslandPreferences {

    private const val PREFS_NAME = "island_prefs"
    private const val KEY_MASTER = "master_enabled"
    private const val KEY_AUTO_HIDE = "auto_hide_idle"
    private const val KEY_NOTIFICATIONS = "notifications_enabled"
    private const val KEY_MEDIA = "media_enabled"
    private const val KEY_CHARGING = "charging_enabled"
    private const val KEY_X = "x_offset_dp"
    private const val KEY_Y = "y_offset_dp"
    private const val KEY_WIDTH = "pill_width_dp"
    private const val KEY_HEIGHT = "pill_height_dp"

    private var prefs: SharedPreferences? = null
    private val _settings = MutableStateFlow(IslandSettings())

    /** Live settings. The settings screen and the overlay both observe this. */
    val settings: StateFlow<IslandSettings> = _settings.asStateFlow()

    /** Safe to call many times, from any component. */
    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        val defaults = IslandSettings()
        _settings.value = IslandSettings(
            masterEnabled = p.getBoolean(KEY_MASTER, defaults.masterEnabled),
            autoHideWhenIdle = p.getBoolean(KEY_AUTO_HIDE, defaults.autoHideWhenIdle),
            notificationsEnabled = p.getBoolean(KEY_NOTIFICATIONS, defaults.notificationsEnabled),
            mediaEnabled = p.getBoolean(KEY_MEDIA, defaults.mediaEnabled),
            chargingEnabled = p.getBoolean(KEY_CHARGING, defaults.chargingEnabled),
            xOffsetDp = p.getInt(KEY_X, defaults.xOffsetDp),
            yOffsetDp = p.getInt(KEY_Y, defaults.yOffsetDp),
            pillWidthDp = p.getInt(KEY_WIDTH, defaults.pillWidthDp),
            pillHeightDp = p.getInt(KEY_HEIGHT, defaults.pillHeightDp)
        ).coerced()
    }

    /** Example: IslandPreferences.update { it.copy(xOffsetDp = 10) } */
    @Synchronized
    fun update(transform: (IslandSettings) -> IslandSettings) {
        val p = prefs ?: return
        val next = transform(_settings.value).coerced()
        _settings.value = next
        p.edit()
            .putBoolean(KEY_MASTER, next.masterEnabled)
            .putBoolean(KEY_AUTO_HIDE, next.autoHideWhenIdle)
            .putBoolean(KEY_NOTIFICATIONS, next.notificationsEnabled)
            .putBoolean(KEY_MEDIA, next.mediaEnabled)
            .putBoolean(KEY_CHARGING, next.chargingEnabled)
            .putInt(KEY_X, next.xOffsetDp)
            .putInt(KEY_Y, next.yOffsetDp)
            .putInt(KEY_WIDTH, next.pillWidthDp)
            .putInt(KEY_HEIGHT, next.pillHeightDp)
            .apply()
    }
}
