package com.reels.videoonly

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.reels.videoonly.data.AppDatabase
import com.reels.videoonly.data.AppPreferences
import com.reels.videoonly.data.VideoEntity
import com.reels.videoonly.databinding.ActivityMainBinding
import com.reels.videoonly.download.DownloadHelper
import com.reels.videoonly.extractor.VideoExtractor
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: VideoAdapter
    private var listObserverJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRecyclerView()
        setupInputControls()
        setupTopActions()
        observeVideos()
    }

    private fun setupRecyclerView() {
        adapter = VideoAdapter(
            onPlayClick = { openPlayer(it.id) },
            onDownloadClick = { downloadVideo(it) },
            onDeleteClick = { deleteVideo(it) }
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
                binding.etUrl.setText(url)
            } else {
                Toast.makeText(this, getString(R.string.msg_clipboard_empty), Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnAddAndPlay.setOnClickListener {
            val raw = binding.etUrl.text?.toString()
            val url = VideoExtractor.extractFirstUrl(raw)
            if (url == null) {
                Toast.makeText(this, getString(R.string.error_invalid_link), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.etUrl.text?.clear()
            lifecycleScope.launch {
                val dao = AppDatabase.getInstance(applicationContext).videoDao()
                val existing = dao.getBySourceUrl(url)
                val id = existing?.id ?: dao.insert(VideoEntity(sourceUrl = url))
                openPlayer(id)
            }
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
        )
    }

    private fun downloadVideo(item: VideoEntity) {
        if (item.isDownloaded) {
            Toast.makeText(this, getString(R.string.msg_already_downloaded), Toast.LENGTH_SHORT).show()
            return
        }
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
                dao.updateVideoUrl(item.id, extracted.videoUrl, extracted.title)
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

    private fun deleteVideo(item: VideoEntity) {
        lifecycleScope.launch {
            AppDatabase.getInstance(applicationContext).videoDao().deleteById(item.id)
            Toast.makeText(this@MainActivity, getString(R.string.msg_deleted), Toast.LENGTH_SHORT).show()
        }
    }
}
