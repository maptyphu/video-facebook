package com.reels.videoonly.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface VideoDao {
    @Query("SELECT * FROM videos ORDER BY createdAt DESC")
    fun observeAllNewestFirst(): Flow<List<VideoEntity>>

    @Query("SELECT * FROM videos ORDER BY createdAt ASC")
    fun observeAllOldestFirst(): Flow<List<VideoEntity>>

    @Query("SELECT * FROM videos WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): VideoEntity?

    @Query("SELECT * FROM videos WHERE sourceUrl = :sourceUrl LIMIT 1")
    suspend fun getBySourceUrl(sourceUrl: String): VideoEntity?

    @Query("SELECT * FROM videos WHERE downloadId = :downloadId LIMIT 1")
    suspend fun getByDownloadId(downloadId: Long): VideoEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(video: VideoEntity): Long

    @Update
    suspend fun update(video: VideoEntity)

    @Query("UPDATE videos SET videoUrl = :videoUrl, title = COALESCE(:title, title), thumbnailUrl = COALESCE(:thumbnailUrl, thumbnailUrl) WHERE id = :id")
    suspend fun updateVideoMetadata(id: Long, videoUrl: String, title: String?, thumbnailUrl: String?)

    @Query("UPDATE videos SET title = :title WHERE id = :id")
    suspend fun updateTitle(id: Long, title: String?)

    @Query("UPDATE videos SET positionMs = :positionMs, durationMs = :durationMs WHERE id = :id")
    suspend fun updateProgress(id: Long, positionMs: Long, durationMs: Long)

    @Query("UPDATE videos SET downloadId = :downloadId WHERE id = :id")
    suspend fun updateDownloadStarted(id: Long, downloadId: Long)

    @Query("UPDATE videos SET localPath = :localPath, isDownloaded = :isDownloaded WHERE id = :id")
    suspend fun updateDownloadCompleted(id: Long, localPath: String, isDownloaded: Boolean)

    @Query("DELETE FROM videos WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM videos WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)
}
