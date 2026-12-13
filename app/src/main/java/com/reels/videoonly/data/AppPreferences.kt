package com.reels.videoonly.data

import android.content.Context
import androidx.core.content.edit

object AppPreferences {
    private const val PREFS_NAME = "video_facebook_prefs"
    private const val KEY_SEEK_STEP_SECONDS = "seek_step_seconds"
    private const val KEY_AUTO_DELETE = "auto_delete_on_finish"
    private const val KEY_SORT_NEWEST = "sort_newest_first"
    private const val KEY_AUTO_ROTATE_BY_VIDEO = "auto_rotate_by_video"
    private const val KEY_DOWNLOAD_LOCATION = "download_location"
    private const val KEY_NOTIFICATION_CONTROLS = "notification_controls_enabled"
    private const val KEY_PLAYBACK_SPEED = "playback_speed"

    const val DOWNLOAD_LOC_ROOT = "DOWNLOAD_ROOT"
    const val DOWNLOAD_LOC_SUBFOLDER = "DOWNLOAD_SUBFOLDER"
    const val DOWNLOAD_LOC_MOVIES = "MOVIES_SUBFOLDER"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSeekStepSeconds(context: Context): Int {
        val value = prefs(context).getInt(KEY_SEEK_STEP_SECONDS, 10)
        return if (value in listOf(10, 15, 20)) value else 10
    }

    fun setSeekStepSeconds(context: Context, seconds: Int) {
        val clamped = if (seconds in listOf(10, 15, 20)) seconds else 10
        prefs(context).edit { putInt(KEY_SEEK_STEP_SECONDS, clamped) }
    }

    fun isAutoDeleteEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_DELETE, false)

    fun setAutoDeleteEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AUTO_DELETE, enabled) }
    }

    fun isSortNewestFirst(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SORT_NEWEST, true)

    fun setSortNewestFirst(context: Context, newestFirst: Boolean) {
        prefs(context).edit { putBoolean(KEY_SORT_NEWEST, newestFirst) }
    }

    fun isAutoRotateByVideoEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_ROTATE_BY_VIDEO, true)

    fun setAutoRotateByVideoEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AUTO_ROTATE_BY_VIDEO, enabled) }
    }

    fun getDownloadLocation(context: Context): String =
        prefs(context).getString(KEY_DOWNLOAD_LOCATION, DOWNLOAD_LOC_ROOT) ?: DOWNLOAD_LOC_ROOT

    fun setDownloadLocation(context: Context, location: String) {
        prefs(context).edit { putString(KEY_DOWNLOAD_LOCATION, location) }
    }

    fun isNotificationControlsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NOTIFICATION_CONTROLS, true)

    fun setNotificationControlsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_NOTIFICATION_CONTROLS, enabled) }
    }

    fun getPlaybackSpeed(context: Context): Float {
        val speed = prefs(context).getFloat(KEY_PLAYBACK_SPEED, 1.5f)
        return speed.coerceIn(0.25f, 3.0f)
    }

    fun setPlaybackSpeed(context: Context, speed: Float) {
        val clamped = ((speed * 20f).let { kotlin.math.round(it) } / 20f).coerceIn(0.25f, 3.0f)
        prefs(context).edit { putFloat(KEY_PLAYBACK_SPEED, clamped) }
    }
}
