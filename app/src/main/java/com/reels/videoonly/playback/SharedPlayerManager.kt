package com.reels.videoonly.playback

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import com.reels.videoonly.data.AppDatabase
import com.reels.videoonly.data.VideoEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Holds an active ExoPlayer instance across PlayerActivity and MainActivity
 * so swiping back from fullscreen transitions smoothly into a bottom mini-player.
 */
object SharedPlayerManager {
    var player: ExoPlayer? = null
    var currentVideo: VideoEntity? = null
    var isMiniPlayerActive: Boolean = false

    fun attachFullscreen(exoPlayer: ExoPlayer, video: VideoEntity) {
        if (player != null && player !== exoPlayer) {
            player?.release()
        }
        player = exoPlayer
        currentVideo = video
        isMiniPlayerActive = false
    }

    fun detachToMiniPlayer(video: VideoEntity) {
        if (player != null) {
            currentVideo = video
            isMiniPlayerActive = true
        }
    }

    fun updateVideoInfo(video: VideoEntity) {
        if (currentVideo?.id == video.id) {
            currentVideo = video
        }
    }

    fun closeMiniPlayer(context: Context) {
        val exo = player
        val video = currentVideo
        if (exo != null && video != null && exo.playbackState != androidx.media3.common.Player.STATE_ENDED) {
            val duration = exo.duration
            if (duration > 0L) {
                val position = exo.currentPosition.coerceIn(0L, duration)
                CoroutineScope(Dispatchers.IO).launch {
                    AppDatabase.getInstance(context.applicationContext).videoDao()
                        .updateProgress(video.id, positionMs = position, durationMs = duration)
                }
            }
        }
        PlaybackNotificationService.stop(context.applicationContext)
        exo?.release()
        player = null
        currentVideo = null
        isMiniPlayerActive = false
    }
}
