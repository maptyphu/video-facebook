package com.reels.videoonly

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.decode.VideoFrameDecoder
import coil.load
import com.reels.videoonly.data.VideoEntity
import com.reels.videoonly.databinding.ItemVideoBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class VideoAdapter(
    private val onPlayClick: (VideoEntity) -> Unit,
    private val onDownloadClick: (VideoEntity) -> Unit,
    private val onDeleteClick: (VideoEntity) -> Unit,
    private val onSelectionChanged: (Set<Long>) -> Unit,
    private val onLongPressItem: (VideoEntity) -> Unit
) : ListAdapter<VideoEntity, VideoAdapter.VideoViewHolder>(DiffCallback) {

    private val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
    var isSelectionMode: Boolean = false
        private set
    private val selectedIds = linkedSetOf<Long>()

    fun setSelectionMode(enabled: Boolean) {
        isSelectionMode = enabled
        if (!enabled) {
            selectedIds.clear()
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedIds.toSet())
    }

    fun toggleSelection(id: Long) {
        if (selectedIds.contains(id)) {
            selectedIds.remove(id)
        } else {
            selectedIds.add(id)
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedIds.toSet())
    }

    fun selectAll() {
        selectedIds.clear()
        currentList.forEach { selectedIds.add(it.id) }
        notifyDataSetChanged()
        onSelectionChanged(selectedIds.toSet())
    }

    fun getSelectedItems(): List<VideoEntity> =
        currentList.filter { selectedIds.contains(it.id) }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        val binding = ItemVideoBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VideoViewHolder(binding)
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class VideoViewHolder(
        private val binding: ItemVideoBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: VideoEntity) {
            val titleText = item.title?.takeIf { it.isNotBlank() }
                ?: "Video Facebook #${item.id}"
            binding.tvTitle.text = titleText

            val thumbSource: Any? = item.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: item.localPath?.takeIf { item.isDownloaded && it.isNotBlank() }
                ?: item.videoUrl?.takeIf { it.isNotBlank() }

            if (thumbSource != null) {
                binding.ivThumbnail.load(thumbSource) {
                    crossfade(true)
                    placeholder(android.R.drawable.ic_media_play)
                    error(android.R.drawable.ic_media_play)
                    decoderFactory { result, options, _ ->
                        VideoFrameDecoder(result.source, options)
                    }
                }
            } else {
                binding.ivThumbnail.setImageResource(android.R.drawable.ic_media_play)
            }

            val dateStr = dateFormat.format(Date(item.createdAt))
            val progressStr = if (item.durationMs > 0L) {
                "${formatTime(item.positionMs)} / ${formatTime(item.durationMs)}"
            } else {
                binding.root.context.getString(R.string.status_not_watched)
            }
            binding.tvMeta.text = "$dateStr  •  $progressStr"

            if (item.durationMs > 0L) {
                binding.progressWatch.visibility = View.VISIBLE
                binding.progressWatch.max = 1000
                val pct = ((item.positionMs.toDouble() / item.durationMs.toDouble()) * 1000.0)
                    .toInt()
                    .coerceIn(0, 1000)
                binding.progressWatch.progress = pct
            } else {
                binding.progressWatch.visibility = View.GONE
            }

            binding.tvOfflineBadge.visibility = if (item.isDownloaded) View.VISIBLE else View.GONE

            val downloadTint = if (item.isDownloaded) {
                Color.parseColor("#1E88E5")
            } else {
                Color.parseColor("#6E7B8B")
            }
            ImageViewCompat.setImageTintList(binding.btnDownload, ColorStateList.valueOf(downloadTint))

            if (isSelectionMode) {
                binding.cbSelect.visibility = View.VISIBLE
                binding.cbSelect.isChecked = selectedIds.contains(item.id)
                binding.btnDownload.visibility = View.GONE
                binding.btnDelete.visibility = View.GONE
            } else {
                binding.cbSelect.visibility = View.GONE
                binding.btnDownload.visibility = View.VISIBLE
                binding.btnDelete.visibility = View.VISIBLE
            }

            binding.cbSelect.setOnClickListener {
                toggleSelection(item.id)
            }

            binding.root.setOnClickListener {
                if (isSelectionMode) {
                    toggleSelection(item.id)
                } else {
                    onPlayClick(item)
                }
            }

            binding.root.setOnLongClickListener {
                if (!isSelectionMode) {
                    onLongPressItem(item)
                } else {
                    toggleSelection(item.id)
                }
                true
            }

            binding.btnDownload.setOnClickListener { onDownloadClick(item) }
            binding.btnDelete.setOnClickListener { onDeleteClick(item) }
        }

        private fun formatTime(ms: Long): String {
            val totalSec = TimeUnit.MILLISECONDS.toSeconds(ms.coerceAtLeast(0L))
            val min = totalSec / 60
            val sec = totalSec % 60
            return String.format(Locale.US, "%02d:%02d", min, sec)
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<VideoEntity>() {
        override fun areItemsTheSame(oldItem: VideoEntity, newItem: VideoEntity): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: VideoEntity, newItem: VideoEntity): Boolean =
            oldItem == newItem
    }
}
