package com.xinye.maoying.download

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import com.xinye.maoying.AppConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@UnstableApi
object DownloadServerSync {
    private const val TAG = "DownloadServerSync"
    private const val MIN_PROGRESS_SYNC_INTERVAL_MS = 5_000L
    private val executor = Executors.newSingleThreadExecutor()
    private val lastSyncAt = ConcurrentHashMap<String, Long>()

    fun sync(context: Context, download: Download, force: Boolean = false) {
        val metadata = DownloadRepository.metadata(download) ?: return
        val now = System.currentTimeMillis()
        val last = lastSyncAt[download.request.id] ?: 0L
        if (!force && download.state == Download.STATE_DOWNLOADING && now - last < MIN_PROGRESS_SYNC_INTERVAL_MS) {
            return
        }
        lastSyncAt[download.request.id] = now

        val cookie = CookieManager.getInstance().getCookie(AppConfig.WEB_BASE_URL).orEmpty()
        if (cookie.isBlank()) return

        val payload = JSONObject().apply {
            put("id", metadata.recordId)
            put("media_id", metadata.mediaId)
            if (metadata.episodeId.isNotBlank()) put("episode_id", metadata.episodeId)
            put("title", metadata.title)
            if (metadata.episodeTitle.isNotBlank()) put("episode_title", metadata.episodeTitle)
            put("cover", metadata.poster)
            put("source", metadata.source)
            put("source_name", metadata.sourceName)
            put("status", DownloadRepository.statusForApi(download))
            put("progress", if (download.percentDownloaded.isFinite()) download.percentDownloaded.coerceIn(0f, 100f) else 0f)
            put("downloaded_bytes", download.bytesDownloaded.coerceAtLeast(0L))
            put("total_bytes", download.contentLength.coerceAtLeast(0L))
            put("created_at", metadata.createdAt)
        }

        post(cookie, payload)
    }
    fun syncDeleted(context: Context, download: Download) {
        val metadata = DownloadRepository.metadata(download) ?: return
        val cookie = CookieManager.getInstance().getCookie(AppConfig.WEB_BASE_URL).orEmpty()
        if (cookie.isBlank()) return
        val payload = JSONObject().apply {
            put("id", metadata.recordId)
            put("media_id", metadata.mediaId)
            if (metadata.episodeId.isNotBlank()) put("episode_id", metadata.episodeId)
            put("title", metadata.title)
            if (metadata.episodeTitle.isNotBlank()) put("episode_title", metadata.episodeTitle)
            put("cover", metadata.poster)
            put("source", metadata.source)
            put("source_name", metadata.sourceName)
            put("status", "deleted")
            put("progress", 0)
            put("downloaded_bytes", 0)
            put("total_bytes", 0)
            put("created_at", metadata.createdAt)
        }
        post(cookie, payload)
    }

    private fun post(cookie: String, payload: JSONObject) {
        executor.execute {
            runCatching {
                val endpoint = URL(AppConfig.WEB_BASE_URL.trimEnd('/') + "/api/downloads")
                val connection = endpoint.openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 8_000
                    connection.readTimeout = 8_000
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("Cookie", cookie)
                    connection.setRequestProperty("X-Maoying-Client", "android")
                    connection.outputStream.use { stream ->
                        stream.write(payload.toString().toByteArray(Charsets.UTF_8))
                    }
                    if (connection.responseCode !in 200..299) {
                        Log.w(TAG, "同步下载记录失败: HTTP ${connection.responseCode}")
                    }
                } finally {
                    connection.disconnect()
                }
            }.onFailure { error ->
                Log.w(TAG, "同步下载记录异常", error)
            }
        }
    }

}
