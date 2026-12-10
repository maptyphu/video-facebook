package com.reels.videoonly.download

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import com.reels.videoonly.data.AppDatabase
import com.reels.videoonly.data.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DownloadHelper {
    suspend fun enqueueDownload(context: Context, videoId: Long, videoUrl: String, title: String?): Long =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

            val safeTitle = (title ?: "video_$videoId")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .take(40)
                .ifBlank { "video_$videoId" }
            val fileName = "${safeTitle}_${System.currentTimeMillis()}.mp4"

            val location = AppPreferences.getDownloadLocation(appContext)
            val (dirType, subPath) = when (location) {
                AppPreferences.DOWNLOAD_LOC_SUBFOLDER ->
                    Environment.DIRECTORY_DOWNLOADS to "VideoFacebook/$fileName"
                AppPreferences.DOWNLOAD_LOC_MOVIES ->
                    Environment.DIRECTORY_MOVIES to "VideoFacebook/$fileName"
                else ->
                    Environment.DIRECTORY_DOWNLOADS to fileName
            }

            val request = DownloadManager.Request(Uri.parse(videoUrl)).apply {
                setTitle(title ?: "Video Facebook")
                setDescription("Đang tải video...")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(dirType, subPath)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }

            val downloadId = dm.enqueue(request)
            AppDatabase.getInstance(appContext).videoDao().updateDownloadStarted(videoId, downloadId)
            downloadId
        }
}
