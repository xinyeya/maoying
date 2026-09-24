package com.xinye.maoying.download

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import com.xinye.maoying.DownloadActivity
import com.xinye.maoying.R

@UnstableApi
class MaoyingDownloadService : DownloadService(
    FOREGROUND_NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL_ID,
    R.string.download_channel_name,
    R.string.download_channel_description,
) {
    private val notificationHelper by lazy {
        DownloadNotificationHelper(this, CHANNEL_ID)
    }

    override fun getDownloadManager(): DownloadManager = DownloadRepository.getDownloadManager(this)

    override fun getScheduler(): Scheduler = PlatformScheduler(this, SCHEDULER_JOB_ID)

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification {
        // DownloadManager.Listener 不会持续回调进度；借助前台通知刷新节奏，
        // 每隔数秒把下载进度同步到网页端的账户记录。
        downloads.forEach { DownloadServerSync.sync(this, it) }

        val intent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, DownloadActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return notificationHelper.buildProgressNotification(
            this,
            R.drawable.ic_download_24,
            intent,
            "猫影正在下载离线视频",
            downloads,
            notMetRequirements,
        )
    }

    companion object {
        const val CHANNEL_ID = "maoying_downloads"
        private const val FOREGROUND_NOTIFICATION_ID = 20_001
        private const val SCHEDULER_JOB_ID = 20_002
    }
}
