package com.updateanything.app

import android.content.Context

object AppPrefs {
    private const val PREFS = "update_anything_settings"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_CHECK_INTERVAL_MIN = "check_interval_min"
    private const val KEY_QUIET_HOURS = "quiet_hours"
    private const val KEY_AUTO_DELETE = "auto_delete_after_install"
    private const val KEY_PREFER_SHIZUKU = "prefer_shizuku"

    fun isWifiOnly(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()
    }

    fun getCheckIntervalMinutes(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_CHECK_INTERVAL_MIN, 15L)

    fun setCheckIntervalMinutes(context: Context, minutes: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_CHECK_INTERVAL_MIN, minutes).apply()
    }

    fun isQuietHoursEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_QUIET_HOURS, false)

    fun setQuietHoursEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_QUIET_HOURS, enabled).apply()
    }

    fun isAutoDeleteEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_DELETE, true)

    fun setAutoDeleteEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_DELETE, enabled).apply()
    }

    fun isPreferShizuku(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PREFER_SHIZUKU, false)

    fun setPreferShizuku(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_PREFER_SHIZUKU, enabled).apply()
    }

    fun isCurrentlyQuietHours(hourOfDay24: Int): Boolean =
        hourOfDay24 >= 23 || hourOfDay24 < 7
}

