package com.xinye.maoying

import android.graphics.Color
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.Player
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.xinye.maoying.download.DownloadRepository
import com.xinye.maoying.download.DownloadMetadata
import com.xinye.maoying.download.OfflinePlaybackHistory

@UnstableApi
class OfflinePlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private var downloadMetadata: DownloadMetadata? = null
    private val progressHandler = Handler(Looper.getMainLooper())
    private val progressTask = object : Runnable {
        override fun run() {
            saveProgress(syncNow = false)
            progressHandler.postDelayed(this, 15_000L)
        }
    }
    private var fullscreen = false
    private lateinit var topBarView: LinearLayout
    private lateinit var fullscreenButton: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val downloadId = intent.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty()
        val download = DownloadRepository.findDownload(this, downloadId)
        if (download == null || download.state != Download.STATE_COMPLETED) {
            Toast.makeText(this, "离线文件不存在或尚未下载完成", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val metadata = DownloadRepository.metadata(download)
        downloadMetadata = metadata
        title = metadata?.displayTitle ?: "离线播放"
        OfflinePlaybackHistory.syncPending(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(16), dp(10))
        }
        val back = TextView(this).apply {
            text = "‹  返回"
            textSize = 17f
            setTextColor(Color.WHITE)
            setPadding(dp(6), dp(8), dp(14), dp(8))
            setOnClickListener { finish() }
        }
        val titleView = TextView(this).apply {
            text = metadata?.displayTitle ?: "离线播放"
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        topBar.addView(back)
        topBar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fullscreenButton = TextView(this).apply {
            text = "全屏"
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(8), dp(6), dp(8))
            setOnClickListener { setFullscreen(!fullscreen) }
        }
        topBar.addView(fullscreenButton)
        topBarView = topBar

        val playerView = PlayerView(this).apply {
            useController = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setBackgroundColor(Color.BLACK)
        }
        root.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(playerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreen) setFullscreen(false) else finish()
            }
        })
        applySafeArea(root) { fullscreen }

        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(DownloadRepository.getOfflineDataSourceFactory(this))
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
            .also { exoPlayer ->
                playerView.player = exoPlayer
                exoPlayer.setMediaItem(download.request.toMediaItem())
                val resumeMs = metadata?.let { OfflinePlaybackHistory.resumePositionMs(this, it) } ?: 0L
                if (resumeMs > 0L) exoPlayer.seekTo(resumeMs)
                exoPlayer.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (!isPlaying) saveProgress(syncNow = true)
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) saveProgress(syncNow = true)
                    }
                })
                exoPlayer.prepare()
                exoPlayer.playWhenReady = true
            }
    }

    override fun onResume() {
        super.onResume()
        progressHandler.removeCallbacks(progressTask)
        progressHandler.postDelayed(progressTask, 15_000L)
    }

    override fun onPause() {
        saveProgress(syncNow = true)
        super.onPause()
    }

    override fun onStop() {
        progressHandler.removeCallbacks(progressTask)
        super.onStop()
        player?.pause()
    }

    private fun setFullscreen(enabled: Boolean) {
        fullscreen = enabled
        requestedOrientation = if (enabled) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        topBarView.visibility = if (enabled) View.GONE else View.VISIBLE
        window.decorView.systemUiVisibility = if (enabled) {
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        } else View.SYSTEM_UI_FLAG_VISIBLE
        androidx.core.view.ViewCompat.requestApplyInsets(findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0))
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
    }

    override fun onDestroy() {
        progressHandler.removeCallbacks(progressTask)
        releasePlayer()
        super.onDestroy()
    }

    private fun releasePlayer() {
        player?.release()
        player = null
    }

    private fun saveProgress(syncNow: Boolean) {
        val metadata = downloadMetadata ?: return
        val current = player ?: return
        if (current.currentPosition < 1_000L) return
        OfflinePlaybackHistory.save(this, metadata, current.currentPosition, current.duration, syncNow)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_DOWNLOAD_ID = "download_id"
    }
}
