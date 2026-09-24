package com.xinye.maoying.download

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import com.xinye.maoying.DownloadActivity
import com.xinye.maoying.R

@UnstableApi
class DownloadStateListener(
    private val context: Context,
) : DownloadManager.Listener {

    private val notificationHelper by lazy {
        DownloadNotificationHelper(context, MaoyingDownloadService.CHANNEL_ID)
    }

    override fun onDownloadChanged(
        downloadManager: DownloadManager,
        download: Download,
        finalException: Exception?,
    ) {
        val terminal = download.state == Download.STATE_COMPLETED || download.state == Download.STATE_FAILED
        DownloadServerSync.sync(context, download, force = terminal)

        if (!terminal || !canNotify()) return
        val metadata = DownloadRepository.metadata(download)
        val message = metadata?.displayTitle ?: "猫影离线视频"
        val notification = if (download.state == Download.STATE_COMPLETED) {
            notificationHelper.buildDownloadCompletedNotification(
                context,
                R.drawable.ic_download_24,
                contentIntent(),
                "$message 下载完成",
            )
        } else {
            notificationHelper.buildDownloadFailedNotification(
                context,
                R.drawable.ic_download_24,
                contentIntent(),
                "$message 下载失败，可进入下载管理重试",
            )
        }
        NotificationManagerCompat.from(context).notify(notificationId(download.request.id), notification)
    }

    override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
        DownloadServerSync.syncDeleted(context, download)
        Handler(Looper.getMainLooper()).post {
            DownloadRepository.cleanTitleFilesAfterRemoval(context, download)
        }
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, DownloadActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun notificationId(id: String): Int = 40_000 + (id.hashCode() and 0x3fff)
}
