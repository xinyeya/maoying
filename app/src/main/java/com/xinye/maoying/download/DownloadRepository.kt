package com.xinye.maoying.download

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import androidx.media3.common.MediaItem
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executor

@UnstableApi
object DownloadRepository {
    const val STOP_REASON_USER_PAUSED = 1001

    private val mainHandler = Handler(Looper.getMainLooper())
    private var databaseProvider: StandaloneDatabaseProvider? = null
    private var downloadCache: SimpleCache? = null
    private var upstreamFactory: DefaultHttpDataSource.Factory? = null
    private var downloadManager: DownloadManager? = null
    private var listenerInstalled = false

    @Synchronized
    fun getDatabaseProvider(context: Context): StandaloneDatabaseProvider {
        return databaseProvider ?: StandaloneDatabaseProvider(context.applicationContext).also {
            databaseProvider = it
        }
    }

    @Synchronized
    fun getDownloadCache(context: Context): SimpleCache {
        return downloadCache ?: SimpleCache(
            File(context.applicationContext.filesDir, "offline_media"),
            NoOpCacheEvictor(),
            getDatabaseProvider(context),
        ).also { downloadCache = it }
    }

    @Synchronized
    fun getUpstreamFactory(context: Context): DefaultHttpDataSource.Factory {
        return upstreamFactory ?: DefaultHttpDataSource.Factory()
            .setUserAgent("Maoying/${com.xinye.maoying.BuildConfig.VERSION_NAME}")
            .setAllowCrossProtocolRedirects(true)
            .also { upstreamFactory = it }
    }

    fun getOfflineDataSourceFactory(context: Context): DataSource.Factory {
        return CacheDataSource.Factory()
            .setCache(getDownloadCache(context))
            // null = 离线播放时绝不回源到网络，确保“本地播放”是真的离线。
            .setUpstreamDataSourceFactory(null)
    }

    @Synchronized
    fun getDownloadManager(context: Context): DownloadManager {
        val appContext = context.applicationContext
        val manager = downloadManager ?: DownloadManager(
            appContext,
            getDatabaseProvider(appContext),
            getDownloadCache(appContext),
            getUpstreamFactory(appContext),
            Executor { command -> command.run() },
        ).apply {
            maxParallelDownloads = 2
            minRetryCount = 5
            requirements = DownloadPreferences.requirements(appContext)
            resumeDownloads()
        }.also { downloadManager = it }

        if (!listenerInstalled) {
            manager.addListener(DownloadStateListener(appContext))
            listenerInstalled = true
        }
        return manager
    }

    fun enqueue(
        context: Context,
        media: DownloadMedia,
        callback: (Result<String>) -> Unit,
    ) {
        val appContext = context.applicationContext
        DownloadPreferences.setLastQuality(appContext, media.quality)

        val mediaItemBuilder = MediaItem.Builder().setUri(media.url)
        when {
            media.url.contains(".m3u8", ignoreCase = true) ->
                mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            media.url.contains(".mpd", ignoreCase = true) ->
                mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        val mediaItem = mediaItemBuilder.build()

        val trackParameters = qualityParameters(media.quality)
        val helper = try {
            DownloadHelper.Factory()
                .setRenderersFactory(DefaultRenderersFactory(appContext))
                .setDataSourceFactory(getUpstreamFactory(appContext))
                .setTrackSelectionParameters(trackParameters)
                .create(mediaItem)
        } catch (error: Exception) {
            mainHandler.post { callback(Result.failure(error)) }
            return
        }

        helper.prepare(object : DownloadHelper.Callback {
            override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
                runCatching {
                    val request = helper.getDownloadRequest(
                        stableDownloadId(media),
                        media.toMetadataJson().apply {
                            put("resolution", selectedResolution(helper))
                        }.toString().toByteArray(Charsets.UTF_8),
                    )
                    DownloadService.sendAddDownload(
                        appContext,
                        MaoyingDownloadService::class.java,
                        request,
                        false,
                    )
                    DownloadCoverStore.saveInBackground(appContext, media)
                    request.id
                }.also {
                    helper.release()
                    mainHandler.post { callback(it) }
                }
            }

            override fun onPrepareError(helper: DownloadHelper, e: java.io.IOException) {
                helper.release()
                mainHandler.post {
                    callback(Result.failure(e))
                }
            }
        })
    }

    fun enqueueBatch(
        context: Context,
        items: List<DownloadMedia>,
        onProgress: (done: Int, total: Int, lastResult: Result<String>) -> Unit,
    ) {
        if (items.isEmpty()) return
        var next = 0
        var running = 0
        var done = 0
        fun fillQueue() {
            while (running < 2 && next < items.size) {
                val media = items[next++]
                running++
                enqueue(context, media) { result ->
                    running--
                    done++
                    onProgress(done, items.size, result)
                    fillQueue()
                }
            }
        }
        mainHandler.post { fillQueue() }
    }

    fun allDownloads(context: Context): List<Download> {
        val cursor = getDownloadManager(context).downloadIndex.getDownloads()
        return buildList {
            try {
                while (cursor.moveToNext()) add(cursor.download)
            } finally {
                cursor.close()
            }
        }.sortedByDescending { it.startTimeMs }
    }

    fun findDownload(context: Context, id: String): Download? =
        runCatching { getDownloadManager(context).downloadIndex.getDownload(id) }.getOrNull()

    fun pause(context: Context, id: String) {
        DownloadService.sendSetStopReason(
            context.applicationContext,
            MaoyingDownloadService::class.java,
            id,
            STOP_REASON_USER_PAUSED,
            false,
        )
    }

    fun resume(context: Context, id: String) {
        DownloadService.sendSetStopReason(
            context.applicationContext,
            MaoyingDownloadService::class.java,
            id,
            Download.STOP_REASON_NONE,
            false,
        )
    }

    fun retry(context: Context, id: String) {
        val download = findDownload(context, id) ?: return
        DownloadService.sendAddDownload(
            context.applicationContext,
            MaoyingDownloadService::class.java,
            download.request,
            Download.STOP_REASON_NONE,
            false,
        )
    }

    fun remove(context: Context, id: String) {
        DownloadService.sendRemoveDownload(
            context.applicationContext,
            MaoyingDownloadService::class.java,
            id,
            false,
        )
    }

    fun removeMany(context: Context, ids: Collection<String>) {
        ids.forEach { remove(context, it) }
    }

    fun removeCompleted(context: Context) {
        allDownloads(context)
            .filter { it.state == Download.STATE_COMPLETED }
            .forEach { remove(context, it.request.id) }
    }

    fun pauseAll(context: Context) {
        allDownloads(context)
            .filter { it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED }
            .forEach { pause(context, it.request.id) }
    }

    fun resumeAll(context: Context) {
        allDownloads(context)
            .filter { it.state == Download.STATE_STOPPED && it.stopReason == STOP_REASON_USER_PAUSED }
            .forEach { resume(context, it.request.id) }
    }

    fun setWifiOnly(context: Context, enabled: Boolean) {
        DownloadPreferences.setWifiOnly(context, enabled)
        val requirements = DownloadPreferences.requirements(context)
        getDownloadManager(context).requirements = requirements
        DownloadService.sendSetRequirements(
            context.applicationContext,
            MaoyingDownloadService::class.java,
            requirements,
            false,
        )
    }

    fun cacheBytes(context: Context): Long = getDownloadCache(context).cacheSpace

    fun freeBytes(context: Context): Long = StatFs(context.filesDir.absolutePath).availableBytes

    fun metadata(download: Download): DownloadMetadata? =
        DownloadMetadata.fromBytes(download.request.data)

    fun cleanTitleFilesAfterRemoval(context: Context, removed: Download) {
        val removedMetadata = metadata(removed) ?: return
        val stillExists = allDownloads(context).any { current ->
            val currentMetadata = metadata(current)
            current.request.id != removed.request.id &&
                currentMetadata != null &&
                currentMetadata.source == removedMetadata.source &&
                currentMetadata.mediaId == removedMetadata.mediaId
        }
        if (!stillExists) {
            DownloadCoverStore.deleteTitleFiles(context, removedMetadata.source, removedMetadata.mediaId)
        }
    }

    fun stateLabel(download: Download): String = when (download.state) {
        Download.STATE_QUEUED -> "等待下载"
        Download.STATE_STOPPED -> if (download.stopReason == STOP_REASON_USER_PAUSED) "已暂停" else "等待条件"
        Download.STATE_DOWNLOADING -> "下载中"
        Download.STATE_COMPLETED -> "已下载"
        Download.STATE_FAILED -> "下载失败"
        Download.STATE_REMOVING -> "正在删除"
        Download.STATE_RESTARTING -> "重新开始"
        else -> "未知状态"
    }

    fun statusForApi(download: Download): String = when (download.state) {
        Download.STATE_QUEUED -> "queued"
        Download.STATE_STOPPED -> "paused"
        Download.STATE_DOWNLOADING -> "downloading"
        Download.STATE_COMPLETED -> "completed"
        Download.STATE_FAILED -> "failed"
        else -> "queued"
    }

    private fun qualityParameters(quality: String): TrackSelectionParameters {
        val builder = DefaultTrackSelector.Parameters.Builder()
            .setForceHighestSupportedBitrate(true)

        when (DownloadMedia.normalizeQuality(quality)) {
            "480p" -> builder.setMaxVideoSize(854, 480)
            "720p" -> builder.setMaxVideoSize(1280, 720)
            "1080p" -> builder.setMaxVideoSize(1920, 1080)
            "best" -> builder.clearVideoSizeConstraints()
        }
        return builder.build()
    }

    private fun selectedResolution(helper: DownloadHelper): String {
        var maxHeight = 0
        for (period in 0 until helper.periodCount) {
            val mapped = helper.getMappedTrackInfo(period)
            for (renderer in 0 until mapped.rendererCount) {
                if (mapped.getRendererType(renderer) != C.TRACK_TYPE_VIDEO) continue
                helper.getTrackSelections(period, renderer).forEach { selection ->
                    for (track in 0 until selection.length()) {
                        val format = selection.getFormat(track)
                        val height = if (format.width > 0 && format.height > 0)
                            minOf(format.width, format.height) else format.height
                        maxHeight = maxOf(maxHeight, height)
                    }
                }
            }
        }
        return when {
            maxHeight >= 2160 -> "4K"
            maxHeight > 0 -> "${maxHeight}P"
            else -> ""
        }
    }

    private fun stableDownloadId(media: DownloadMedia): String {
        val raw = "${media.source}|${media.mediaId}|${media.episodeId.ifBlank { "movie" }}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }
}
