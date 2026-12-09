package com.reels.videoonly

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.reels.videoonly.data.VideoEntity
import com.reels.videoonly.databinding.ItemVideoBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class VideoAdapter(
    private val onPlayClick: (VideoEntity) -> Unit,
    private val onDownloadClick: (VideoEntity) -> Unit,
    private val onDeleteClick: (VideoEntity) -> Unit
) : ListAdapter<VideoEntity, VideoAdapter.VideoViewHolder>(DiffCallback) {

    private val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())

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
            binding.tvTitle.text = item.title?.takeIf { it.isNotBlank() } ?: item.sourceUrl
            binding.tvUrl.text = item.sourceUrl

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

            if (item.isDownloaded) {
                binding.tvOfflineBadge.visibility = View.VISIBLE
                binding.btnDownload.isEnabled = false
                binding.btnDownload.alpha = 0.4f
            } else {
                binding.tvOfflineBadge.visibility = View.GONE
                binding.btnDownload.isEnabled = true
                binding.btnDownload.alpha = 1.0f
            }

            binding.root.setOnClickListener { onPlayClick(item) }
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
