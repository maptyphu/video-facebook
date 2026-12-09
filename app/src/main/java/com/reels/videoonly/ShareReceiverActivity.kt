package com.reels.videoonly

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.reels.videoonly.data.AppDatabase
import com.reels.videoonly.data.VideoEntity
import com.reels.videoonly.extractor.VideoExtractor
import kotlinx.coroutines.launch

class ShareReceiverActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        val sharedText = incoming?.getStringExtra(Intent.EXTRA_TEXT)
            ?: incoming?.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: incoming?.dataString
        val url = VideoExtractor.extractFirstUrl(sharedText)

        if (url == null) {
            Toast.makeText(this, getString(R.string.error_invalid_link), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        lifecycleScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).videoDao()
            val existing = dao.getBySourceUrl(url)
            val id = existing?.id ?: dao.insert(VideoEntity(sourceUrl = url))
            startActivity(
                Intent(this@ShareReceiverActivity, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_VIDEO_ID, id)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
            finish()
        }
    }
}
