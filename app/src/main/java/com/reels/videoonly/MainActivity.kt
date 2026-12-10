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
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.reels.videoonly.data.AppDatabase
import com.reels.videoonly.data.AppPreferences
import com.reels.videoonly.data.VideoEntity
import com.reels.videoonly.databinding.ActivityMainBinding
import com.reels.videoonly.download.DownloadHelper
import com.reels.videoonly.extractor.VideoExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: VideoAdapter
    private var listObserverJob: Job? = null
    private var isClearingUrl = false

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
        observeVideos()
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
            onDownloadClick = { downloadVideo(it) },
            onDeleteClick = { confirmDeleteItems(listOf(it)) },
            onSelectionChanged = { selected ->
                binding.btnDeleteSelected.text = getString(R.string.btn_delete_selected, selected.size)
                binding.btnDeleteSelected.isEnabled = selected.isNotEmpty()
            },
            onLongPressItem = { item ->
                enterSelectionMode(initialId = item.id)
            }
        )
        binding.recyclerVideos.layoutManager = LinearLayoutManager(this)
        binding.recyclerVideos.adapter = adapter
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

        binding.btnSelect.setOnClickListener {
            if (adapter.isSelectionMode) {
                exitSelectionMode()
            } else {
                enterSelectionMode(initialId = null)
            }
        }

        binding.btnSelectAll.setOnClickListener {
            adapter.selectAll()
        }

        binding.btnCancelSelection.setOnClickListener {
            exitSelectionMode()
        }

        binding.btnDeleteSelected.setOnClickListener {
            val items = adapter.getSelectedItems()
            if (items.isNotEmpty()) {
                confirmDeleteItems(items)
            }
        }
    }

    private fun enterSelectionMode(initialId: Long?) {
        binding.selectionBar.visibility = View.VISIBLE
        adapter.setSelectionMode(true)
        if (initialId != null) {
            adapter.toggleSelection(initialId)
        }
    }

    private fun exitSelectionMode() {
        binding.selectionBar.visibility = View.GONE
        adapter.setSelectionMode(false)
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

    private fun downloadVideo(item: VideoEntity) {
        if (item.isDownloaded) {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.dialog_duplicate_download_title))
                .setMessage(getString(R.string.dialog_duplicate_download_message))
                .setPositiveButton(getString(R.string.dialog_download_again)) { _, _ ->
                    performDownload(item)
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
            return
        }
        performDownload(item)
    }

    private fun performDownload(item: VideoEntity) {
        lifecycleScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).videoDao()
            val directUrl = item.videoUrl ?: run {
                Toast.makeText(this@MainActivity, getString(R.string.msg_extracting), Toast.LENGTH_SHORT).show()
                val extracted = VideoExtractor.extract(applicationContext, item.sourceUrl)
                if (extracted == null) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.error_extract_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }
                dao.updateVideoMetadata(item.id, extracted.videoUrl, extracted.title, extracted.thumbnailUrl)
                extracted.videoUrl
            }

            DownloadHelper.enqueueDownload(
                context = applicationContext,
                videoId = item.id,
                videoUrl = directUrl,
                title = item.title
            )
            Toast.makeText(
                this@MainActivity,
                getString(R.string.msg_download_started),
                Toast.LENGTH_SHORT
            ).show()
        }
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
            if (adapter.isSelectionMode) {
                exitSelectionMode()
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
