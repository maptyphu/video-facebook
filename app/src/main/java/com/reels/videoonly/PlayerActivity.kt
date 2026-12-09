package com.reels.videoonly

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.reels.videoonly.data.AppDatabase
import com.reels.videoonly.data.AppPreferences
import com.reels.videoonly.data.VideoEntity
import com.reels.videoonly.databinding.ActivityPlayerBinding
import com.reels.videoonly.download.DownloadHelper
import com.reels.videoonly.extractor.VideoExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_VIDEO_ID = "extra_video_id"
        private const val PROGRESS_SAVE_INTERVAL_MS = 2_000L
        private const val DOUBLE_TAP_WINDOW_MS = 1_200L
    }

    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private var videoId: Long = -1L
    private var currentItem: VideoEntity? = null
    private var isRemoved = false
    private var retriedExtraction = false

    private var isLongPressing = false
    private var seekAccumulatorSeconds = 0
    private var lastSeekDirection = 0
    private var lastDoubleTapTimeMs = 0L

    private val handler = Handler(Looper.getMainLooper())

    private val hideSeekOverlayRunnable = Runnable {
        binding.seekLeftIndicator.visibility = View.GONE
        binding.seekRightIndicator.visibility = View.GONE
        seekAccumulatorSeconds = 0
        lastSeekDirection = 0
    }

    private val progressSaverRunnable = object : Runnable {
        override fun run() {
            saveProgressAsync()
            handler.postDelayed(this, PROGRESS_SAVE_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveFullscreen()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        videoId = intent.getLongExtra(EXTRA_VIDEO_ID, -1L)
        if (videoId == -1L) {
            finish()
            return
        }

        setupTopBar()
        setupPlayerGestures()
        loadAndPrepareVideo()
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun setupTopBar() {
        binding.playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                binding.topOverlay.visibility = visibility
            }
        )
        binding.btnBack.setOnClickListener { finish() }
        binding.btnDownload.setOnClickListener { triggerDownload() }
        binding.btnDelete.setOnClickListener {
            isRemoved = true
            CoroutineScope(Dispatchers.IO).launch {
                AppDatabase.getInstance(applicationContext).videoDao().deleteById(videoId)
            }
            Toast.makeText(this, getString(R.string.msg_deleted), Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPlayerGestures() {
        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (binding.playerView.isControllerFullyVisible) {
                        binding.playerView.hideController()
                    } else {
                        binding.playerView.showController()
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val direction = if (e.x < binding.playerView.width / 2f) -1 else 1
                    performAccumulativeSeek(direction)
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    val exo = player ?: return
                    isLongPressing = true
                    exo.setPlaybackSpeed(2.0f)
                    binding.speedIndicator.visibility = View.VISIBLE
                }
            }
        )

        binding.playerView.setOnTouchListener { _, event ->
            val handled = gestureDetector.onTouchEvent(event)
            if ((event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL) && isLongPressing
            ) {
                isLongPressing = false
                player?.setPlaybackSpeed(1.0f)
                binding.speedIndicator.visibility = View.GONE
                return@setOnTouchListener true
            }
            handled
        }
    }

    private fun performAccumulativeSeek(direction: Int) {
        val exo = player ?: return
        val stepSeconds = AppPreferences.getSeekStepSeconds(this)
        val now = System.currentTimeMillis()

        if (now - lastDoubleTapTimeMs <= DOUBLE_TAP_WINDOW_MS && lastSeekDirection == direction) {
            seekAccumulatorSeconds += stepSeconds * direction
        } else {
            seekAccumulatorSeconds = stepSeconds * direction
        }
        lastDoubleTapTimeMs = now
        lastSeekDirection = direction

        val targetPos = (exo.currentPosition + stepSeconds * direction * 1_000L).let { pos ->
            val dur = exo.duration
            if (dur > 0L) pos.coerceIn(0L, dur) else pos.coerceAtLeast(0L)
        }
        exo.seekTo(targetPos)

        if (direction > 0) {
            binding.seekLeftIndicator.visibility = View.GONE
            binding.seekRightIndicator.text = "+${seekAccumulatorSeconds}s"
            binding.seekRightIndicator.visibility = View.VISIBLE
        } else {
            binding.seekRightIndicator.visibility = View.GONE
            binding.seekLeftIndicator.text = "${seekAccumulatorSeconds}s"
            binding.seekLeftIndicator.visibility = View.VISIBLE
        }

        handler.removeCallbacks(hideSeekOverlayRunnable)
        handler.postDelayed(hideSeekOverlayRunnable, DOUBLE_TAP_WINDOW_MS)
    }

    private fun loadAndPrepareVideo() {
        lifecycleScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).videoDao()
            val item = dao.getById(videoId)
            if (item == null) {
                finish()
                return@launch
            }
            currentItem = item

            val localUri = item.localPath?.takeIf { item.isDownloaded && isLocalUriAccessible(it) }
            val readySrc = localUri ?: item.videoUrl

            if (!readySrc.isNullOrBlank()) {
                startPlayback(readySrc, item.positionMs)
            } else {
                extractAndPlay(item)
            }
        }
    }

    private fun isLocalUriAccessible(uriString: String): Boolean {
        return try {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "file") {
                uri.path?.let { File(it).exists() } == true
            } else {
                contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun extractAndPlay(item: VideoEntity) {
        binding.loadingOverlay.visibility = View.VISIBLE
        lifecycleScope.launch {
            val extracted = VideoExtractor.extract(applicationContext, item.sourceUrl)
            if (isFinishing || isDestroyed) return@launch
            binding.loadingOverlay.visibility = View.GONE

            if (extracted == null) {
                Toast.makeText(
                    this@PlayerActivity,
                    getString(R.string.error_extract_failed),
                    Toast.LENGTH_LONG
                ).show()
                finish()
                return@launch
            }

            AppDatabase.getInstance(applicationContext).videoDao().updateVideoUrl(
                id = item.id,
                videoUrl = extracted.videoUrl,
                title = extracted.title
            )
            currentItem = item.copy(
                videoUrl = extracted.videoUrl,
                title = extracted.title ?: item.title
            )
            startPlayback(extracted.videoUrl, item.positionMs)
        }
    }

    private fun startPlayback(mediaUri: String, resumePositionMs: Long) {
        releasePlayer()
        val exo = ExoPlayer.Builder(this).build()
        player = exo
        binding.playerView.player = exo
        exo.setMediaItem(MediaItem.fromUri(mediaUri))

        if (resumePositionMs > 0L) {
            exo.seekTo(resumePositionMs)
        }

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    onPlaybackEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val item = currentItem ?: return
                val isPlayingOffline = item.isDownloaded &&
                    !item.localPath.isNullOrBlank() &&
                    isLocalUriAccessible(item.localPath)

                if (!retriedExtraction && !isPlayingOffline) {
                    retriedExtraction = true
                    releasePlayer()
                    extractAndPlay(item.copy(videoUrl = null))
                } else {
                    Toast.makeText(
                        this@PlayerActivity,
                        getString(R.string.error_playback_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        })

        exo.prepare()
        exo.playWhenReady = true
        handler.removeCallbacks(progressSaverRunnable)
        handler.postDelayed(progressSaverRunnable, PROGRESS_SAVE_INTERVAL_MS)
    }

    private fun onPlaybackEnded() {
        handler.removeCallbacks(progressSaverRunnable)
        if (AppPreferences.isAutoDeleteEnabled(this)) {
            isRemoved = true
            CoroutineScope(Dispatchers.IO).launch {
                AppDatabase.getInstance(applicationContext).videoDao().deleteById(videoId)
            }
            Toast.makeText(this, getString(R.string.msg_auto_deleted), Toast.LENGTH_SHORT).show()
            finish()
        } else {
            val dur = player?.duration?.takeIf { it > 0L } ?: currentItem?.durationMs ?: 0L
            CoroutineScope(Dispatchers.IO).launch {
                AppDatabase.getInstance(applicationContext).videoDao()
                    .updateProgress(videoId, positionMs = 0L, durationMs = dur)
            }
        }
    }

    private fun saveProgressAsync() {
        val exo = player ?: return
        if (isRemoved || exo.playbackState == Player.STATE_ENDED) return
        val duration = exo.duration
        if (duration <= 0L) return
        val position = exo.currentPosition.coerceIn(0L, duration)
        CoroutineScope(Dispatchers.IO).launch {
            AppDatabase.getInstance(applicationContext).videoDao()
                .updateProgress(videoId, positionMs = position, durationMs = duration)
        }
    }

    private fun triggerDownload() {
        val item = currentItem
        val url = item?.videoUrl
        if (url.isNullOrBlank()) {
            Toast.makeText(this, getString(R.string.msg_wait_for_extract), Toast.LENGTH_SHORT).show()
            return
        }
        if (item.isDownloaded) {
            Toast.makeText(this, getString(R.string.msg_already_downloaded), Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            DownloadHelper.enqueueDownload(
                context = applicationContext,
                videoId = item.id,
                videoUrl = url,
                title = item.title
            )
            Toast.makeText(
                this@PlayerActivity,
                getString(R.string.msg_download_started),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun releasePlayer() {
        handler.removeCallbacks(progressSaverRunnable)
        handler.removeCallbacks(hideSeekOverlayRunnable)
        player?.release()
        player = null
    }

    override fun onPause() {
        super.onPause()
        saveProgressAsync()
        player?.pause()
    }

    override fun onStop() {
        super.onStop()
        saveProgressAsync()
        handler.removeCallbacks(progressSaverRunnable)
    }

    override fun onStart() {
        super.onStart()
        if (player != null) {
            handler.removeCallbacks(progressSaverRunnable)
            handler.postDelayed(progressSaverRunnable, PROGRESS_SAVE_INTERVAL_MS)
        }
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }
}
