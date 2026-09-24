package com.xinye.maoying.download

import android.content.Context
import androidx.media3.exoplayer.scheduler.Requirements

object DownloadPreferences {
    private const val PREFS = "maoying_download_preferences"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_QUALITY = "last_quality"

    fun isWifiOnly(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WIFI_ONLY, enabled)
            .apply()
    }

    fun lastQuality(context: Context): String =
        DownloadMedia.normalizeQuality(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_QUALITY, "720p") ?: "720p"
        )

    fun setLastQuality(context: Context, quality: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUALITY, DownloadMedia.normalizeQuality(quality))
            .apply()
    }

    fun requirements(context: Context): Requirements {
        val flags = if (isWifiOnly(context)) {
            Requirements.NETWORK_UNMETERED
        } else {
            Requirements.NETWORK
        }
        return Requirements(flags)
    }
}
