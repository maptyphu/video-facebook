package com.reels.videoonly

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.recyclerview.widget.LinearLayoutManager
import com.reels.videoonly.data.AppDatabase
import com.reels.videoonly.data.AppPreferences
import com.reels.videoonly.data.VideoEntity
import com.reels.videoonly.databinding.ActivityMainBinding
import com.reels.videoonly.download.DownloadHelper
import com.reels.videoonly.extractor.VideoExtractor
import com.reels.videoonly.playback.PlaybackNotificationService
import com.reels.videoonly.playback.SharedPlayerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: VideoAdapter
    private var listObserverJob: Job? = null
    private var isClearingUrl = false
    private var miniPlayerListener: Player.Listener? = null

    private val requestNotifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()
        setupRecyclerView()
        setupInputControls()
        setupTopActions()
        setupMiniPlayer()
        setupBackNavigation()
        observeVideos()
    }

    private fun setupMiniPlayer() {
        binding.miniPlayerContainer.setOnClickListener {
            val video = SharedPlayerManager.currentVideo ?: return@setOnClickListener
            openPlayer(video.id)
        }
        binding.btnMiniPlayPause.setOnClickListener {
            val exo = SharedPlayerManager.player ?: return@setOnClickListener
            if (exo.isPlaying) {
                exo.pause()
            } else {
                exo.play()
            }
        }
        binding.btnMiniClose.setOnClickListener {
            closeMiniPlayer()
        }
    }

    private fun refreshMiniPlayerUi() {
        val exo = SharedPlayerManager.player
        val video = SharedPlayerManager.currentVideo
        if (!SharedPlayerManager.isMiniPlayerActive || exo == null || video == null) {
            binding.miniPlayerContainer.visibility = View.GONE
            binding.miniPlayerView.player = null
            return
        }
        binding.miniPlayerContainer.visibility = View.VISIBLE
        binding.miniPlayerView.player = exo
        binding.tvMiniTitle.text = video.title?.takeIf { it.isNotBlank() }
            ?: "Video Facebook #${video.id}"
        updateMiniPlayPauseState(exo.isPlaying)

        miniPlayerListener?.let { exo.removeListener(it) }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateMiniPlayPauseState(isPlaying)
                PlaybackNotificationService.update(
                    applicationContext,
                    isPlaying = isPlaying,
                    title = SharedPlayerManager.currentVideo?.title
                )
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    updateMiniPlayPauseState(false)
                }
            }
        }
        miniPlayerListener = listener
        exo.addListener(listener)
    }

    private fun updateMiniPlayPauseState(isPlaying: Boolean) {
        binding.btnMiniPlayPause.setImageResource(
            if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        binding.tvMiniStatus.text = getString(
            if (isPlaying) R.string.mini_player_playing else R.string.mini_player_paused
        )
    }

    private fun closeMiniPlayer() {
        miniPlayerListener?.let { listener ->
            SharedPlayerManager.player?.removeListener(listener)
        }
        miniPlayerListener = null
        binding.miniPlayerView.player = null
        binding.miniPlayerContainer.visibility = View.GONE
        SharedPlayerManager.closeMiniPlayer(applicationContext)
    }

    override fun onResume() {
        super.onResume()
        refreshMiniPlayerUi()
    }

    override fun onPause() {
        super.onPause()
        miniPlayerListener?.let { listener ->
            SharedPlayerManager.player?.removeListener(listener)
        }
        miniPlayerListener = null
        binding.miniPlayerView.player = null
    }

    override fun onDestroy() {
        if (isFinishing) {
            closeMiniPlayer()
        }
        super.onDestroy()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::adapter.isInitialized && adapter.isInSelectionMode()) {
                    adapter.clearSelection()
            if (items.any { it.id == SharedPlayerManager.currentVideo?.id }) {
                closeMiniPlayer()
            }
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            AppPreferences.isNotificationControlsEnabled(this) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun setupRecyclerView() {
        adapter = VideoAdapter(
            onPlayClick = { openPlayer(it.id) },
            onRenameClick = { showRenameDialog(it) },
            onSelectionChanged = { isSelectionMode, selected ->
                updateSelectionButtons(isSelectionMode, selected.size)
            }
        )
        binding.recyclerVideos.layoutManager = LinearLayoutManager(this)
        binding.recyclerVideos.adapter = adapter
        updateSelectionButtons(false, 0)
    }

    private fun updateSelectionButtons(isSelectionMode: Boolean, count: Int) {
        if (isSelectionMode) {
            binding.btnSelectVideos.visibility = View.GONE
            binding.btnDownloadSelected.visibility = View.VISIBLE
            binding.btnDeleteSelected.visibility = View.VISIBLE
            binding.selectionBar.visibility = View.VISIBLE
            if (count > 0) {
                binding.btnDownloadSelected.text = getString(R.string.btn_download_count, count)
                binding.btnDeleteSelected.text = getString(R.string.btn_delete_selected, count)
            } else {
                binding.btnDownloadSelected.text = getString(R.string.btn_download_action)
                binding.btnDeleteSelected.text = getString(R.string.btn_delete_action)
            }
        } else {
            binding.btnSelectVideos.visibility = View.VISIBLE
            binding.btnDownloadSelected.visibility = View.GONE
            binding.btnDeleteSelected.visibility = View.GONE
            binding.selectionBar.visibility = View.GONE
            binding.btnDownloadSelected.text = getString(R.string.btn_download_action)
            binding.btnDeleteSelected.text = getString(R.string.btn_delete_action)
        }
    }

    private fun showRenameDialog(item: VideoEntity) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 20, 56, 0)
        }
        val input = EditText(this).apply {
            hint = getString(R.string.hint_video_name)
            setText(item.title.orEmpty())
            setSelection(text?.length ?: 0)
            isSingleLine = false
            maxLines = 3
        }
        container.addView(input)

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_rename_title))
            .setView(container)
            .setPositiveButton(getString(R.string.btn_save)) { _, _ ->
                val newTitle = input.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        AppDatabase.getInstance(applicationContext)
                            .videoDao()
                            .updateTitle(item.id, newTitle)
                    }
                    if (SharedPlayerManager.currentVideo?.id == item.id) {
                        SharedPlayerManager.updateVideoInfo(item.copy(title = newTitle))
                        if (binding.miniPlayerContainer.visibility == View.VISIBLE) {
                            binding.tvMiniTitle.text = newTitle ?: "Video Facebook #${item.id}"
                        }
                    }
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.msg_video_renamed),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun setupInputControls() {
        binding.btnPaste.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            val url = VideoExtractor.extractFirstUrl(clipText)
            if (url != null) {
                addAndAutoPlay(url)
            } else {
                Toast.makeText(this, getString(R.string.msg_clipboard_empty), Toast.LENGTH_SHORT).show()
            }
        }

        binding.etUrl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isClearingUrl) return
                val text = s?.toString() ?: return
                val url = VideoExtractor.extractFirstUrl(text) ?: return
                isClearingUrl = true
                binding.etUrl.text?.clear()
                isClearingUrl = false
                addAndAutoPlay(url)
            }
        })
    }

    private fun addAndAutoPlay(url: String) {
        lifecycleScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).videoDao()
            val existing = dao.getBySourceUrl(url)
            val id = existing?.id ?: dao.insert(VideoEntity(sourceUrl = url))
            openPlayer(id)
        }
    }

    private fun setupTopActions() {
        updateSortButtonText()
        binding.btnSort.setOnClickListener {
            val current = AppPreferences.isSortNewestFirst(this)
            AppPreferences.setSortNewestFirst(this, !current)
            updateSortButtonText()
            observeVideos()
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnSelectVideos.setOnClickListener {
            adapter.enterSelectionMode()
        }

        binding.btnSelectAll.setOnClickListener {
            adapter.selectAll()
        }

        binding.btnCancelSelection.setOnClickListener {
            adapter.clearSelection()
            if (items.any { it.id == SharedPlayerManager.currentVideo?.id }) {
                closeMiniPlayer()
            }
        }

        binding.btnDownloadSelected.setOnClickListener {
            val items = adapter.getSelectedItems()
            if (items.isEmpty()) {
                Toast.makeText(this, getString(R.string.msg_select_at_least_one), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prepareAndConfirmDownloads(items)
        }

        binding.btnDeleteSelected.setOnClickListener {
            val items = adapter.getSelectedItems()
            if (items.isEmpty()) {
                Toast.makeText(this, getString(R.string.msg_select_at_least_one), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            confirmDeleteItems(items)
        }
    }

    private fun updateSortButtonText() {
        val newest = AppPreferences.isSortNewestFirst(this)
        binding.btnSort.text = getString(
            if (newest) R.string.sort_newest else R.string.sort_oldest
        )
    }

    private fun observeVideos() {
        listObserverJob?.cancel()
        val dao = AppDatabase.getInstance(applicationContext).videoDao()
        val newest = AppPreferences.isSortNewestFirst(this)
        val flow = if (newest) dao.observeAllNewestFirst() else dao.observeAllOldestFirst()
        listObserverJob = lifecycleScope.launch {
            flow.collectLatest { items ->
                adapter.submitList(items)
                binding.tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun openPlayer(videoId: Long) {
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_VIDEO_ID, videoId)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }

    private data class ResolvedDownload(
        val item: VideoEntity,
        val directUrl: String?,
        val title: String,
        val sizeBytes: Long
    )

    private fun prepareAndConfirmDownloads(items: List<VideoEntity>) {
        val progressDialog = AlertDialog.Builder(this)
            .setMessage(getString(R.string.msg_checking_video_info))
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).videoDao()
            val resolvedList = items.map { item ->
                var directUrl = item.videoUrl
                var title = item.title
                if (directUrl.isNullOrBlank()) {
                    val extracted = VideoExtractor.extract(applicationContext, item.sourceUrl)
                    if (extracted != null) {
                        directUrl = extracted.videoUrl
                        title = extracted.title ?: title
                        dao.updateVideoMetadata(
                            item.id,
                            extracted.videoUrl,
                            extracted.title,
                            extracted.thumbnailUrl
                        )
                    }
                }
                val sizeBytes = if (!directUrl.isNullOrBlank()) {
                    withContext(Dispatchers.IO) { fetchContentLength(directUrl) }
                } else {
                    -1L
                }
                ResolvedDownload(
                    item = item,
                    directUrl = directUrl,
                    title = title?.takeIf { it.isNotBlank() } ?: "Video Facebook #${item.id}",
                    sizeBytes = sizeBytes
                )
            }

            if (isFinishing || isDestroyed) return@launch
            progressDialog.dismiss()

            val validDownloads = resolvedList.filter { !it.directUrl.isNullOrBlank() }
            if (validDownloads.isEmpty()) {
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.error_extract_failed),
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            val summaryBuilder = StringBuilder()
            var totalBytes = 0L
            var hasUnknown = false
            validDownloads.forEach { res ->
                val sizeLabel = if (res.sizeBytes > 0L) {
                    totalBytes += res.sizeBytes
                    formatFileSize(res.sizeBytes)
                } else {
                    hasUnknown = true
                    getString(R.string.size_unknown)
                }
                val downloadedTag = if (res.item.isDownloaded) " (${getString(R.string.badge_offline)})" else ""
                summaryBuilder.append("• ${res.title}$downloadedTag\n   $sizeLabel\n\n")
            }
            if (totalBytes > 0L) {
                val approxPrefix = if (hasUnknown) "~" else ""
                summaryBuilder.append("Tổng dung lượng: $approxPrefix${formatFileSize(totalBytes)}")
            }

            AlertDialog.Builder(this@MainActivity)
                .setTitle(getString(R.string.dialog_confirm_download_title, validDownloads.size))
                .setMessage(summaryBuilder.toString().trim())
                .setPositiveButton(getString(R.string.dialog_confirm_download_btn)) { _, _ ->
                    enqueueBatchDownloads(validDownloads)
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }
    }

    private fun enqueueBatchDownloads(list: List<ResolvedDownload>) {
        lifecycleScope.launch {
            list.forEach { res ->
                val url = res.directUrl ?: return@forEach
                DownloadHelper.enqueueDownload(
                    context = applicationContext,
                    videoId = res.item.id,
                    videoUrl = url,
                    title = res.title
                )
            }
            adapter.clearSelection()
            if (items.any { it.id == SharedPlayerManager.currentVideo?.id }) {
                closeMiniPlayer()
            }
            Toast.makeText(
                this@MainActivity,
                getString(R.string.msg_download_started),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun fetchContentLength(url: String): Long {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                setRequestProperty("User-Agent", VideoExtractor.MOBILE_USER_AGENT)
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
            }
            val len = conn.contentLengthLong
            conn.disconnect()
            if (len > 0L) {
                len
            } else {
                val rangeConn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", VideoExtractor.MOBILE_USER_AGENT)
                    setRequestProperty("Range", "bytes=0-0")
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    instanceFollowRedirects = true
                }
                val contentRange = rangeConn.getHeaderField("Content-Range")
                val fallbackLen = contentRange?.substringAfterLast('/')?.toLongOrNull()
                    ?: rangeConn.contentLengthLong
                rangeConn.disconnect()
                fallbackLen
            }
        } catch (_: Throwable) {
            -1L
        }
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    private fun confirmDeleteItems(items: List<VideoEntity>) {
        val hasDownloaded = items.any { it.isDownloaded && !it.localPath.isNullOrBlank() }
        var deleteFileCheckBox: CheckBox? = null

        val builder = AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_delete_title))
            .setMessage(getString(R.string.dialog_delete_message, items.size))

        if (hasDownloaded) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(56, 12, 56, 0)
            }
            val cb = CheckBox(this).apply {
                text = getString(R.string.dialog_delete_file_checkbox)
                isChecked = true
            }
            deleteFileCheckBox = cb
            container.addView(cb)
            builder.setView(container)
        }

        builder.setPositiveButton(getString(R.string.dialog_delete_confirm)) { _, _ ->
            val shouldDeleteFiles = deleteFileCheckBox?.isChecked == true
            executeDelete(items, shouldDeleteFiles)
        }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun executeDelete(items: List<VideoEntity>, deleteLocalFiles: Boolean) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                if (deleteLocalFiles) {
                    items.forEach { item ->
                        val local = item.localPath
                        if (!local.isNullOrBlank()) {
                            deleteLocalMedia(local)
                        }
                    }
                }
                AppDatabase.getInstance(applicationContext)
                    .videoDao()
                    .deleteByIds(items.map { it.id })
            }
            adapter.clearSelection()
            if (items.any { it.id == SharedPlayerManager.currentVideo?.id }) {
                closeMiniPlayer()
            }
            Toast.makeText(
                this@MainActivity,
                getString(R.string.msg_deleted_count, items.size),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun deleteLocalMedia(uriString: String) {
        try {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "file") {
                uri.path?.let { File(it).delete() }
            } else {
                contentResolver.delete(uri, null, null)
            }
        } catch (_: Throwable) {
        }
    }
}
