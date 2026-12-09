package com.reels.videoonly.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "videos")
data class VideoEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val sourceUrl: String,
    val videoUrl: String? = null,
    val thumbnailUrl: String? = null,
    val title: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val isDownloaded: Boolean = false,
    val localPath: String? = null,
    val downloadId: Long? = null
)
