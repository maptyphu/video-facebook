package com.reels.videoonly.download

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import com.reels.videoonly.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DownloadHelper {
    suspend fun enqueueDownload(context: Context, videoId: Long, videoUrl: String, title: String?): Long =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

            val safeTitle = (title ?: "reel_$videoId")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .take(40)
                .ifBlank { "reel_$videoId" }
            val fileName = "${safeTitle}_${System.currentTimeMillis()}.mp4"

            val request = DownloadManager.Request(Uri.parse(videoUrl)).apply {
                setTitle(title ?: "ReelsOnly Video")
                setDescription("Đang tải video về Movies/ReelsOnly")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, "ReelsOnly/$fileName")
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }

            val downloadId = dm.enqueue(request)
            AppDatabase.getInstance(appContext).videoDao().updateDownloadStarted(videoId, downloadId)
            downloadId
        }
}
