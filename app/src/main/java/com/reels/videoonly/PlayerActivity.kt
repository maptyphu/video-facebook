package com.reels.videoonly

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import java.util.Locale
import kotlin.math.roundToInt
import com.reels.videoonly.data.AppDatabase
import com.reels.videoonly.data.AppPreferences
import com.reels.videoonly.data.VideoEntity
import com.reels.videoonly.databinding.ActivityPlayerBinding
import com.reels.videoonly.extractor.VideoExtractor
import com.reels.videoonly.playback.PlaybackNotificationService
import com.reels.videoonly.playback.SharedPlayerManager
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
    private var activePlayerListener: Player.Listener? = null
    private var videoId: Long = -1L
    private var currentItem: VideoEntity? = null
    private var isRemoved = false
    private var retriedExtraction = false

    private var isLocked = false
    private var isLongPressing = false
    private var selectedSpeed = 1.5f
    private var currentVideoWidth = 0
    private var currentVideoHeight = 0

    private var seekAccumulatorSeconds = 0
    private var lastSeekDirection = 0
    private var lastDoubleTapTimeMs = 0L

    private val handler = Handler(Looper.getMainLooper())

    private val notificationActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                PlaybackNotificationService.ACTION_TOGGLE_PLAY -> {
                    val exo = player ?: return
                    if (exo.isPlaying) {
                        exo.pause()
                    } else {
                        exo.play()
                    }
                }
                PlaybackNotificationService.ACTION_CLOSE_PLAYER -> {
                    saveProgressAsync()
                    SharedPlayerManager.closeMiniPlayer(applicationContext)
                    player = null
                    finish()
                }
            }
        }
    }

    private val hideUnlockButtonRunnable = Runnable {
        binding.btnUnlock.visibility = View.GONE
    }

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

        val filter = IntentFilter().apply {
            addAction(PlaybackNotificationService.ACTION_TOGGLE_PLAY)
            addAction(PlaybackNotificationService.ACTION_CLOSE_PLAYER)
        }
        ContextCompat.registerReceiver(
            this,
            notificationActionReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isLocked) {
                    showUnlockButtonTemporarily()
                    Toast.makeText(
                        this@PlayerActivity,
                        getString(R.string.msg_screen_locked),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    minimizeToMiniPlayer()
                }
            }
        })

        setupTopBar()
        setupPlayerGestures()
        handleIntentVideo(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val incomingId = intent.getLongExtra(EXTRA_VIDEO_ID, -1L)
        if (incomingId != SharedPlayerManager.currentVideo?.id) {
            SharedPlayerManager.isMiniPlayerActive = false
            saveProgressAsync()
            releasePlayer()
        }
        handleIntentVideo(intent)
    }

    private fun handleIntentVideo(incoming: Intent?) {
        val newId = incoming?.getLongExtra(EXTRA_VIDEO_ID, -1L) ?: -1L
        if (newId == -1L) {
            finish()
            return
        }
        videoId = newId
        isRemoved = false
        retriedExtraction = false
        selectedSpeed = AppPreferences.getPlaybackSpeed(this)
        binding.btnSpeed.text = formatSpeedLabel(selectedSpeed)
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
                if (isLocked || isInPictureInPictureMode) {
                    binding.topOverlay.visibility = View.GONE
                } else {
                    binding.topOverlay.visibility = visibility
                }
            }
        )
        binding.btnBack.setOnClickListener { minimizeToMiniPlayer() }
        binding.btnPip.setOnClickListener { enterPipMode() }
        binding.btnQuality.setOnClickListener { showQualityDialog() }
        binding.btnSpeed.setOnClickListener { showSpeedDialog() }
        binding.btnLock.setOnClickListener { toggleChildLock(true) }
        binding.btnUnlock.setOnClickListener { toggleChildLock(false) }
    }

    private fun toggleChildLock(lock: Boolean) {
        isLocked = lock
        handler.removeCallbacks(hideUnlockButtonRunnable)
        if (lock) {
            binding.playerView.useController = false
            binding.playerView.hideController()
            binding.topOverlay.visibility = View.GONE
            showUnlockButtonTemporarily()
        } else {
            binding.btnUnlock.visibility = View.GONE
            binding.playerView.useController = true
            binding.playerView.showController()
        }
    }

    private fun showUnlockButtonTemporarily() {
        binding.btnUnlock.visibility = View.VISIBLE
        handler.removeCallbacks(hideUnlockButtonRunnable)
        handler.postDelayed(hideUnlockButtonRunnable, 2_500L)
    }

    private fun formatSpeedLabel(speed: Float): String {
        val rounded = (speed * 100f).roundToInt() / 100f
        return if ((rounded * 10f).roundToInt() * 10 == (rounded * 100f).roundToInt()) {
            String.format(Locale.US, "%.1fx", rounded)
        } else {
            String.format(Locale.US, "%.2fx", rounded)
        }
    }

    private fun applySpeed(speed: Float) {
        val clamped = ((speed * 20f).roundToInt() / 20f).coerceIn(0.25f, 3.0f)
        selectedSpeed = clamped
        AppPreferences.setPlaybackSpeed(this, clamped)
        binding.btnSpeed.text = formatSpeedLabel(clamped)
        player?.setPlaybackSpeed(clamped)
    }

    private fun showSpeedDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_speed, null)
        val tvCurrent = dialogView.findViewById<android.widget.TextView>(R.id.tvCurrentSpeed)
        val btnMinus = dialogView.findViewById<MaterialButton>(R.id.btnSpeedMinus)
        val btnPlus = dialogView.findViewById<MaterialButton>(R.id.btnSpeedPlus)
        val presets = listOf(
            dialogView.findViewById<MaterialButton>(R.id.btnSpeed100) to 1.0f,
            dialogView.findViewById<MaterialButton>(R.id.btnSpeed125) to 1.25f,
            dialogView.findViewById<MaterialButton>(R.id.btnSpeed150) to 1.5f,
            dialogView.findViewById<MaterialButton>(R.id.btnSpeed175) to 1.75f,
            dialogView.findViewById<MaterialButton>(R.id.btnSpeed200) to 2.0f
        )

        fun refreshUi() {
            tvCurrent.text = String.format(Locale.US, "%.2fx", selectedSpeed)
            presets.forEach { (btn, value) ->
                val isSelected = kotlin.math.abs(selectedSpeed - value) < 0.01f
                btn.alpha = if (isSelected) 1.0f else 0.7f
                btn.strokeWidth = if (isSelected) 3 else 0
            }
        }

        refreshUi()

        btnMinus.setOnClickListener {
            applySpeed(selectedSpeed - 0.05f)
            refreshUi()
        }
        btnPlus.setOnClickListener {
            applySpeed(selectedSpeed + 0.05f)
            refreshUi()
        }
        presets.forEach { (btn, value) ->
            btn.setOnClickListener {
                applySpeed(value)
                refreshUi()
            }
        }

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_speed_title))
            .setView(dialogView)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showQualityDialog() {
        val exo = player ?: return
        data class QualityOption(
            val label: String,
            val height: Int,
            val override: TrackSelectionOverride?
        )

        val options = mutableListOf(
            QualityOption(getString(R.string.quality_auto), 0, null)
        )
        val seenHeights = mutableSetOf<Int>()
        var currentSelectedHeight = 0

        for (group in exo.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val h = format.height
                if (h > 0 && seenHeights.add(h)) {
                    val fps = if (format.frameRate > 0f) " ${format.frameRate.toInt()}fps" else ""
                    options.add(
                        QualityOption(
                            label = "${h}p$fps",
                            height = h,
                            override = TrackSelectionOverride(group.mediaTrackGroup, i)
                        )
                    )
                }
                if (group.isTrackSelected(i) && exo.trackSelectionParameters.overrides.isNotEmpty() && h > 0) {
                    currentSelectedHeight = h
                }
            }
        }

        val sorted = listOf(options.first()) + options.drop(1).sortedByDescending { it.height }
        val labels = sorted.map { it.label }.toTypedArray()
        val checkedIdx = sorted.indexOfFirst { it.height == currentSelectedHeight }.coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_quality_title))
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                val chosen = sorted[which]
                val builder = exo.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                if (chosen.override != null) {
                    builder.addOverride(chosen.override)
                }
                exo.trackSelectionParameters = builder.build()
                dialog.dismiss()
            }
            .show()
    }

    private fun enterPipMode() {
        if (isLocked) return
        val builder = PictureInPictureParams.Builder()
            .setActions(emptyList())

        if (currentVideoWidth > 0 && currentVideoHeight > 0) {
            val ratio = currentVideoWidth.toFloat() / currentVideoHeight.toFloat()
            val clamped = ratio.coerceIn(1f / 2.39f, 2.39f)
            val w = (clamped * 1000).toInt().coerceAtLeast(1)
            builder.setAspectRatio(Rational(w, 1000))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(true)
        }
        enterPictureInPictureMode(builder.build())
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isLocked && player?.isPlaying == true) {
            enterPipMode()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.topOverlay.visibility = View.GONE
            binding.btnUnlock.visibility = View.GONE
            binding.speedIndicator.visibility = View.GONE
            binding.seekLeftIndicator.visibility = View.GONE
            binding.seekRightIndicator.visibility = View.GONE
            binding.playerView.useController = false
            binding.playerView.hideController()
        } else {
            binding.playerView.useController = !isLocked
            if (!isLocked) {
                binding.playerView.showController()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPlayerGestures() {
        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (isLocked) {
                        showUnlockButtonTemporarily()
                        return true
                    }
                    if (binding.playerView.isControllerFullyVisible) {
                        binding.playerView.hideController()
                    } else {
                        binding.playerView.showController()
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (isLocked) return true
                    val direction = if (e.x < binding.playerView.width / 2f) -1 else 1
                    performAccumulativeSeek(direction)
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    if (isLocked) return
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
                player?.setPlaybackSpeed(selectedSpeed)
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

            val existingExo = SharedPlayerManager.player
            val existingVideo = SharedPlayerManager.currentVideo
            if (existingExo != null && existingVideo?.id == item.id) {
                SharedPlayerManager.attachFullscreen(existingExo, item)
                attachPlayerInstance(existingExo, item)
                return@launch
            }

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

            AppDatabase.getInstance(applicationContext).videoDao().updateVideoMetadata(
                id = item.id,
                videoUrl = extracted.videoUrl,
                title = extracted.title,
                thumbnailUrl = extracted.thumbnailUrl
            )
            currentItem = item.copy(
                videoUrl = extracted.videoUrl,
                title = extracted.title ?: item.title,
                thumbnailUrl = extracted.thumbnailUrl ?: item.thumbnailUrl
            )
            startPlayback(extracted.videoUrl, item.positionMs)
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun startPlayback(mediaUri: String, resumePositionMs: Long) {
        releasePlayer()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(VideoExtractor.MOBILE_USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .apply {
                val srcLower = currentItem?.sourceUrl?.lowercase().orEmpty()
                if (srcLower.contains("tiktok")) {
                    setDefaultRequestProperties(mapOf("Referer" to "https://www.tiktok.com/"))
                } else if (srcLower.contains("facebook") || srcLower.contains("fb.")) {
                    setDefaultRequestProperties(mapOf("Referer" to "https://www.facebook.com/"))
                }
            }
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttributes, true)
            .build()
        currentItem?.let { SharedPlayerManager.attachFullscreen(exo, it) }
        exo.setMediaItem(MediaItem.fromUri(mediaUri))
        if (resumePositionMs > 0L) {
            exo.seekTo(resumePositionMs)
        }
        attachPlayerInstance(exo, currentItem)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun attachPlayerInstance(exo: ExoPlayer, item: VideoEntity?) {
        player = exo
        binding.playerView.player = exo
        exo.setPlaybackSpeed(selectedSpeed)

        val vs = exo.videoSize
        if (vs.width > 0 && vs.height > 0) {
            currentVideoWidth = vs.width
            currentVideoHeight = vs.height
            applyOrientationForVideo(vs.width, vs.height)
        }

        activePlayerListener?.let { exo.removeListener(it) }
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                currentVideoWidth = videoSize.width
                currentVideoHeight = videoSize.height
                applyOrientationForVideo(videoSize.width, videoSize.height)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isRemoved) {
                    PlaybackNotificationService.update(
                        applicationContext,
                        isPlaying = isPlaying,
                        title = currentItem?.title
                    )
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    onPlaybackEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val cur = currentItem ?: return
                val isPlayingOffline = cur.isDownloaded &&
                    !cur.localPath.isNullOrBlank() &&
                    isLocalUriAccessible(cur.localPath)

                if (!retriedExtraction && !isPlayingOffline) {
                    retriedExtraction = true
                    releasePlayer()
                    extractAndPlay(cur.copy(videoUrl = null))
                } else {
                    Toast.makeText(
                        this@PlayerActivity,
                        getString(R.string.error_playback_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        activePlayerListener = listener
        exo.addListener(listener)

        PlaybackNotificationService.update(
            applicationContext,
            isPlaying = exo.isPlaying || exo.playWhenReady,
            title = item?.title ?: currentItem?.title
        )
        handler.removeCallbacks(progressSaverRunnable)
        handler.postDelayed(progressSaverRunnable, PROGRESS_SAVE_INTERVAL_MS)
    }

    private fun minimizeToMiniPlayer() {
        val exo = player
        val item = currentItem
        if (exo != null && item != null && !isRemoved && !isInPictureInPictureMode) {
            saveProgressAsync()
            activePlayerListener?.let { exo.removeListener(it) }
            activePlayerListener = null
            binding.playerView.player = null
            player = null
            SharedPlayerManager.detachToMiniPlayer(item)
            if (isTaskRoot) {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                )
            }
            finish()
        } else {
            finish()
        }
    }

    private fun applyOrientationForVideo(width: Int, height: Int) {
        if (!AppPreferences.isAutoRotateByVideoEnabled(this)) return
        val target = if (width > height) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        if (requestedOrientation != target) {
            requestedOrientation = target
        }
    }

    private fun onPlaybackEnded() {
        handler.removeCallbacks(progressSaverRunnable)
        PlaybackNotificationService.stop(applicationContext)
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

    private fun releasePlayer() {
        handler.removeCallbacks(progressSaverRunnable)
        handler.removeCallbacks(hideSeekOverlayRunnable)
        handler.removeCallbacks(hideUnlockButtonRunnable)
        activePlayerListener?.let { player?.removeListener(it) }
        activePlayerListener = null
        binding.playerView.player = null
        if (!SharedPlayerManager.isMiniPlayerActive) {
            PlaybackNotificationService.stop(applicationContext)
            player?.release()
            if (SharedPlayerManager.player === player) {
                SharedPlayerManager.player = null
                SharedPlayerManager.currentVideo = null
            }
        }
        player = null
    }

    override fun onPause() {
        super.onPause()
        saveProgressAsync()
        // Do NOT pause player here so background audio continues playing when screen turns off or user leaves app
    }

    override fun onStop() {
        super.onStop()
        saveProgressAsync()
        handler.removeCallbacks(progressSaverRunnable)
        // Keep playing audio in background
    }

    override fun onStart() {
        super.onStart()
        if (player != null) {
            handler.removeCallbacks(progressSaverRunnable)
            handler.postDelayed(progressSaverRunnable, PROGRESS_SAVE_INTERVAL_MS)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(notificationActionReceiver)
        } catch (_: Throwable) {
        }
        releasePlayer()
        super.onDestroy()
    }
}
