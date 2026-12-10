package com.reels.videoonly.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.reels.videoonly.R
import com.reels.videoonly.data.AppPreferences

class PlaybackNotificationService : Service() {

    companion object {
        private const val CHANNEL_ID = "video_facebook_playback"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_UPDATE = "com.reels.videoonly.NOTIF_UPDATE"
        const val ACTION_STOP_SERVICE = "com.reels.videoonly.NOTIF_STOP_SERVICE"
        const val ACTION_TOGGLE_PLAY = "com.reels.videoonly.ACTION_TOGGLE_PLAY"
        const val ACTION_CLOSE_PLAYER = "com.reels.videoonly.ACTION_CLOSE_PLAYER"

        private const val EXTRA_IS_PLAYING = "extra_is_playing"
        private const val EXTRA_TITLE = "extra_title"

        fun update(context: Context, isPlaying: Boolean, title: String?) {
            if (!AppPreferences.isNotificationControlsEnabled(context)) {
                stop(context)
                return
            }
            val intent = Intent(context, PlaybackNotificationService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_IS_PLAYING, isPlaying)
                putExtra(EXTRA_TITLE, title)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PlaybackNotificationService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AppPreferences.isNotificationControlsEnabled(this) ||
            intent?.action == ACTION_STOP_SERVICE
        ) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val isPlaying = intent?.getBooleanExtra(EXTRA_IS_PLAYING, true) ?: true
        val title = intent?.getStringExtra(EXTRA_TITLE)
        val notification = buildNotification(isPlaying, title)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(isPlaying: Boolean, videoTitle: String?): Notification {
        ensureChannel()

        val toggleIntent = Intent(ACTION_TOGGLE_PLAY).setPackage(packageName)
        val togglePending = PendingIntent.getBroadcast(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val closeIntent = Intent(ACTION_CLOSE_PLAYER).setPackage(packageName)
        val closePending = PendingIntent.getBroadcast(
            this,
            2,
            closeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseLabel = getString(
            if (isPlaying) R.string.notif_action_pause else R.string.notif_action_play
        )
        val playPauseIcon = if (isPlaying) {
            android.R.drawable.ic_media_pause
        } else {
            android.R.drawable.ic_media_play
        }

        val statusText = videoTitle?.takeIf { it.isNotBlank() }
            ?: getString(if (isPlaying) R.string.notif_playing else R.string.notif_paused)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(playPauseIcon, playPauseLabel, togglePending)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "✕ ${getString(R.string.notif_action_close)}",
                closePending
            )
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(channel)
        }
    }
}
