package com.reels.videoonly

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.reels.videoonly.data.AppPreferences
import com.reels.videoonly.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        when (AppPreferences.getSeekStepSeconds(this)) {
            15 -> binding.radio15s.isChecked = true
            20 -> binding.radio20s.isChecked = true
            else -> binding.radio10s.isChecked = true
        }

        binding.seekStepGroup.setOnCheckedChangeListener { _, checkedId ->
            val seconds = when (checkedId) {
                R.id.radio15s -> 15
                R.id.radio20s -> 20
                else -> 10
            }
            AppPreferences.setSeekStepSeconds(this, seconds)
        }

        when (AppPreferences.getDownloadLocation(this)) {
            AppPreferences.DOWNLOAD_LOC_SUBFOLDER -> binding.radioDownloadSubfolder.isChecked = true
            AppPreferences.DOWNLOAD_LOC_MOVIES -> binding.radioDownloadMovies.isChecked = true
            else -> binding.radioDownloadRoot.isChecked = true
        }

        binding.downloadLocationGroup.setOnCheckedChangeListener { _, checkedId ->
            val loc = when (checkedId) {
                R.id.radioDownloadSubfolder -> AppPreferences.DOWNLOAD_LOC_SUBFOLDER
                R.id.radioDownloadMovies -> AppPreferences.DOWNLOAD_LOC_MOVIES
                else -> AppPreferences.DOWNLOAD_LOC_ROOT
            }
            AppPreferences.setDownloadLocation(this, loc)
        }

        binding.switchAutoDelete.isChecked = AppPreferences.isAutoDeleteEnabled(this)
        binding.switchAutoDelete.setOnCheckedChangeListener { _, isChecked ->
            AppPreferences.setAutoDeleteEnabled(this, isChecked)
        }

        binding.switchAutoRotate.isChecked = AppPreferences.isAutoRotateByVideoEnabled(this)
        binding.switchAutoRotate.setOnCheckedChangeListener { _, isChecked ->
            AppPreferences.setAutoRotateByVideoEnabled(this, isChecked)
        }

        binding.switchNotificationControls.isChecked = AppPreferences.isNotificationControlsEnabled(this)
        binding.switchNotificationControls.setOnCheckedChangeListener { _, isChecked ->
            AppPreferences.setNotificationControlsEnabled(this, isChecked)
        }
    }
}
