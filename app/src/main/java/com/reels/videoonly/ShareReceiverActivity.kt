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

        val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent?.getStringExtra(Intent.EXTRA_SUBJECT)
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
            )
            finish()
        }
    }
}
